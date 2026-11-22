package ap.andruav_ap.denative.framebus;

/**
 * Serializes the frame-bus start body against stop() (AN-0214). stop()
 * can arrive while the worker thread is still starting the producer; the
 * start body must then not run, or must finish before the teardown, so no
 * producer or sink survives a stop.
 */
final class StartStopGate {

    private final Object mLock = new Object();
    private boolean mStopped;

    /** Run the start body unless stop() already happened. */
    boolean runStart(final Runnable body) {
        synchronized (mLock) {
            if (mStopped) {
                return false;
            }
            body.run();
            return true;
        }
    }

    /** Mark stopped, then run the teardown after any running start body. */
    void stop(final Runnable teardown) {
        synchronized (mLock) {
            mStopped = true;
            teardown.run();
        }
    }

    boolean isStopped() {
        synchronized (mLock) {
            return mStopped;
        }
    }
}
