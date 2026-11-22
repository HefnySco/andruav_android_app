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

    /**
     * True when a bus-consumer camera profile (de_precland
     * profile=landing) may land on a session: only on a headless bus
     * session. A live stream session feeds the user's video - the
     * profile's lens-level mods (focus lock, stab off, fixed zoom) would
     * freeze or reconfigure it mid-stream, so the stored request waits
     * for the next bus session instead (AN-0222).
     */
    public static boolean busProfileAppliesToSession(final boolean busOnlySession) {
        return busOnlySession;
    }

    /**
     * True when the headless bus capturer may reopen the camera: it had
     * yielded (to a stream or because the device was taken), still wants
     * capture, has no session now, and no stream session holds or is
     * opening the camera. The streamClaims check is what stops the bus's
     * delayed resume from evicting a live stream session (AN-0219).
     */
    public static boolean shouldResumeBus(final boolean yielded, final boolean wantsCapture,
                                          final boolean sessionRunning,
                                          final boolean sessionOpening,
                                          final int streamClaims) {
        return yielded && wantsCapture && !sessionRunning && !sessionOpening
                && streamClaims <= 0;
    }

    /**
     * True when a CameraDevice onDisconnected (another app or
     * Camera2StillCapture took the camera) must schedule a resume: only
     * the headless bus capturer, and only while it wants capture.
     */
    public static boolean resumeAfterDisconnect(final boolean busOnly,
                                                final boolean wantsCapture) {
        return busOnly && wantsCapture;
    }

    /**
     * True when a headless still capture may open the camera: only while
     * no stream session claims it. A claimed camera gets a clear error
     * instead of an eviction (AN-0221).
     */
    public static boolean stillMayOpenCamera(final boolean streamClaimsCameraId) {
        return !streamClaimsCameraId;
    }

    /**
     * True when the headless bus capturer must yield the device to a
     * headless still: its session is active on the same camera, or its
     * camera id is not resolved yet - the auto-pick takes the shared
     * back camera, so yield defensively (AN-0221).
     */
    public static boolean busYieldsForStill(final boolean busSessionActive,
                                            final String busCameraId,
                                            final String stillCameraId) {
        return busSessionActive && (busCameraId == null || busCameraId.equals(stillCameraId));
    }
}
