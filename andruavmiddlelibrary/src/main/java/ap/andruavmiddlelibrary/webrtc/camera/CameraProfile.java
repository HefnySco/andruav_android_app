package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Named capture-request profiles a frame-bus consumer can ask for
 * (AN-0197). Kept free of android.hardware.camera2 types so the
 * decision table and the request-line parser run under plain JUnit;
 * the capturer translates {@link Mods} into CaptureRequest keys.
 *
 * Wire names: a consumer writes "profile=landing" or "profile=default"
 * (also accepted bare: "landing") as one ASCII line on the bus socket
 * after the fd handshake.
 */
public final class CameraProfile {

    /** Normal video capture: continuous AF, stabilization preferred. */
    public static final int DEFAULT = 0;
    /**
     * Precision landing: focus locked, optical and software
     * stabilization off, zoom fixed at 1x - the detector needs stable,
     * undistorted geometry.
     */
    public static final int LANDING = 1;

    private CameraProfile() {
    }

    /** Capture-request modifications a profile wants; null = leave the default setup. */
    public static final class Mods {
        /** CONTROL_AF_MODE -> OFF (lens stops tracking focus). */
        public final boolean lockFocus;
        /** LENS_OPTICAL_STABILIZATION_MODE -> OFF. */
        public final boolean oisOff;
        /** CONTROL_VIDEO_STABILIZATION_MODE -> OFF. */
        public final boolean eisOff;
        /** Zoom forced to 1x and setZoom ignored while active. */
        public final boolean fixZoom;

        Mods(final boolean lockFocus, final boolean oisOff,
             final boolean eisOff, final boolean fixZoom) {
            this.lockFocus = lockFocus;
            this.oisOff = oisOff;
            this.eisOff = eisOff;
            this.fixZoom = fixZoom;
        }
    }

    private static final Mods LANDING_MODS = new Mods(true, true, true, true);

    /** Mods for a profile id; null for DEFAULT (the plain setup) and unknown ids. */
    public static Mods modsFor(final int profile) {
        return profile == LANDING ? LANDING_MODS : null;
    }

    /** Wire name -> profile id, or -1 when unknown. */
    public static int fromName(final String name) {
        if (name == null) {
            return -1;
        }
        switch (name.trim().toLowerCase(java.util.Locale.US)) {
            case "default":
                return DEFAULT;
            case "landing":
                return LANDING;
            default:
                return -1;
        }
    }

    /**
     * One consumer request line -> profile id: "profile=landing",
     * "profile:landing", "profile landing", or a bare "landing".
     * -1 when it is not a profile request or names an unknown profile.
     */
    public static int parseRequest(final String line) {
        if (line == null) {
            return -1;
        }
        String request = line.trim();
        if (request.regionMatches(true, 0, "profile", 0, "profile".length())) {
            request = request.substring("profile".length());
            if (request.startsWith("=") || request.startsWith(":") || request.startsWith(" ")) {
                request = request.substring(1);
            }
        }
        return fromName(request);
    }
}
