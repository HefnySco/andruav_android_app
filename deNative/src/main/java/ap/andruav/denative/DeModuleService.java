package ap.andruav.denative;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Hosts one DroneEngage native module in its own process (megaplan N1).
 * The concrete subclass names the module and its argv; the process is set
 * in the manifest (android:process=":de_<module>").
 */
public abstract class DeModuleService extends Service {

    public static final String ACTION_START = "ap.andruav.denative.START";
    public static final String ACTION_STOP = "ap.andruav.denative.STOP";
    /**
     * String[] appended to the module argv on START. The host app passes the
     * connection settings this way so they never have to live in the
     * module's config file.
     */
    public static final String EXTRA_ARGS = "ap.andruav.denative.ARGS";

    private static final String TAG = "DeModuleService";
    // AN-0114: all module FGS post into the app's single "DroneEngage unit"
    // entry (channel/id kept in sync with ap.andruav_ap.Notification).
    private static final String CHANNEL_ID = "de_unit";
    private static final int NOTIFICATION_ID = 62008;
    private static final long STOP_GRACE_MS = 5000;
    /* DE-0242: after stopSelf() the process must stay up until
     * ActivityManager has finished the destroy handshake - a SIGKILL
     * that lands first makes the death look like a crash, the
     * outstanding deliveries are rescheduled to the next process and
     * the restart loop returns (start -> self-kill). */
    private static final long STOP_KILL_DELAY_MS = 1000;

    static {
        System.loadLibrary("de_host");
    }

    static class ModuleRunController {
        private Thread moduleThread;
        private long generation;
        private boolean runReserved;
        private boolean stopRequested;

        synchronized Thread liveThread() {
            if (moduleThread != null && !moduleThread.isAlive()) {
                moduleThread = null;
            }
            return moduleThread;
        }

        synchronized long reserveRun() {
            generation++;
            runReserved = true;
            stopRequested = false;
            return generation;
        }

        synchronized void attachThread(final long runGeneration, final Thread thread) {
            if (runReserved && runGeneration == generation) {
                moduleThread = thread;
            }
        }

        synchronized boolean requestStop() {
            if (!runReserved) {
                return false;
            }
            stopRequested = true;
            return true;
        }

        synchronized boolean stopAtStart(final long runGeneration) {
            return runReserved && runGeneration == generation && stopRequested;
        }

        synchronized void cancelReservation(final long runGeneration) {
            if (runReserved && runGeneration == generation) {
                runReserved = false;
                stopRequested = false;
            }
        }

        synchronized void finishRun(final long runGeneration, final Thread thread) {
            if (runGeneration == generation) {
                runReserved = false;
                stopRequested = false;
            }
            if (moduleThread == thread) {
                moduleThread = null;
            }
        }
    }

    private static final ModuleRunController RUN_CONTROL = new ModuleRunController();

    private final IBinder binder = new Binder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable killProcessRunnable =
            () -> Process.killProcess(Process.myPid());
    // Held while the module runs: with the screen off, Doze and Wi-Fi power
    // save otherwise stretch de_comm's server pings and the UDP telemetry
    // until the server drops the unit.
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    protected abstract String getModuleName();

    protected abstract String[] getModuleArgv();

    /**
     * Runs after configs are prepared and before the native thread starts.
     * Modules that need a Java-side companion (e.g. the FC link bridge)
     * start it here.
     */
    protected void onModuleStarting(File workDir) {
    }

    private native boolean nativeBeginRun(long generation);

    private native void nativeCancelRun(long generation);

    private native int nativeRun(String libName, String workDir, String[] argv,
                                 long generation, boolean stopAtStart);

