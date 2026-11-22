package ap.andruav_ap.denative.modules;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import ap.andruavmiddlelibrary.webrtc.camera.AndruavCameraCapturer;

/**
 * Lock-zoom driver (AN-0205): feeds de_tracker's 1043 target boxes and
 * loss/release events into the camera capturer, and runs the steering
 * tick that moves the crop smoothly between boxes. The capturer posts
 * each call onto the camera thread, so this class stays thread-agnostic
 * apart from its own ticker.
 */
public final class TrackZoomDriver implements PhoneCameraModule.Tracker {

    /** Steering cadence - the crop moves in ~50 ms steps between boxes. */
    private static final long TICK_MS = 50;

    private final ScheduledExecutorService m_timer =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(final Runnable runnable) {
                    return new Thread(runnable, "de_track_zoom");
                }
            });
    private boolean m_started;

    public synchronized void start() {
        if (m_started) return;
        m_started = true;
        m_timer.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS,
                TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        m_started = false;
        m_timer.shutdownNow();
        AndruavCameraCapturer.trackTargetLost();
    }

    private void tick() {
        AndruavCameraCapturer.trackTick(System.nanoTime() / 1000000L);
    }

    @Override
    public void onTargetBox(final float x, final float y, final float w, final float h) {
        AndruavCameraCapturer.trackTargetBox(x, y, w, h);
    }

    @Override
    public void onTargetLost() {
        AndruavCameraCapturer.trackTargetLost();
    }
}
