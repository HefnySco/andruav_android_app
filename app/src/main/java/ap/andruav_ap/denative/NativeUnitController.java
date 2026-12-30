package ap.andruav_ap.denative;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import com.andruav.protocol.communication.websocket.AndruavWSClientBase;

import org.greenrobot.eventbus.EventBus;

import ap.andruavmiddlelibrary.eventClasses.remoteControl.Event_SSLVerifyFailed;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

import ap.andruav.denative.DeUnitSupervisor;
import ap.andruav_ap.App;
import ap.andruav_ap.communication.AndruavDeBusClient;
import ap.andruav_ap.denative.config.DeConfigGenerator;
import ap.andruav_ap.denative.config.DeConfigWriter;
import ap.andruav_ap.denative.config.DeConfigSync;
import ap.andruav_ap.denative.framebus.FrameBusCamera;
import ap.andruav_ap.services.DeAndroidModuleService;
import ap.andruavmiddlelibrary.preference.Preference;
import ap.andruavmiddlelibrary.preference.PreferenceValidator;

/**
 * C3 (AN-0051): the "Native unit" switch and the mutual-exclusion engine
 * between the Java stack (AndruavWSClient + DroneKitServer/ControlBoard +
 * Java UDP proxy) and the native stack (DeUnitSupervisor modules +
 * DeAndroidModuleService), per decision N8.
 * <p>
 * C6 (AN-0054): the Java stack is hidden in {@code src/legacy/java} - the
 * native modules are the only stack now and {@link #isNativeMode()} is
 * always true. The mutual-exclusion start/stop surface stays so callers
 * keep working unchanged.
 * <p>
 * All methods must be called from the app's main process; the
 * {@code :de_*} module processes are gated out via {@link #isMainProcess}.
 */
public final class NativeUnitController {

    private static final String TAG = "NativeUnitCtrl";

    // Survives a main-process kill: the module processes keep running, and
    // the restarted app process must adopt them again (supervisor restarts
    // are tracked in memory only).
    private static final String PREFS_STACK = "de_native_stack";
    private static final String KEY_STACK_WANTED = "wanted";
    /** AN-0301: the server line the stack runs with - false while only the
     *  FCB CONNECT keeps the stack up. Absent reads true: before AN-0301 a
     *  wanted stack always meant a wanted server link. */
    private static final String KEY_SERVER_LINE = "server_line";

    /** AN-0226: per-AI-module switches live in the RCMOBILE_FPV store -
     *  the same file a GCS Config_Preference write lands on, so the web
     *  flips them the same way the AI tab does. DeConfigSync hears every
     *  write there and applies the transition live. */
    private static final String KEY_MODULE_SUFFIX_ENABLE = "_enabled";
    private static final String KEY_MODULE_SUFFIX_AUTOSTART = "_autostart";

    /** Settings switch that gates the experimental AI and DE-IO surface. */
    private static final String KEY_EXPERIMENTAL_FEATURES = "experimental_features";

    /** Poll cadence while waiting for the outgoing stack to go offline. */
    private static final long POLL_MS = 250;
    /**
     * Max wait for a clean logout before starting the other stack anyway -
     * a socket that never finishes closing is already not an online party.
     */
    private static final long WAIT_TIMEOUT_MS = 8000;
    private static final long SSL_VERIFY_WATCH_MS = 30_000;

    /** DE-0029: points at which the andruav_phone bus presence is checked
     *  and the module service START is re-sent when it is still absent. */
    private static final long[] MODULE_BUS_VERIFY_MS = {5_000, 20_000, 60_000};

    /** START DeAndroidModuleService, with a plain startService fallback
     *  when the foreground-service call is denied (background start). */
    private static void startAndroidModuleService(final Context app) {
        final Intent moduleIntent = new Intent(app, DeAndroidModuleService.class)
                .setAction(DeAndroidModuleService.ACTION_START);
        try {
            ContextCompat.startForegroundService(app, moduleIntent);
            return;
        } catch (Exception e) {
            Log.e(TAG, "cannot startForegroundService DeAndroidModuleService", e);
        }
        try {
            app.startService(moduleIntent);
        } catch (Exception e) {
            Log.e(TAG, "cannot startService DeAndroidModuleService", e);
        }
    }

    /** DE-0103: built lazily - eager construction kept the class unloadable
     *  under plain JUnit (no Looper), which hid the watch decision from
     *  unit tests. */
    private static Handler sHandler;

    private static Handler handler() {
        if (sHandler == null) sHandler = new Handler(Looper.getMainLooper());
        return sHandler;
    }

