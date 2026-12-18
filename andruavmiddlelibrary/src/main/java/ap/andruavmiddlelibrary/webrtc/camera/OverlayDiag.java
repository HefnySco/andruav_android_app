package ap.andruavmiddlelibrary.webrtc.camera;

import java.util.HashMap;
import java.util.Map;

/**
 * AN-0257: rate-limited log lines for the overlay path, so a phone that
 * shows no boxes tells where the shapes stop. One line per reason at most
 * every {@link #PERIOD_MS}; plain JVM unit tests have no android.util.Log,
 * so a failed log call is ignored.
 */
final class OverlayDiag {

    static final long PERIOD_MS = 5000;
    private static final String TAG = "OverlayDiag";
    private static final Map<String, Long> sLast = new HashMap<>();

    private OverlayDiag() {
    }

    /** Logs the line when its reason did not log in the last period. */
    static void log(final String reason, final String text) {
        final long now = System.currentTimeMillis();
        synchronized (sLast) {
            final Long last = sLast.get(reason);
            if (last != null && now - last < PERIOD_MS) return;
            sLast.put(reason, now);
        }
        try {
            android.util.Log.i(TAG, reason + ": " + text);
        } catch (RuntimeException e) {
            // no android logger (JVM unit test)
        }
    }
}
