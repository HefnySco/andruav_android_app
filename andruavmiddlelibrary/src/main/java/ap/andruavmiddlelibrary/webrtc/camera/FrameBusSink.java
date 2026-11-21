package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Frame-bus consumer-side hook the app installs on the capturer
 * (AN-0197). The capturer feeds it NV21 frames: from a dedicated second
 * ImageReader output on the normal (texture) path, or from the shared
 * YUV ImageReader when {@link AndruavCameraCapturer#useYuvCapturePath}
 * or a LEGACY-level camera forces the single-stream session.
 *
 * Implemented by the app's frame-bus owner; the capturer holds it as a
 * static so whichever capturer instance owns the camera (FPV stream or
 * the headless bus owner) feeds the same ring.
 */
public interface FrameBusSink {

    /**
     * Bus frame width in pixels, <= 0 to follow the capture size. Read
     * once per session when the second ImageReader is created.
     */
    int busWidth();

    /** Bus frame height in pixels, <= 0 to follow the capture size. */
    int busHeight();

    /**
     * True while the ring exists and frames may be written. Checked when
     * the session is built and per frame; a sink that goes inactive
     * mid-session simply drops writes.
     */
    boolean isActive();

    /**
     * One NV21 frame (width * height * 3/2 bytes). tmCaptureUsec is the
     * capture time in CLOCK_MONOTONIC microseconds - the frame-bus
     * tm_capture clock. Called on the camera thread; implementations
     * must not block long.
     */
    void writeFrame(byte[] nv21, int width, int height, long tmCaptureUsec);
}