    /*** Bumped per switch so a stale pending wait cannot fire after a newer toggle. */
    private static int sSwitchGeneration;

    /**
     * True while the user wants the native stack up (AN-0064). Explicit
     * disconnects clear it so auto-resume paths (the link guardian via
     * {@link App#resumeLink} and {@link App#startAndruavWS}) cannot
     * resurrect the stack; an explicit connect or the setting's ON switch
     * sets it again. In-memory only: a process restart defaults it true so
     * a pref-on unit still auto-starts on boot.
     */
    private static volatile boolean sNativeWanted = true;

    /**
     * AN-0132: the --auth_verify_ssl value the running de_comm was started
     * with. Set each time the supervisor builds de_comm's argv, so it shows
     * what de_comm really does, not what the preferences say now (a pref
     * edit only reaches de_comm on its next start).
     */
    private static volatile boolean sCommVerifySsl;

    /**
     * AN-0301: true while the stack should hold a server link (Mission
     * Server CONNECT). False while only the FCB CONNECT keeps the stack up:
     * de_comm then runs with --server_line false - the module bus only.
     */
    private static volatile boolean sServerLine;

    /** AN-0301: the --server_line value the running de_comm was started
     *  with; null before the first start in this process. */
    private static volatile Boolean sCommStartedLine;

    /** AN-0301: true from a stack bring-up until the full stop. */
    private static volatile boolean sStackUp;

    /** AN-0301: true when this main process started de_comm and de_mavlink
     *  since the last full stop - a later bring-up must not START them
     *  again (a repeated START restarts the module). */
    private static volatile boolean sModulesStartedHere;

    private NativeUnitController() {
    }

    /**
     * AN-0301: the stack rule, kept pure for JUnit. The stack runs while
     * the server CONNECT (with an account) or the FCB CONNECT is on; the
     * server line is on only for a wanted server with an account.
     */
    static final class StackPlan {
        final boolean stackUp;
        final boolean serverLine;

        StackPlan(final boolean stackUp, final boolean serverLine) {
            this.stackUp = stackUp;
            this.serverLine = serverLine;
        }
    }

    static StackPlan planStack(final boolean serverWanted, final boolean hasAccount,
                               final boolean fcbWanted) {
        final boolean serverLine = serverWanted && hasAccount;
        return new StackPlan(serverLine || fcbWanted, serverLine);
    }

    /**
     * AN-0301: a bring-up sends START only to a module that does not run,
     * or that an earlier main process started (adopt keeps the old START).
     * A START to a module this process already runs restarts it - the
     * line change and config bounces handle the real restarts.
     */
    static boolean moduleNeedsStart(final boolean running, final boolean startedHere) {
        return !(running && startedHere);
    }

    /** AN-0301: a running de_comm restarts when its server line must change. */
    static boolean commNeedsRestart(final boolean commRunning, final Boolean startedLine,
                                    final boolean wantLine) {
        return commRunning && (startedLine != null) && (startedLine != wantLine);
    }

    /** AN-0301: de_comm's argv - the connection settings plus the server line. */
    static String[] withServerLine(final String[] commArgs, final boolean serverLine) {
        final String[] base = (commArgs == null) ? new String[0] : commArgs;
        final String[] args = java.util.Arrays.copyOf(base, base.length + 2);
        args[base.length] = "--server_line";
        args[base.length + 1] = Boolean.toString(serverLine);
        return args;
    }

    /**
     * C6 (AN-0054): the Java stack is hidden - native is the only mode.
     * Kept as a method so the native-mode branches callers already have
     * stay untouched.
     */
    public static boolean isNativeMode() {
        return true;
    }

    /**
     * The setting changed: persist it, then run the stack switch. With the
     * Java stack gone (C6) the ON path just brings the native stack up and
     * the OFF path takes it down - there is nothing to wait for or restore.
     */
    public static synchronized void applyMode(final Context context, final boolean nativeOn) {
        final Context app = context.getApplicationContext();
        Preference.isNativeUnitEnabled(null, nativeOn);
        ++sSwitchGeneration;
        if (nativeOn) {
            Log.i(TAG, "switching to native stack");
            sNativeWanted = true;
            startNativeStack(app);
        } else {
            Log.i(TAG, "native stack off");
            stopNativeStack(app);
        }
    }

