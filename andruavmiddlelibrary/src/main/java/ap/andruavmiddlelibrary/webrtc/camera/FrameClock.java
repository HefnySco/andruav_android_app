package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * One clock for the frame-bus tm_capture field (AN-0214): CLOCK_MONOTONIC
 * microseconds, the wire format of frame_bus.hpp. On Android that clock is
 * System.nanoTime(). Camera image timestamps are CLOCK_BOOTTIME when the
 * sensor reports SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME, so they convert by
 * the current BOOTTIME-MONOTONIC offset.
 */
public final class FrameClock {

    private FrameClock() {
    }

    /**
     * @param timestampNs         camera image or replay timestamp, ns
     * @param boottimeSource      true when timestampNs is CLOCK_BOOTTIME
     * @param boottimeNowNs       SystemClock.elapsedRealtimeNanos() now
     * @param monotonicNowNs      System.nanoTime() now
     * @return CLOCK_MONOTONIC microseconds
     */
    public static long toMonotonicUsec(final long timestampNs, final boolean boottimeSource,
                                       final long boottimeNowNs, final long monotonicNowNs) {
        if (!boottimeSource) {
            return timestampNs / 1000L;
        }
        return (timestampNs - (boottimeNowNs - monotonicNowNs)) / 1000L;
    }
}
