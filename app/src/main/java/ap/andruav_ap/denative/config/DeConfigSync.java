package ap.andruav_ap.denative.config;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;

import java.util.List;

import ap.andruav.denative.DeCommService;
import ap.andruav.denative.DeMavlinkService;
import ap.andruav.denative.DeModuleService;
import ap.andruav.denative.DeUnitSupervisor;

/**
 * Regenerates the module configs on any preference change and restarts the
 * modules whose files changed (AN-0050). Call {@link #start} once from the
 * main process, and only while the native unit is enabled (N8): a restart
 * starts a module that was not running. Not wired into Application yet.
 */
public final class DeConfigSync implements SharedPreferences.OnSharedPreferenceChangeListener {

    /** STOP kills the module process after at most 5 s; START must come after. */
    static final long RESTART_DELAY_MS = 6500;

    /** The AI modules the ENABLE / AUTO-START flags govern. */
    private static final DeUnitSupervisor.Module[] AI_MODULES = {
            DeUnitSupervisor.Module.DE_PERCEIVE,
            DeUnitSupervisor.Module.DE_PRECLAND,
            DeUnitSupervisor.Module.DE_TRACKER};

    private static DeConfigSync instance;

    private final Context app;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable regenerate = this::regenerateNow;

    private DeConfigSync(Context app) {
        this.app = app;
        // DE-0333: snapshot the flags at arming, not on the first
        // debounced pass - a flip landing inside the first 500 ms would
        // otherwise snapshot itself and the transition would be missed.
        for (final DeUnitSupervisor.Module m : AI_MODULES) {
            lastEnabled.put(m,
                    ap.andruav_ap.denative.NativeUnitController.isModuleEnabled(app, m));
            lastAutoStart.put(m,
                    ap.andruav_ap.denative.NativeUnitController.isModuleAutoStart(app, m));
        }
    }

    public static synchronized void start(Context context) {
        if (instance != null) {
            return;
        }
        instance = new DeConfigSync(context.getApplicationContext());
        PreferenceManager.getDefaultSharedPreferences(instance.app)
                .registerOnSharedPreferenceChangeListener(instance);
        instance.app.getSharedPreferences(ap.andruavmiddlelibrary.preference.Preference.PREFS_COUNT, 0)
                .registerOnSharedPreferenceChangeListener(instance);
    }

    /**
     * AN-0064: disarm while the user has the stack disconnected - restart()
     * sends ACTION_START straight to the module services, bypassing the
     * supervisor's wanted flag, so a pref change would resurrect modules.
     */
    public static synchronized void stop(Context context) {
        if (instance == null) {
            return;
        }
        instance.handler.removeCallbacksAndMessages(null);
        PreferenceManager.getDefaultSharedPreferences(instance.app)
                .unregisterOnSharedPreferenceChangeListener(instance);
        instance.app.getSharedPreferences(ap.andruavmiddlelibrary.preference.Preference.PREFS_COUNT, 0)
                .unregisterOnSharedPreferenceChangeListener(instance);
        instance = null;
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        // Debounce bursts of changes (a settings screen saves several keys).
        handler.removeCallbacks(regenerate);
        handler.postDelayed(regenerate, 500);
    }

    private void regenerateNow() {
        // C6 (AN-0054): the 'Native unit' off-state no longer exists - the
        // listener only runs while the stack is wanted (start/stop arm it),
        // which is the guard the old pref check provided.
        List<String> changed = DeConfigGenerator.regenerate(app);
        android.util.Log.i("DeConfigSync", "regenerate done, restarting: " + changed);
        for (String module : changed) {
            restart(module);
        }
        applyModuleFlagTransitions();
    }

    /**
     * AN-0226: the last seen enable/auto-start switches per AI module, so
     * a flag write - the AI tab or a GCS Config_Preference write landing
     * in the same RCMOBILE_FPV store - acts live: enable-off stops the
     * module, auto-start-on starts a stopped enabled one. Enable-on is
     * deliberately NOT started here: it joins the next native-stack
     * bring-up, which is what the switch promises.
     */
    private final java.util.Map<DeUnitSupervisor.Module, Boolean> lastEnabled =
            new java.util.HashMap<>();
    private final java.util.Map<DeUnitSupervisor.Module, Boolean> lastAutoStart =
            new java.util.HashMap<>();

    /** What a flag flip does to a module right now. */
    enum FlagAction {NONE, STOP, START}

