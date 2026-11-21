package ap.andruav_ap.denative.framebus;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * Frame-bus config (AN-0197). File "framebus.config.json" in the
 * andruav_phone module dir, with the usual de_override lookup first
 * (getExternalFilesDir("de_override")/andruav_phone/), same convention
 * as SoundProviderConfig.
 *
 * Keys:
 *   enabled      bool  - master switch (default true)
 *   headless     bool  - the bus owns the camera when no WebRTC session
 *                        runs (default true; false = bus only while a
 *                        stream session feeds it)
 *   width/height int   - bus ImageReader size (default 640x480)
 *   fps          int   - headless capture rate (default 15)
 *   slot_count   int   - ring slots (default 4)
 *   socket_path  str   - Unix socket path override (default
 *                        filesDir/andruav_phone/frame_bus.sock)
 *   replay_file  str   - MP4 to feed instead of the camera (emulator /
 *                        SITL); empty = camera
 *   replay_fps   int   - replay pacing, <=0 = the file's own timestamps
 *   self_test_ms int   - debug: run AndruavCameraDebug's texture-path
 *                        capture for this long after start (exercises
 *                        the two-stream session + bus arbitration on a
 *                        bench phone); 0 = off
 */
public final class FrameBusConfig {

    public static final String FILE_NAME = "framebus.config.json";
    public static final String MODULE_DIR = "andruav_phone";
    public static final String SOCKET_NAME = "frame_bus.sock";

    private static final String TAG = "FrameBusConfig";

    public boolean enabled = true;
    public boolean headless = true;
    public int width = 640;
    public int height = 480;
    public int fps = 15;
    public int slotCount = 4;
    public String socketPath = "";
    public String replayFile = "";
    public int replayFps = 0;
    public int selfTestMs = 0;

    /** The default socket path under the app files dir. */
    public static String defaultSocketPath(final Context context) {
        return new File(new File(context.getFilesDir(), MODULE_DIR), SOCKET_NAME)
                .getAbsolutePath();
    }

    /** JSON -> config; pure so it runs under plain JUnit. */
    public static FrameBusConfig parse(final JSONObject json) {
        final FrameBusConfig config = new FrameBusConfig();
        if (json == null) {
            return config;
        }
        config.enabled    = json.optBoolean("enabled", config.enabled);
        config.headless   = json.optBoolean("headless", config.headless);
        config.width      = json.optInt("width", config.width);
        config.height     = json.optInt("height", config.height);
        config.fps        = json.optInt("fps", config.fps);
        config.slotCount  = json.optInt("slot_count", config.slotCount);
        config.socketPath = json.optString("socket_path", config.socketPath);
        config.replayFile = json.optString("replay_file", config.replayFile);
        config.replayFps  = json.optInt("replay_fps", config.replayFps);
        config.selfTestMs = json.optInt("self_test_ms", config.selfTestMs);
        if (config.width <= 0)  config.width = 640;
        if (config.height <= 0) config.height = 480;
        if (config.slotCount <= 0) config.slotCount = 4;
        return config;
    }

    public static FrameBusConfig load(final Context context) {
        File override = new File(new File(context.getExternalFilesDir("de_override"),
                MODULE_DIR), FILE_NAME);
        JSONObject json = read(override);
        if (json == null) {
            File local = new File(new File(context.getFilesDir(), MODULE_DIR), FILE_NAME);
            json = read(local);
        }
        final FrameBusConfig config = parse(json);
        if (config.socketPath.isEmpty()) {
            config.socketPath = defaultSocketPath(context);
        }
        return config;
    }

    private static JSONObject read(final File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) Math.min(file.length(), 1 << 20)];
            int total = 0;
            int read;
            while (total < buffer.length
                    && (read = in.read(buffer, total, buffer.length - total)) > 0) {
                total += read;
            }
            return new JSONObject(new String(buffer, 0, total, "UTF-8"));
        } catch (Exception e) {
            Log.e(TAG, "failed to read " + file, e);
            return null;
        }
    }
}