    /**
     * Idempotent native-stack bring-up: regenerate module configs (catches
     * up edits made while the stack was off), arm the config sync listener,
     * start the supervised modules and the app module service.
     */
    public static void startNativeStack(final Context context) {
        if (!sNativeWanted) {
            // User disconnected; only an explicit connect re-arms it.
            return;
        }
        final Context app = context.getApplicationContext();
        final StackPlan plan = planStack(true, !PreferenceValidator.isInvalidLoginCode(),
                Preference.isFCBLinkEnabled(null));
        if (!plan.stackUp) {
            // DE-0138: no account - de_comm cannot authenticate, so no
            // entry point (CONNECT, auto-start, resumeLink) may bring
            // the stack up. The UI sends the user to the login screen.
            Log.i(TAG, "native stack start refused - no access code");
            return;
        }
        // AN-0301: no account but the FCB is on - the stack runs for the
        // flight controller with the server line off.
        bringUpStack(app, plan.serverLine);
    }

    /**
     * AN-0301: brings the stack back after a main-process restart (boot,
     * killed process, link resume) with the server line it had: a stack
     * kept up by the FCB CONNECT alone must not go online by itself.
     */
    public static void resumeNativeStack(final Context context) {
        final Context app = context.getApplicationContext();
        if (persistedServerLine(app)) {
            startNativeStack(app);
        } else if (Preference.isFCBLinkEnabled(null)) {
            bringUpStack(app, false);
        }
    }

    /**
     * AN-0301: the FCB sheet CONNECT. With the stack down (no server
     * CONNECT) it starts de_comm as the local bus - server line off - and
     * de_mavlink with the saved FC link. With the stack up, DeConfigSync
     * already restarts de_mavlink on the link switch.
     */
    public static void connectFcbStack(final Context context) {
        if (isNativeStackActive()) {
            return;
        }
        bringUpStack(context.getApplicationContext(), false);
    }

    /**
     * AN-0301: the FCB sheet DISCONNECT. A stack that only the FCB kept
     * up stops; with the server line on the stack stays and de_mavlink
     * restarts with no FC link (DeConfigSync). Call it before the link
     * switch flips, so the stop disarms DeConfigSync first.
     *
     * @return true when the stack is stopping.
     */
    public static boolean disconnectFcbStack(final Context context) {
        if (!isNativeStackActive() || sServerLine) {
            return false;
        }
        stopNativeStack(context);
        return true;
    }

    /**
     * AN-0301: the Mission Server DISCONNECT. With the FCB link on the
     * stack stays up and only de_comm restarts with the server line off,
     * so de_mavlink keeps its process; otherwise the whole stack stops.
     *
     * @return true when the stack is stopping, false when it keeps running.
     */
    public static boolean disconnectServer(final Context context) {
        final Context app = context.getApplicationContext();
        final StackPlan plan = planStack(false, true, Preference.isFCBLinkEnabled(null));
        if (!plan.stackUp || !isNativeStackActive()) {
            stopNativeStack(app);
            return true;
        }
        sNativeWanted = false;
        setServerLine(app, false);
        ap.andruav_ap.communication.NativeUnitMirror.clearOwnUdpProxy();
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        supervisor.init(app);
        // an unknown start line (de_comm adopted from an earlier main
        // process) restarts too - it may hold the server link
        if (!Boolean.FALSE.equals(sCommStartedLine)
                || supervisor.getState(DeUnitSupervisor.Module.DE_COMM)
                != DeUnitSupervisor.State.RUNNING) {
            bounceModule(supervisor, DeUnitSupervisor.Module.DE_COMM);
        }
        Log.i(TAG, "server line off - the stack stays up for the FCB");
        return false;
    }

    private static boolean persistedServerLine(final Context app) {
        return app.getSharedPreferences(PREFS_STACK, Context.MODE_PRIVATE)
                .getBoolean(KEY_SERVER_LINE, true);
    }

    private static void setServerLine(final Context app, final boolean on) {
        sServerLine = on;
        app.getSharedPreferences(PREFS_STACK, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SERVER_LINE, on).apply();
    }

