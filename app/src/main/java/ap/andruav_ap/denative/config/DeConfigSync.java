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

    private static DeConfigSync instance;

    private final Context app;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable regenerate = this::regenerateNow;

    private DeConfigSync(Context app) {
        this.app = app;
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

    private void applyModuleFlagTransitions() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        for (final DeUnitSupervisor.Module m : new DeUnitSupervisor.Module[]{
                DeUnitSupervisor.Module.DE_PERCEIVE,
                DeUnitSupervisor.Module.DE_PRECLAND,
                DeUnitSupervisor.Module.DE_TRACKER}) {
            final boolean enabled =
                    ap.andruav_ap.denative.NativeUnitController.isModuleEnabled(app, m);
            final boolean autoStart =
                    ap.andruav_ap.denative.NativeUnitController.isModuleAutoStart(app, m);
            final Boolean wasEnabled = lastEnabled.put(m, enabled);
            final Boolean wasAuto = lastAutoStart.put(m, autoStart);
            if (wasEnabled == null || wasAuto == null) {
                // First pass only snapshots - nothing to compare against.
                continue;
            }
            if (!enabled && wasEnabled) {
                supervisor.stop(m);
            } else if (enabled && autoStart && !wasAuto
                    && supervisor.getState(m) == DeUnitSupervisor.State.STOPPED) {
                // The start goes through the supervisor like every other
                // on-demand start - this is also the web path: a GCS
                // Config_Preference write flipping the auto-start key.
                supervisor.start(m);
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
        // DE-0256: the bus consumers need the frame bus as their source.
        // With the bus disabled, stop them but do not start them again.
        final boolean needsBus = m == DeUnitSupervisor.Module.DE_PERCEIVE
                || m == DeUnitSupervisor.Module.DE_PRECLAND
                || m == DeUnitSupervisor.Module.DE_TRACKER;
        final boolean busOff = needsBus
                && !ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled;
        // AN-0226: a disabled AI module never starts - same shape as
        // busOff: stop it when a config change lands, skip the START.
        final boolean moduleOff = needsBus
                && !ap.andruav_ap.denative.NativeUnitController.isModuleEnabled(app, m);
        // Restart through the supervisor: a raw ACTION_STOP looked like a
        // crash to it, so it queued its own START that later hit the new
        // instance ("restart on repeated START") - a restart loop. Keep only
        // the newest pending START too (Disconnect then Connect in a row).
        final Runnable old = pendingStart.remove(module);
        if (old != null) {
            handler.removeCallbacks(old);
        }
        DeUnitSupervisor.get().stop(m);
        if (busOff || moduleOff) {
            return;
        }
        final Runnable startLater = new Runnable() {
            @Override
            public void run() {
                if (pendingStart.get(module) == this) {
                    pendingStart.remove(module);
                }
                DeUnitSupervisor.get().start(m);
            }
        };
        pendingStart.put(module, startLater);
        handler.postDelayed(startLater, RESTART_DELAY_MS);
    }
}
