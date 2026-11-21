package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Stream-layout decisions for the frame-bus second output (AN-0197),
 * kept pure so they run under plain JUnit.
 *
 * Two session shapes produce bus frames:
 *  - normal: texture Surface (WebRTC) + a second ImageReader(YUV) at
 *    bus size feeding only the ring;
 *  - single-YUV: one ImageReader(YUV) at capture size whose NV21 copy
 *    feeds both the WebRTC observer and the ring - the
 *    {@link AndruavCameraCapturer#useYuvCapturePath} path, also the
 *    fallback for LEGACY-level cameras that refuse two streams.
 */
public final class DualStreamPolicy {

    private DualStreamPolicy() {
    }

    /**
     * True when the session must be built as the single-YUV shape.
     * Forced by the static useYuvCapturePath selector, by a headless
     * bus-only capturer (no texture exists), or preemptively on
     * LEGACY-level hardware where the two-stream session is known to
     * fail configure.
     */
    public static boolean useSingleYuvSession(final boolean yuvCapturePath,
                                              final boolean busOnly,
                                              final boolean busActive,
                                              final boolean legacyHardware) {
        if (yuvCapturePath || busOnly) {
            return true;
        }
        return busActive && legacyHardware;
    }

    /**
     * True when an onConfigureFailed session that had the bus stream in
     * it should retry once as the single-YUV shape (the refusal most
     * likely is the second stream). A session without the bus stream
     * reports the error normally.
     */
    public static boolean retryAsYuv(final boolean busStreamWasInSession) {
        return busStreamWasInSession;
    }
}
