package ap.andruav.denative;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * AN-0202: the app side of the de_perceive thermal governor fallback.
 *
 * The native governor reads AThermal_getCurrentThermalStatus directly on
 * API 30+; on older devices it falls back to thermal_feed.json, a small
 * file this class keeps updated inside the module work dir (the native
 * process's CWD). "status" carries the PowerManager thermal status (API
 * 29+ - same 0..6 scale as AThermal) and "temp10" the
 * ACTION_BATTERY_CHANGED temperature in tenths of a degree C, which the
 * native side maps to a level when no status exists.
 */
final class ThermalFeed {

    private static final String TAG = "ThermalFeed";
    private static final String FILE_NAME = "thermal_feed.json";

    private static ThermalFeed s_instance;

    private final Context appContext;
    private final File workDir;

    private int thermalStatus = -1;   // PowerManager THERMAL_STATUS_*; -1 absent
    private int batteryTemp10 = -1;   // ACTION_BATTERY_CHANGED EXTRA_TEMPERATURE

    private ThermalFeed(Context context, File workDir) {
        this.appContext = context.getApplicationContext();
        this.workDir = workDir;
    }

    /**
     * Starts (idempotently) the feed into the given module work dir.
     * There is no stop: the feed lives with the module process, which
     * DeModuleService kills on STOP.
     */
    static synchronized void start(Context context, File workDir) {
        if (s_instance == null) {
            s_instance = new ThermalFeed(context, workDir);
            s_instance.startLocked();
        }
    }

    private void startLocked() {
        // PowerManager thermal status (API 29+): the real thermal signal.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager pm = appContext.getSystemService(PowerManager.class);
            if (pm != null) {
                thermalStatus = pm.getCurrentThermalStatus();
                pm.addThermalStatusListener(appContext.getMainExecutor(),
                        status -> {
                            thermalStatus = status;
                            writeFile();
                        });
            }
        }

        // Battery temperature: the sticky broadcast delivers the first
        // value on registration (a system broadcast - no export flag).
        BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                batteryTemp10 = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                writeFile();
            }
        };
        Intent sticky = appContext.registerReceiver(batteryReceiver,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky != null) {
            batteryTemp10 = sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
        }

        writeFile();
        Log.i(TAG, "thermal feed started: status=" + thermalStatus
                + " temp10=" + batteryTemp10 + " -> " + workDir.getAbsolutePath());
    }

    /** tmp + rename so the native reader never sees a torn file. */
    private void writeFile() {
        final String content = "{\"status\":" + thermalStatus
                + ",\"temp10\":" + batteryTemp10 + "}";
        final File tmp = new File(workDir, FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes());
        } catch (IOException e) {
            Log.e(TAG, "cannot write " + FILE_NAME, e);
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(new File(workDir, FILE_NAME));
    }
}
