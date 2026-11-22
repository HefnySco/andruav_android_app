package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Process-wide holder of the camera profile a frame-bus consumer asked
 * for (AN-0214). The profile outlives a capturer: the next headless bus
 * session reads the requested profile here instead of falling back to
 * DEFAULT. A stream session never applies it - its lens-level mods
 * belong to the bus feed, not the user's video (AN-0222).
 */
public final class CameraProfileHolder {

    private static volatile int sRequested = CameraProfile.DEFAULT;

    private CameraProfileHolder() {
    }

    /** Remember the profile the latest consumer request asked for. */
    public static void request(final int profile) {
        sRequested = profile;
    }

    /** The profile every new headless bus capture session must apply. */
    public static int requested() {
        return sRequested;
    }
}
