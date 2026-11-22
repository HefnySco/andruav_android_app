package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Acquire-then-lock sequencer for a lock-focus camera profile
 * (AN-0220). Pure JVM so the decision table runs under plain JUnit;
 * the capturer feeds it CONTROL_AF_STATE results and runs the returned
 * actions on the Camera2 objects.
 *
 * An immediate CONTROL_AF_MODE_OFF freezes the lens wherever the
 * autofocus hunt happened to hold - mid-hunt or right after a camera
 * re-open that is a blurry position. The sequencer keeps the automatic
 * mode running while a profile asks for the lock, and freezes the lens
 * once AF reports a converged state. An autofocus that stays
 * unconverged for ACQUIRE_TIMEOUT_MS gets one forced AUTO+START scan; a
 * scan that never reports a terminal state within TRIGGER_TIMEOUT_MS
 * still locks - a frozen lens beats a hunting one for tag edges.
 */
public final class FocusLockSequencer {

    // CONTROL_AF_STATE_* mirror values - plain ints keep camera2 out.
    public static final int AF_STATE_INACTIVE = 0;
    public static final int AF_STATE_PASSIVE_SCAN = 1;
    public static final int AF_STATE_PASSIVE_FOCUSED = 2;
    public static final int AF_STATE_ACTIVE_SCAN = 3;
    public static final int AF_STATE_FOCUSED_LOCKED = 4;
    public static final int AF_STATE_NOT_FOCUSED_LOCKED = 5;
    public static final int AF_STATE_PASSIVE_UNFOCUSED = 6;

    /** No action for the caller. */
    public static final int ACTION_NONE = 0;
    /** Write AF_MODE_OFF + AF_TRIGGER_IDLE onto the request - the lens froze. */
    public static final int ACTION_LOCK = 1;
    /** Send a one-shot AUTO + AF_TRIGGER_START capture to force a scan. */
    public static final int ACTION_TRIGGER = 2;

    /** Automatic AF gets this long to converge before a scan is forced. */
    public static final long ACQUIRE_TIMEOUT_MS = 2500;
    /** The forced scan gets this long to report a terminal state. */
    public static final long TRIGGER_TIMEOUT_MS = 1500;

    private static final int IDLE = 0;
    private static final int ACQUIRE = 1;
    private static final int TRIGGER = 2;
    private static final int LOCKED = 3;

    private int state = IDLE;
    private long deadlineMs;

    /** Session stop or a profile change - the next engage starts fresh. */
    public void reset() {
        state = IDLE;
    }

    /**
     * A lock-focus profile wants the lens frozen. From IDLE this starts
     * the acquire wait; while acquiring, triggering or already locked it
     * is a no-op (request rebuilds re-ask every time).
     */
    public void engage(final long nowMs) {
        if (state != IDLE) {
            return;
        }
        state = ACQUIRE;
        deadlineMs = nowMs + ACQUIRE_TIMEOUT_MS;
    }

    /** True when the request must carry the frozen-lens keys. */
    public boolean locked() {
        return state == LOCKED;
    }

    /**
     * Milliseconds until the next sequencer decision, or -1 when nothing
     * is armed. The caller posts it on its own thread.
     */
    public long timeoutInMs(final long nowMs) {
        if (state != ACQUIRE && state != TRIGGER) {
            return -1;
        }
        return Math.max(0L, deadlineMs - nowMs);
    }

    /** A capture result's CONTROL_AF_STATE value (AF_STATE_* above). */
    public int onAfState(final int afState) {
        if (state == ACQUIRE
                && (afState == AF_STATE_PASSIVE_FOCUSED
                        || afState == AF_STATE_FOCUSED_LOCKED)) {
            state = LOCKED;
            return ACTION_LOCK;
        }
        if (state == TRIGGER
                && (afState == AF_STATE_FOCUSED_LOCKED
                        || afState == AF_STATE_NOT_FOCUSED_LOCKED)) {
            // The scan reported its end - converged or not, it did its best.
            state = LOCKED;
            return ACTION_LOCK;
        }
        return ACTION_NONE;
    }

    /**
     * The armed deadline passed: ACQUIRE escalates to a forced scan,
     * TRIGGER gives up waiting and locks anyway.
     */
    public int onTimeout() {
        if (state == ACQUIRE) {
            state = TRIGGER;
            deadlineMs += TRIGGER_TIMEOUT_MS;
            return ACTION_TRIGGER;
        }
        if (state == TRIGGER) {
            state = LOCKED;
            return ACTION_LOCK;
        }
        return ACTION_NONE;
    }

    /** The forced scan could not be sent: lock at the current position. */
    public int onTriggerFailed() {
        if (state == TRIGGER) {
            state = LOCKED;
            return ACTION_LOCK;
        }
        return ACTION_NONE;
    }
}