    /**
     * The live flag-transition decision. ENABLE on->off stops the
     * module; AUTO-START off->on starts an enabled module that is
     * stopped - this is also the web path, a GCS Config_Preference
     * write flipping the auto-start key. ENABLE off->on is NOT a start:
     * the module joins the next native-stack bring-up.
     */
    static FlagAction flagTransition(final boolean wasEnabled, final boolean wasAuto,
                                     final boolean enabled, final boolean autoStart,
                                     final DeUnitSupervisor.State state) {
        if (!enabled && wasEnabled) {
            return FlagAction.STOP;
        }
        if (enabled && autoStart && !wasAuto
                && state == DeUnitSupervisor.State.STOPPED) {
            return FlagAction.START;
        }
        return FlagAction.NONE;
    }

    private void applyModuleFlagTransitions() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        for (final DeUnitSupervisor.Module m : AI_MODULES) {
            final boolean enabled =
                    ap.andruav_ap.denative.NativeUnitController.isModuleEnabled(app, m);
            final boolean autoStart =
                    ap.andruav_ap.denative.NativeUnitController.isModuleAutoStart(app, m);
            final boolean wasEnabled = lastEnabled.put(m, enabled);
            final boolean wasAuto = lastAutoStart.put(m, autoStart);
            switch (flagTransition(wasEnabled, wasAuto, enabled, autoStart,
                    supervisor.getState(m))) {
                case STOP:
                    supervisor.stop(m);
                    break;
                case START:
                    supervisor.start(m);
                    break;
                default:
                    break;
            }
        }
        ap.andruav_ap.denative.NativeUnitController.syncFrameBusConsumers(app);
    }

    /** The START still waiting per module - a newer restart replaces it. */
    private final java.util.Map<String, Runnable> pendingStart = new java.util.HashMap<>();

    private void restart(String module) {
        final DeUnitSupervisor.Module m;
        if (DeConfigGenerator.COMM.equals(module)) {
            m = DeUnitSupervisor.Module.DE_COMM;
        } else if (DeConfigGenerator.PERCEIVE.equals(module)) {
            m = DeUnitSupervisor.Module.DE_PERCEIVE;
        } else if (DeConfigGenerator.PRECLAND.equals(module)) {
            m = DeUnitSupervisor.Module.DE_PRECLAND;
        } else if (DeConfigGenerator.TRACKER.equals(module)) {
            m = DeUnitSupervisor.Module.DE_TRACKER;
        } else {
            m = DeUnitSupervisor.Module.DE_MAVLINK;
        }
        // Restart through the supervisor: a raw ACTION_STOP looked like a
        // crash to it, so it queued its own START that later hit the new
        // instance ("restart on repeated START") - a restart loop. Keep only
        // the newest pending START too (Disconnect then Connect in a row).
        final Runnable old = pendingStart.remove(module);
        if (old != null) {
            handler.removeCallbacks(old);
        }
        DeUnitSupervisor.get().stop(m);
        if (startBlocked(m)) {
            return;
        }
        final Runnable startLater = new Runnable() {
            @Override
            public void run() {
                if (pendingStart.get(module) == this) {
                    pendingStart.remove(module);
                }
                // DE-0333: the gate moves - an ENABLE off or the frame
                // bus going off inside the delay must stop this queued
                // START from resurrecting the module.
                if (startBlocked(m)) {
                    return;
                }
                DeUnitSupervisor.get().start(m);
            }
        };
        pendingStart.put(module, startLater);
        handler.postDelayed(startLater, RESTART_DELAY_MS);
    }

    /**
     * The gates on a restart's START half (the STOP always runs):
     * DE-0256 - a bus consumer without the frame bus has no source;
     * AN-0226 - a module with ENABLE off never starts;
     * DE-0334 - a module the memory monitor holds down never starts
     * either: the queued START drops and the monitor's shed list
     * restarts the module on recovery. de_comm and de_mavlink are
     * never gated. Checked when the restart is queued and again when
     * the delayed START fires (DE-0333).
     */
    private boolean startBlocked(final DeUnitSupervisor.Module m) {
        if (!ap.andruav_ap.denative.NativeUnitController.isAiModule(m)) {
            return false;
        }
        return startBlocked(
                ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled,
                ap.andruav_ap.denative.NativeUnitController.isModuleEnabled(app, m),
                ap.andruav_ap.denative.DeviceMemoryMonitor.holdIfShed(m));
    }

    /**
     * The AI-module gate decision, pure for tests (DE-0334): a shed
     * module blocks the START even with ENABLE and the frame bus on.
     */
    static boolean startBlocked(final boolean frameBusOn,
                                final boolean moduleEnabled,
                                final boolean shed) {
        return !frameBusOn || !moduleEnabled || shed;
    }
}
