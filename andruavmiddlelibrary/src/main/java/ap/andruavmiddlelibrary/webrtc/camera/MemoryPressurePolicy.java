package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Memory-pressure decision table for the camera pipeline (AN-0223). Kept
 * pure so the whole table runs under plain JUnit; the app-side monitor
 * computes the level from ActivityManager.MemoryInfo and the capturer
 * applies the decisions.
 *
 * When the kernel is about to low-memory-kill the process, the stream
 * degrades instead of dying: the capture opens at a scaled size and, at
 * the critical level, the frame-bus second output is left out of the
 * session (one HAL stream and its ImageReader buffers less - the single
 * YUV path keeps feeding the bus from its shared reader).
 */
public final class MemoryPressurePolicy {

    /** Memory is comfortable: capture at the requested size, bus output on. */
    public static final int LEVEL_NORMAL = 0;
    /** Memory is thinning: capture at three quarters of the request. */
    public static final int LEVEL_ELEVATED = 1;
    /** The kernel is about to kill: half size, no bus second output. */
    public static final int LEVEL_CRITICAL = 2;

    // Level watermarks as integer percent of total RAM. The exit marks
    // sit above the enter marks so a jittery availMem reading cannot
    // flap the level (and with it the camera session) back and forth.
    private static final long ELEVATED_ENTER_PCT = 12;
    private static final long ELEVATED_EXIT_PCT = 15;
    private static final long CRITICAL_ENTER_PCT = 7;
    private static final long CRITICAL_EXIT_PCT = 10;

    private MemoryPressurePolicy() {
    }

    /**
     * The pressure level for one memory sample. lowMemoryFlag is
     * ActivityManager.MemoryInfo.lowMemory (the system already kills
     * cached processes); previous is the last published level - it only
     * widens the watermarks (hysteresis), never raises the level alone.
     */
    public static int levelFor(final long availBytes, final long totalBytes,
                               final boolean lowMemoryFlag, final int previous) {
        if (lowMemoryFlag) {
            return LEVEL_CRITICAL;
        }
        final long availPct = totalBytes > 0 ? availBytes * 100 / totalBytes : 100;
        if (availPct <= CRITICAL_ENTER_PCT
                || (previous == LEVEL_CRITICAL && availPct <= CRITICAL_EXIT_PCT)) {
            return LEVEL_CRITICAL;
        }
        if (availPct <= ELEVATED_ENTER_PCT
                || (previous != LEVEL_NORMAL && availPct <= ELEVATED_EXIT_PCT)) {
            return LEVEL_ELEVATED;
        }
        return LEVEL_NORMAL;
    }

    /** Capture-size multiplier per level: full, three quarters, half. */
    public static double captureScale(final int level) {
        switch (level) {
            case LEVEL_ELEVATED:
                return 0.75;
            case LEVEL_CRITICAL:
                return 0.5;
            default:
                return 1.0;
        }
    }

    /** Effective capture request for the level, both sides even. */
    public static int[] captureSize(final int width, final int height, final int level) {
        final double scale = captureScale(level);
        final int w = Math.max(2, ((int) (width * scale)) & ~1);
        final int h = Math.max(2, ((int) (height * scale)) & ~1);
        return new int[] {w, h};
    }

    /**
     * Whether a stream session may carry the frame-bus second output.
     * At LEVEL_CRITICAL the extra ImageReader and HAL stream are dropped;
     * the bus starves while the user's stream stays alive.
     */
    public static boolean busStreamAllowed(final int level) {
        return level < LEVEL_CRITICAL;
    }

    public static String name(final int level) {
        switch (level) {
            case LEVEL_ELEVATED:
                return "elevated";
            case LEVEL_CRITICAL:
                return "critical";
            default:
                return "normal";
        }
    }
}