    /**
     * The shared bring-up: regenerate module configs (catches up edits
     * made while the stack was off), arm the config sync listener, start
     * the supervised modules and the app module service. AN-0301:
     * {@code serverLine} false starts de_comm as the module bus only.
     */
    private static void bringUpStack(final Context app, final boolean serverLine) {
        // the line a de_comm adopted from an earlier main process runs with
        final boolean previousLine = persistedServerLine(app);
        sStackUp = true;
        setStackWanted(app, true);
        setServerLine(app, serverLine);
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        supervisor.init(app);
        // de_comm gets its connection settings and de_mavlink its FC link
        // (FCB screen) on the command line, read
        // fresh from the preferences on every (re)start.
        supervisor.setArgsProvider(module -> {
            if (module == DeUnitSupervisor.Module.DE_COMM) {
                final String[] args = DeConfigGenerator.commArgs();
                sCommVerifySsl = DeConfigWriter.verifySsl(args);
                // AN-0301: read at every (re)start, so a bounce applies
                // the line the stack wants now.
                final boolean line = sServerLine;
                sCommStartedLine = line;
                return withServerLine(args, line);
            }
            if (module == DeUnitSupervisor.Module.DE_MAVLINK) {
                return DeConfigGenerator.mavlinkArgs();
            }
            // de_perceive, de_precland and de_tracker take no extra argv -
            // their config files carry everything (the frame-bus socket is
            // generated into them). In particular de_precland must NOT
            // see de_mavlink's FC-link args.
            return null;
        });

        List<String> changed = regenerateQuietly(app);
        DeConfigSync.start(app);
        // AN-0223: watch the memory split while the stack is up and
        // degrade the camera/module set before the kernel kills us.
        DeviceMemoryMonitor.start(app);

        final boolean commWasUp = supervisor.getState(DeUnitSupervisor.Module.DE_COMM)
                == DeUnitSupervisor.State.RUNNING;
        final boolean mavWasUp = supervisor.getState(DeUnitSupervisor.Module.DE_MAVLINK)
                == DeUnitSupervisor.State.RUNNING;
        if (commWasUp && (sCommStartedLine == null)) {
            // AN-0301: this process did not start de_comm - it runs with
            // the line the stack had before this call
            sCommStartedLine = previousLine;
        }

        final boolean perceiveWasUp = supervisor.getState(DeUnitSupervisor.Module.DE_PERCEIVE)
                == DeUnitSupervisor.State.RUNNING;

        final boolean startedHere = sModulesStartedHere;
        if (moduleNeedsStart(commWasUp, startedHere)) {
            supervisor.start(DeUnitSupervisor.Module.DE_COMM);
        }
        if (moduleNeedsStart(mavWasUp, startedHere)) {
            supervisor.start(DeUnitSupervisor.Module.DE_MAVLINK);
        }
        sModulesStartedHere = true;

        // A config that changed while a module was already running only
        // takes effect on process restart - bounce that module.
        if (commWasUp && (changed.contains(DeConfigGenerator.COMM)
                || commNeedsRestart(true, sCommStartedLine, serverLine))) {
            // AN-0301: a server CONNECT on a stack the FCB kept up turns
            // the line on - de_comm restarts, de_mavlink keeps running.
            bounceModule(supervisor, DeUnitSupervisor.Module.DE_COMM);
        }
        if (mavWasUp && changed.contains(DeConfigGenerator.MAVLINK)) {
            bounceModule(supervisor, DeUnitSupervisor.Module.DE_MAVLINK);
        }
        // DE-0256: de_perceive reads its config at start too.
        // DE-0259: no bounce when the same change also disabled the
        // frame bus - then the module has no frame source at all and
        // the start below skips it anyway.
        if (perceiveWasUp && changed.contains(DeConfigGenerator.PERCEIVE)
                && ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled
                && isModuleEnabled(app, DeUnitSupervisor.Module.DE_PERCEIVE)) {
            bounceModule(supervisor, DeUnitSupervisor.Module.DE_PERCEIVE);
        }

        // AN-0197: the frame bus comes up with the unit - it is the
        // Android v4l2loopback, so consumers find the socket even while
        // no WebRTC session runs (a replay_file config feeds it instead
        // of the camera on the emulator).
        // AN-0200: de_perceive rides the same camera feature - the bus is
        // its frame source, so it starts and stops with it. When the bus
        // is disabled in framebus.config.json there is no source, so the
        // process never starts at all.
        // AN-0226: the bus only holds the camera while at least one AI
        // module may run; with all three disabled it stays down and the
        // torch path keeps the camera. Each module also needs its own
        // enable + auto-start switches to ride the stack bring-up.
        final boolean busEnabled =
                ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled;
        if (busEnabled && anyBusConsumerEnabled(app)) {
            FrameBusCamera.start(app);
        }
        if (busEnabled) {
            startAiModuleIfWanted(app, supervisor, DeUnitSupervisor.Module.DE_PERCEIVE);
            startAiModuleIfWanted(app, supervisor, DeUnitSupervisor.Module.DE_PRECLAND);
            startAiModuleIfWanted(app, supervisor, DeUnitSupervisor.Module.DE_TRACKER);
        }

        // B2: the app-side databus module (capability surface) joins the unit.
        // DE-0029: a single START is not reliable - a background-start denial
        // or a late module init leaves andruav_phone off the bus forever, so
        // verify the bus client attached and retry the START a few times.
        startAndroidModuleService(app);
        final int busCheckGen = sSwitchGeneration;
        for (final long delay : MODULE_BUS_VERIFY_MS) {
            handler().postDelayed(() -> {
                if (busCheckGen != sSwitchGeneration || !sStackUp) {
                    return;
                }
                if (com.andruav.AndruavEngine.getAndruavWS() instanceof AndruavDeBusClient) {
                    return;   // andruav_phone is on the bus
                }
                Log.w(TAG, "andruav_phone not on the bus after "
                        + delay + "ms - re-starting DeAndroidModuleService");
                startAndroidModuleService(app);
            }, delay);
        }
        // When the user requires strict SSL verification, a comm line that
        // never comes online most likely means the server certificate failed
        // verification (de_comm cannot tell Java which curl error it hit).
        // Watch once per bring-up and offer the user an escape hatch.
        // The post also requires sCommVerifySsl - the flag the running
        // de_comm was started with: an IP-literal auth host runs verify off
        // even when req_ssl is on, so there the cert cannot be the cause.
        if (serverLine && Preference.isRequireSSL(null)) {
            final int generation = sSwitchGeneration;
            handler().postDelayed(() -> {
                if (generation != sSwitchGeneration || !sNativeWanted || !sServerLine) {
                    return;
                }
                if (!sslVerifyWatchPosts(sCommVerifySsl, isCommLineOnline())) {
                    return;
                }
                EventBus.getDefault().post(new Event_SSLVerifyFailed());
            }, SSL_VERIFY_WATCH_MS);
        }
        Log.i(TAG, "native stack start requested (server line " + serverLine + ")");
    }