    private native void nativeRequestStop();

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundNotification();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopModule(startId, (flags & START_FLAG_REDELIVERY) != 0);
        } else if (intent != null && ACTION_START.equals(intent.getAction())) {
            /* a START outlives any scheduled stop-kill - the module this
             * process is about to host must not die for an old stop
             * decision. */
            mainHandler.removeCallbacks(killProcessRunnable);
            startModule(intent.getStringArrayExtra(EXTRA_ARGS));
        }
        // AN-0064: START_STICKY resurrected killed services with a null
        // intent and restarted the module behind the supervisor's back
        // (explicit disconnects and the stopService path came back alive).
        // Restart policy belongs to DeUnitSupervisor - it tracks wanted
        // state and applies the backoff.
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        RUN_CONTROL.requestStop();
        nativeRequestStop();
        releaseLocks();
        super.onDestroy();
    }

    private void startModule(final String[] extraArgs) {
        final Thread previousThread = RUN_CONTROL.liveThread();
        if (previousThread != null) {
            /* DE-0048: a repeated START must re-initialize the native
             * module - de_override configs only apply at native start,
             * so a live module would keep its stale workdir config.
             * Stop it first (in-process, unlike stopModule's kill). */
            Log.i(TAG, getModuleName() + " restart on repeated START");
            RUN_CONTROL.requestStop();
            nativeRequestStop();
            try {
                previousThread.join(STOP_GRACE_MS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (previousThread.isAlive()) {
                /* DE-0084: the old nativeRun did not end in time. Never
                 * start a second one next to it (no double init). */
                Log.e(TAG, getModuleName() + " repeated START refused: previous native run still active in this process");
                return;
            }
            releaseLocks();
        }
        final File workDir = new File(getFilesDir(), getModuleName());
        //noinspection ResultOfMethodCallIgnored
        workDir.mkdirs();
        copyAssetsIfMissing(workDir);
        applyOverrides(workDir);
        onModuleStarting(workDir);
        final long generation = RUN_CONTROL.reserveRun();
        if (!nativeBeginRun(generation)) {
            RUN_CONTROL.cancelReservation(generation);
            Log.e(TAG, getModuleName() + " START refused: native host already runs a module in this process");
            return;
        }
        acquireLocks();
        final Thread runThread = new Thread(() -> {
            try {
                final boolean stopAtStart = RUN_CONTROL.stopAtStart(generation);
                int rc = nativeRun(getModuleName(), workDir.getAbsolutePath(), argv(extraArgs),
                        generation, stopAtStart);
                Log.i(TAG, getModuleName() + " nativeRun returned " + rc);
            } finally {
                RUN_CONTROL.finishRun(generation, Thread.currentThread());
            }
        }, "de_" + getModuleName());
        RUN_CONTROL.attachThread(generation, runThread);
        try {
            runThread.start();
        } catch (RuntimeException e) {
            RUN_CONTROL.cancelReservation(generation);
            nativeCancelRun(generation);
            releaseLocks();
            throw e;
        }
    }

    private void acquireLocks() {
        final String tag = "andruav:de_" + getModuleName();
        try {
            if (wakeLock == null) {
                final PowerManager pm = getSystemService(PowerManager.class);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag);
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null) wakeLock.acquire();
            if (wifiLock == null) {
                final WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    // HIGH_PERF is a no-op from Android 14; still keeps the
                    // radio out of power save on older units.
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, tag);
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null) wifiLock.acquire();
        } catch (RuntimeException e) {
            Log.e(TAG, "cannot acquire locks for " + getModuleName(), e);
        }
    }

    private void releaseLocks() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    private String[] argv(String[] extraArgs) {
        final String[] base = getModuleArgv();
        if (extraArgs == null || extraArgs.length == 0) {
            return base;
        }
        final String[] all = new String[base.length + extraArgs.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(extraArgs, 0, all, base.length, extraArgs.length);
        return all;
    }

    private void stopModule(int startId, boolean redelivered) {
        if (redelivered) {
            /* DE-0242: a rescheduled STOP belongs to a process that
             * already died - a live module in this process was wanted
             * and must not stop for a stale command. Consume the
             * delivery only. */
            Log.i(TAG, getModuleName() + " stale redelivered STOP - consumed only");
            stopSelfResult(startId);
            return;
        }
        final Thread t = RUN_CONTROL.liveThread();
        RUN_CONTROL.requestStop();
        nativeRequestStop();
        if (t != null) {
            try {
                t.join(STOP_GRACE_MS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (t.isAlive()) {
                Log.e(TAG, getModuleName() + " stop still waits for the native run; no second run may start");
            }
            releaseLocks();
        }
        /* AN-0064 still wants the process gone so nothing native
         * survives a stop - even an empty process must exit or
         * `pidof` callers (and the sim) read the husk as a live
         * module. DE-0242: every START delivery stays outstanding
         * until the service is stopped, so startRequested was still
         * true at the kill - ActivityManager logged the death as a
         * crash, rescheduled the deliveries to the next process (which
         * self-killed on the replayed STOP) and throttled the restart.
         * stopSelf() clears the whole started state; the delay lets
         * AMS finish the destroy handshake and lets a following START
         * cancel the kill, so the death is clean - no crash restart,
         * no rescheduled deliveries. */
        stopSelf();
        mainHandler.postDelayed(killProcessRunnable, STOP_KILL_DELAY_MS);
    }

    private void copyAssetsIfMissing(File workDir) {
        final AssetManager assets = getAssets();
        try {
            String[] files = assets.list(getModuleName());
            if (files == null) {
                return;
            }
            for (String name : files) {
                File dest = new File(workDir, name);
                if (dest.exists()) {
                    continue;
                }
                copyStream(assets.open(getModuleName() + "/" + name), dest);
            }
        } catch (IOException e) {
            Log.e(TAG, "copyAssetsIfMissing failed for " + getModuleName(), e);
        }
    }

    // Files placed in Android/data/<pkg>/files/de_override/<module>/ (e.g. via
    // adb push by the sim) replace the stock config on the next START.
    private void applyOverrides(File workDir) {
        File overrideDir = new File(getExternalFilesDir("de_override"), getModuleName());
        File[] files = overrideDir.listFiles();
        if (files == null) {
            return;
        }
        for (File src : files) {
            try {
                copyStream(new java.io.FileInputStream(src), new File(workDir, src.getName()));
            } catch (IOException e) {
                Log.e(TAG, "applyOverrides failed on " + src.getName(), e);
            }
        }
    }

    private void copyStream(InputStream in, File dest) throws IOException {
        try (InputStream input = in; OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = input.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "DroneEngage unit", NotificationManager.IMPORTANCE_MIN);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private void startForegroundNotification() {
        Notification notification;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notification = new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("DroneEngage unit")
                    .setContentText(getModuleName() + " running")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .build();
        } else {
            notification = new Notification.Builder(this)
                    .setContentTitle("DroneEngage unit")
                    .setContentText(getModuleName() + " running")
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .build();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