    /**
     * True when the stack was up and not disconnected by the user when the
     * main process last ran - the app was killed, not stopped.
     */
    public static boolean wasStackWanted(final Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_STACK, Context.MODE_PRIVATE)
                .getBoolean(KEY_STACK_WANTED, false);
    }

    private static void setStackWanted(final Context app, final boolean wanted) {
        app.getSharedPreferences(PREFS_STACK, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_STACK_WANTED, wanted).apply();
    }

    /**
     * User-initiated connect (AN-0064): re-arms {@link #sNativeWanted}, then
     * brings the stack up. Auto-resume paths call {@link #startNativeStack}
     * directly and stay gated by the flag.
     */
    public static void connectNative(final Context context) {
        sNativeWanted = true;
        startNativeStack(context);
    }

    /**
     * Idempotent native-stack teardown: app module first (it leaves
     * de_comm's registry cleanly), then the supervised module processes.
     */
    public static void stopNativeStack(final Context context) {
        sNativeWanted = false;
        sStackUp = false;
        sModulesStartedHere = false;
        final Context app = context.getApplicationContext();
        setStackWanted(app, false);
        setServerLine(app, false);
        // AN-0064: the config sync fires ACTION_START straight at the module
        // services on a config change, bypassing the supervisor and the
        // wanted flag - disarm it while the user has the stack off.
        DeConfigSync.stop(app);
        // AN-0223: disarm the memory monitor first - a recovery edge while
        // the stack tears down must not restart a module being stopped.
        DeviceMemoryMonitor.stop();
        app.startService(new Intent(app, DeAndroidModuleService.class)
                .setAction(DeAndroidModuleService.ACTION_STOP));
        // de_perceive, de_precland and de_tracker stop before their
        // frame source goes away.
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        supervisor.init(app);
        supervisor.stop(DeUnitSupervisor.Module.DE_PERCEIVE);
        supervisor.stop(DeUnitSupervisor.Module.DE_PRECLAND);
        supervisor.stop(DeUnitSupervisor.Module.DE_TRACKER);
        FrameBusCamera.stop();
        supervisor.stop(DeUnitSupervisor.Module.DE_COMM);
        supervisor.stop(DeUnitSupervisor.Module.DE_MAVLINK);
        ap.andruav_ap.communication.NativeUnitMirror.clearOwnUdpProxy();
        Log.i(TAG, "native stack stop requested");
    }

    /**
     * The Settings experimental-features switch. Fresh installs default off.
     * On an upgrade the first read migrates it on when the legacy AI-module
     * state (default-enabled keys) leaves at least one AI module enabled, so
     * an existing user keeps the surface the old version exposed.
     */
    public static boolean isExperimentalFeaturesEnabled(final Context context) {
        final Context app = context.getApplicationContext();
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        final boolean hasStoredValue = prefs.contains(KEY_EXPERIMENTAL_FEATURES);
        final boolean enabled = experimentalFeaturesValue(
                hasStoredValue,
                prefs.getBoolean(KEY_EXPERIMENTAL_FEATURES, false),
                isUpgradedInstall(app),
                anyAiModuleEnabledLegacy(app));
        if (!hasStoredValue) {
            prefs.edit().putBoolean(KEY_EXPERIMENTAL_FEATURES, enabled).apply();
        }
        return enabled;
    }

    /** The migration decision, kept pure for unit tests. */
    static boolean experimentalFeaturesValue(final boolean hasStoredValue,
                                             final boolean storedValue,
                                             final boolean upgradedInstall,
                                             final boolean anyAiModuleEnabled) {
        if (hasStoredValue) {
            return storedValue;
        }
        return upgradedInstall && anyAiModuleEnabled;
    }

    /** Package-manager upgrade detection, kept pure for unit tests. */
    static boolean upgradedInstall(final long firstInstallTime, final long lastUpdateTime) {
        return lastUpdateTime > firstInstallTime;
    }

    private static boolean isUpgradedInstall(final Context app) {
        try {
            final PackageInfo info;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                info = app.getPackageManager().getPackageInfo(app.getPackageName(),
                        PackageManager.PackageInfoFlags.of(0));
            } else {
                info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            }
            return upgradedInstall(info.firstInstallTime, info.lastUpdateTime);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /**
     * AN-0226: the AI tab's ENABLE switch - the module's license to run.
     * de_comm and de_mavlink are not gated (they are the stack itself),
     * so they read enabled always. AI modules read disabled while the
     * experimental-features switch is off; while it is on the stored flag
     * defaults true, so the behavior matches the pre-gate versions.
     */
    public static boolean isModuleEnabled(final Context context,
                                          final DeUnitSupervisor.Module module) {
        if (!isAiModule(module)) {
            return true;
        }
        if (!isExperimentalFeaturesEnabled(context)) {
            return false;
        }
        return modulePrefs(context.getApplicationContext())
                .getBoolean(modulePrefKey(module, KEY_MODULE_SUFFIX_ENABLE), true);
    }

    /**
     * AN-0226: the AI tab's AUTO-START switch - the module rides the
     * native-stack bring-up. An enabled module with auto-start off is
     * only started on demand (a flag flip through DeConfigSync, a config
     * restart), never automatically. The experimental gate reads as
     * auto-start off too, so no config path can resurrect a hidden module.
     */
    public static boolean isModuleAutoStart(final Context context,
                                            final DeUnitSupervisor.Module module) {
        if (!isAiModule(module)) {
            return true;
        }
        if (!isExperimentalFeaturesEnabled(context)) {
            return false;
        }
        return modulePrefs(context.getApplicationContext())
                .getBoolean(modulePrefKey(module, KEY_MODULE_SUFFIX_AUTOSTART), true);
    }

    /** The ENABLE write path the AI tab uses: persist, stop a running
     *  module on disable, then keep the frame bus in step. AN-0254: an
     *  enable while the stack runs starts the module at once; with the
     *  stack down the module joins on the next stack start (AUTO-START). */
    public static void applyModuleEnabled(final Context context,
                                          final DeUnitSupervisor.Module module,
                                          final boolean enabled) {
        final Context app = context.getApplicationContext();
        modulePrefs(app).edit()
                .putBoolean(modulePrefKey(module, KEY_MODULE_SUFFIX_ENABLE), enabled)
                .apply();
        if (!enabled) {
            DeUnitSupervisor.get().stop(module);
        }
        syncFrameBusConsumers(app);
        if (startOnEnable(enabled && isAiModule(module) && isModuleEnabled(app, module),
                isNativeStackActive(),
                ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled)) {
            DeUnitSupervisor.get().start(module);
        }
    }

    /** AN-0254: ENABLE on starts the module at once only while the native
     *  stack runs and the frame bus (its frame source) is enabled. */
    static boolean startOnEnable(final boolean enabled, final boolean stackActive,
                                 final boolean busEnabled) {
        return enabled && stackActive && busEnabled;
    }

    /** The AUTO-START write path - persist only; DeConfigSync sees the
     *  pref write and starts a stopped enabled module live. */
    public static void applyModuleAutoStart(final Context context,
                                            final DeUnitSupervisor.Module module,
                                            final boolean autoStart) {
        modulePrefs(context.getApplicationContext()).edit()
                .putBoolean(modulePrefKey(module, KEY_MODULE_SUFFIX_AUTOSTART), autoStart)
                .apply();
    }

    /** True while at least one AI module is enabled - the frame bus only
     *  runs then, so a fully disabled set releases the camera. */
    public static boolean anyBusConsumerEnabled(final Context context) {
        final Context app = context.getApplicationContext();
        return isModuleEnabled(app, DeUnitSupervisor.Module.DE_PERCEIVE)
                || isModuleEnabled(app, DeUnitSupervisor.Module.DE_PRECLAND)
                || isModuleEnabled(app, DeUnitSupervisor.Module.DE_TRACKER);
    }

    /**
     * AN-0226: keep the frame bus in step with the enabled set while the
     * stack runs - stop it (releasing the camera for the torch) once the
     * last consumer is disabled, bring it back when one is re-enabled.
     * A no-op while the stack is down; the bring-up decides then.
     */
    public static void syncFrameBusConsumers(final Context context) {
        final Context app = context.getApplicationContext();
        if (!isNativeStackActive()) {
            return;
        }
        if (ap.andruav_ap.denative.framebus.FrameBusConfig.load(app).enabled
                && anyBusConsumerEnabled(app)) {
            FrameBusCamera.start(app);
        } else {
            FrameBusCamera.stop();
        }
    }

    /** The three frame-bus consumers the AI tab governs. */
    public static boolean isAiModule(final DeUnitSupervisor.Module module) {
        return module == DeUnitSupervisor.Module.DE_PERCEIVE
                || module == DeUnitSupervisor.Module.DE_PRECLAND
                || module == DeUnitSupervisor.Module.DE_TRACKER;
    }

    private static void startAiModuleIfWanted(final Context app,
                                              final DeUnitSupervisor supervisor,
                                              final DeUnitSupervisor.Module module) {
        if (isModuleEnabled(app, module) && isModuleAutoStart(app, module)) {
            supervisor.start(module);
        }
    }

    private static boolean anyAiModuleEnabledLegacy(final Context app) {
        return legacyModuleEnabled(app, DeUnitSupervisor.Module.DE_PERCEIVE)
                || legacyModuleEnabled(app, DeUnitSupervisor.Module.DE_PRECLAND)
                || legacyModuleEnabled(app, DeUnitSupervisor.Module.DE_TRACKER);
    }

    /** The pre-gate enable read: the stored flag with its old default true. */
    private static boolean legacyModuleEnabled(final Context app,
                                               final DeUnitSupervisor.Module module) {
        return modulePrefs(app).getBoolean(modulePrefKey(module, KEY_MODULE_SUFFIX_ENABLE), true);
    }

    private static android.content.SharedPreferences modulePrefs(final Context app) {
        return app.getSharedPreferences(Preference.PREFS_COUNT, Context.MODE_PRIVATE);
    }

    private static String modulePrefKey(final DeUnitSupervisor.Module module,
                                        final String suffix) {
        return module.name().toLowerCase(java.util.Locale.US) + suffix;
    }

    /**
     * True while the native stack is wanted up - drives the home-screen
     * connect toggle in native mode.
     */
    public static boolean isNativeStackActive() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        return supervisor.getState(DeUnitSupervisor.Module.DE_COMM)
                != DeUnitSupervisor.State.STOPPED
                || supervisor.getState(DeUnitSupervisor.Module.DE_MAVLINK)
                != DeUnitSupervisor.State.STOPPED;
    }

    /**
     * AN-0052: the comm-server link state de_comm reports on the
     * databus (9100 {@code ms.g} socket status / 1061 {@code d_cl_*}
     * events, F5 AN-0072) - the "connected" signal for native mode.
     * The WS socket state cannot stand in for it:
     * {@link AndruavDeBusClient} ties it to the module socket lifetime,
     * which survives a dropped server link.
     */
    public static boolean isCommLineOnline() {
        return AndruavDeBusClient.commLineOnline();
    }

    /**
     * AN-0132: true only while de_comm runs and was started with TLS
     * certificate verification on. An IP-literal auth host or req_ssl off
     * starts it with --auth_verify_ssl false, so this is false then.
     */
    public static boolean isCommTlsVerified() {
        return sCommVerifySsl && isServerLineWanted();
    }

    /**
     * AN-0301: true while the stack runs with the server line on - drives
     * the Mission Server card (CONNECT/DISCONNECT, Connecting). A stack the
     * FCB CONNECT alone keeps up reads false: the server is disconnected.
     */
    public static boolean isServerLineWanted() {
        return sServerLine && isNativeStackActive();
    }

    /**
     * DE-0103: the SSL-verify watch's post decision, kept pure so it runs
     * under plain JUnit. The event posts only when the running de_comm
     * verifies TLS ({@link #sCommVerifySsl} - off for IP-literal auth
     * hosts even with req_ssl on) and the comm line is still down.
     */
    public static boolean sslVerifyWatchPosts(final boolean commVerifySsl,
                                              final boolean commOnline) {
        return commVerifySsl && !commOnline;
    }

    /**
     * AN-0052: the {@link AndruavWSClientBase} socket state the legacy
     * connection gating (menu items, tile enablement, Com tile) should
     * apply in native mode: {@code SOCKETSTATE_REGISTERED} only while
     * the comm line is up, {@code SOCKETSTATE_DISCONNECTED} once the
     * module stack is off, {@code SOCKETSTATE_CONNECTED} while modules
     * run but the server link is down or not yet reported.
     */
    public static int effectiveSocketState() {
        // AN-0301: a stack up for the FCB only has no server link.
        if (!isServerLineWanted()) {
            return AndruavWSClientBase.SOCKETSTATE_DISCONNECTED;
        }
        return isCommLineOnline()
                ? AndruavWSClientBase.SOCKETSTATE_REGISTERED
                : AndruavWSClientBase.SOCKETSTATE_CONNECTED;
    }

    /** One-line stack state for the home screen, e.g. appended to the server subtitle. */
    public static String describeNativeState() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        return "native unit · de_comm " + supervisor.getState(DeUnitSupervisor.Module.DE_COMM)
                + " · de_mavlink " + supervisor.getState(DeUnitSupervisor.Module.DE_MAVLINK)
                + " · de_perceive " + supervisor.getState(DeUnitSupervisor.Module.DE_PERCEIVE)
                + " · de_precland " + supervisor.getState(DeUnitSupervisor.Module.DE_PRECLAND)
                + " · de_tracker " + supervisor.getState(DeUnitSupervisor.Module.DE_TRACKER);
    }

    /**
     * Application.onCreate also runs inside the {@code :de_*} module
     * processes; only the main process may own the supervisor.
     */
    public static boolean isMainProcess(final Context context) {
        final String packageName = context.getPackageName();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            final String proc = Application.getProcessName();
            return proc == null || packageName.equals(proc);
        }
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/cmdline"))) {
            String name = reader.readLine();
            if (name == null) {
                return false;
            }
            final int nul = name.indexOf('\0');
            if (nul > 0) {
                name = name.substring(0, nul);
            }
            return packageName.equals(name.trim());
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isNativeStackDown() {
        final DeUnitSupervisor supervisor = DeUnitSupervisor.get();
        return supervisor.getPid(DeUnitSupervisor.Module.DE_COMM) <= 0
                && supervisor.getPid(DeUnitSupervisor.Module.DE_MAVLINK) <= 0;
    }

    /**
     * Runs {@code then} on the main thread once de_comm and de_mavlink are
     * both gone (or after the usual timeout), e.g. to drop a "stopping" UI.
     */
    public static void whenNativeStackDown(final Runnable then) {
        waitFor("native stack down (ui)", sSwitchGeneration, NativeUnitController::isNativeStackDown, then);
    }

    private static void waitFor(final String what, final int generation, final BooleanSupplier down,
                                final Runnable then) {
        final long deadline = SystemClock.elapsedRealtime() + WAIT_TIMEOUT_MS;
        handler().post(new Runnable() {
            @Override
            public void run() {
                if (generation != sSwitchGeneration) {
                    return;
                }
                if (down.getAsBoolean()) {
                    then.run();
                } else if (SystemClock.elapsedRealtime() >= deadline) {
                    Log.w(TAG, "timeout waiting for " + what + " - starting anyway");
                    then.run();
                } else {
                    handler().postDelayed(this, POLL_MS);
                }
            }
        });
    }

    private static void bounceModule(final DeUnitSupervisor supervisor,
                                     final DeUnitSupervisor.Module module) {
        // STOP then START reach the service in order, so the module comes
        // back on the regenerated config without a manual delay.
        supervisor.stop(module);
        supervisor.start(module);
    }

    private static List<String> regenerateQuietly(final Context app) {
        try {
            return DeConfigGenerator.regenerate(app);
        } catch (Exception e) {
            Log.e(TAG, "config regeneration failed", e);
            return java.util.Collections.emptyList();
        }
    }
}
