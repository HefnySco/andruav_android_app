package ap.andruav_ap.denative.modules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashSet;
import java.util.Set;

import ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore;
import de.databus.Messages;

/**
 * The phone camera as a DroneEngage camera module (class "camera"), so a
 * native unit looks like a Pi running de_camera:
 * <ul>
 * <li>features "C"/"V" make de_comm set the image/video letters of the unit
 * permission string ({@code p[10]='C'}, {@code p[8]='V'}) that the webclient's
 * fn_canCamera / fn_canVideo read - andruav_phone is a "gen" module, so
 * without this the camera and video buttons stay grey;</li>
 * <li>{@code m} carries the camera list in the de_camera format, which de_comm
 * answers 1012 CameraList requests from (de_modules_manager updateCameraList
 * reads id, ln, r, v, active, p and s from every entry).</li>
 * <li>the module also consumes de_tracker's 1043/1044 intermodule stream:
 * a held lock's target box steers the WebRTC stream's digital zoom, and a
 * lost track or a released lock restores zoom 1 (AN-0205).</li>
 * </ul>
 * The camera commands (1005 remote execute, 1021 signaling, zoom/switch/flash,
 * take image) stay on andruav_phone, which already runs them through the app's
 * FPV and still-capture code; the list here is the same one that code answers
 * with, so both 1012 replies carry the same camera ids.
 * <p>
 * Features are advertised only once the phone has a camera and the app holds
 * the CAMERA permission; PhoneBusModules opens the module only then, since
 * de_comm reads features at first registration. de_comm never clears a
 * permission letter, so a feature is never withdrawn here either.
 */
public final class PhoneCameraModule {

    public static final String MODULE_ID = "andruav_camera";
    public static final String MODULE_KEY = "andruav_camera";

    public static final String FEATURE_CAPTURE_IMAGE = "C";
    public static final String FEATURE_CAPTURE_VIDEO = "V";

    // TrackingTarget_STATUS_TRACKING_* (de_common messages.hpp)
    private static final int STATUS_LOST = 0;
    private static final int STATUS_DETECTED = 1;
    private static final int STATUS_STOPPED = 3;

    /** Keys de_comm reads unconditionally from every camera entry. */
    static final String[] REQUIRED_KEYS = {"id", "ln", "r", "v", "active", "p", "s"};

    /** The app's camera surface. */
    public interface Cameras {
        /** True when the phone has a camera and the app holds CAMERA. */
        boolean usable();

        /** Camera list in the 1012 "T" entry format. */
        JSONArray list();

        /**
         * AN-0258: every camera channel key of the phone (back, front,
         * usb_<n>, cam_<id>). The phone has one stream and the frame bus
         * carries its pixels, so an overlay for any of these keys belongs
         * on that stream - also after a camera switch, which the list
         * entry does not follow.
         */
        default java.util.Set<String> channelKeys() {
            return java.util.Collections.emptySet();
        }

        /**
         * AN-0259: display name of the camera the stream captures now, or
         * null when idle. A camera switch changes it; the list entry id
         * stays, because it is the WebRTC track id the GCS dials.
         */
        default String liveName() {
            return null;
        }
    }

    /** Writes the registration fields onto the module ID message. */
    public interface Registrar {
        void addFeature(String feature);

        /** Sets the {@code m} list and re-sends the module ID. */
        void setCameraList(JSONArray cameras);
    }

    /**
     * Sink for de_tracker's lock stream (AN-0205): the box is normalized
     * [0..1], top-left origin, in the frame-bus image coordinates.
     */
    public interface Tracker {
        /** A 1043 box that belongs to the held lock. */
        void onTargetBox(float x, float y, float w, float h);

        /** Track lost, stopped, or a 1043 outside the held lock. */
        void onTargetLost();
    }

    private final Cameras m_cameras;
    private final Registrar m_registrar;
    private final Tracker m_tracker;
    private boolean m_features_sent;
    private boolean m_lock_detected;
    private String m_last_list;

    public PhoneCameraModule(final Cameras cameras, final Registrar registrar) {
        this(cameras, registrar, null);
    }

    public PhoneCameraModule(final Cameras cameras, final Registrar registrar,
                             final Tracker tracker) {
        m_cameras = cameras;
        m_registrar = registrar;
        m_tracker = tracker;
    }

    /** True when the phone camera can be advertised now. */
    public boolean isUsable() {
        return m_cameras.usable();
    }

    /**
     * The module subscribes to de_tracker's 1043/1044 lock stream (AN-0205)
     * and to 6539 CAMERA_OVERLAY_ACTION (DE-0276), the commands de_camera
     * answers on Linux: the shapes feed OverlayShapeStore, which the stream
     * capturer burns into the video the GCS receives.
     */
    public static JSONArray messageFilter() {
        return new JSONArray()
                .put(Messages.TYPE_AndruavMessage_TrackingTargetLocation)
                .put(Messages.TYPE_AndruavMessage_TrackingTarget_STATUS)
                .put(Messages.TYPE_AndruavMessage_CAMERA_OVERLAY_ACTION);
    }

    /**
     * One inbound databus frame (header + ms). Only intermodule ("uv")
     * traffic is taken - a GCS-side frame with the same type must not steer
     * the local zoom.
     */
    public void onMessage(final JSONObject jMsg) {
        if (!Messages.CMD_TYPE_INTERMODULE.equals(
                jMsg.optString(Messages.INTERMODULE_ROUTING_TYPE))) return;
        final JSONObject ms = jMsg.optJSONObject(Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD);
        if (ms == null) return;
        final int type = jMsg.optInt(Messages.ANDRUAV_PROTOCOL_MESSAGE_TYPE, -1);
        if (type == Messages.TYPE_AndruavMessage_CAMERA_OVERLAY_ACTION) {
            // de_camera contract: target "t" is matched against this
            // camera's names; empty draws on all cameras (one here).
            OverlayShapeStore.applyMessage(ms);
            return;
        }
        if (m_tracker == null) return;
        if (type == Messages.TYPE_AndruavMessage_TrackingTargetLocation) {
            // ms.trk marks a box bound to an AI track; a manual pixel lock
            // reports its box without trk, but the tracker only emits 1043
            // while a lock is held - STATUS DETECTED is that gate. A box
            // with neither means the lock is gone (search/hover target).
            if (!ms.has("trk") && !m_lock_detected) {
                m_tracker.onTargetLost();
                return;
            }
            // ms.box is [x,y,w,h] normalized, top-left (the obs convention).
            final JSONArray box = ms.optJSONArray("box");
            if (box == null || box.length() < 4) return;
            m_tracker.onTargetBox((float) box.optDouble(0, 0), (float) box.optDouble(1, 0),
                    (float) box.optDouble(2, 0), (float) box.optDouble(3, 0));
        } else if (type == Messages.TYPE_AndruavMessage_TrackingTarget_STATUS) {
            final int status = ms.optInt("a", -1);
            if (status == STATUS_DETECTED) {
                m_lock_detected = true;
            } else if (status == STATUS_LOST || status == STATUS_STOPPED) {
                m_lock_detected = false;
                m_tracker.onTargetLost();
            }
        }
    }

    /**
     * Brings the registration up to date: called before the module socket
     * opens and then on the poll, so a permission granted later or a camera
     * starting to stream reaches de_comm. Returns true when anything changed.
     */
    public boolean refresh() {
        boolean changed = false;
        final boolean usable = m_cameras.usable();
        if (usable && !m_features_sent) {
            m_registrar.addFeature(FEATURE_CAPTURE_IMAGE);
            m_registrar.addFeature(FEATURE_CAPTURE_VIDEO);
            m_features_sent = true;
            changed = true;
        }

        final JSONArray list = usable
                ? withLiveName(entries(m_cameras.list()), m_cameras.liveName())
                : new JSONArray();
        final String text = list.toString();
        if (changed || !text.equals(m_last_list)) {
            m_last_list = text;
            m_registrar.setCameraList(list);
            // DE-0276: a 6539 target "t" is matched against every name the
            // advertised cameras carry (ids, names, resource keys).
            final Set<String> identity = cameraNames(list);
            if (usable) identity.addAll(m_cameras.channelKeys());
            OverlayShapeStore.setIdentity(identity);
            changed = true;
        }
        return changed;
    }

    /**
     * AN-0259: copies of the entries with "ln" set to the live camera name;
     * the source entries are the app's stored list and stay unchanged. The
     * phone has one stream, so every entry is that stream.
     */
    static JSONArray withLiveName(final JSONArray list, final String liveName) {
        if (liveName == null || liveName.isEmpty()) return list;
        final JSONArray out = new JSONArray();
        for (int i = 0; i < list.length(); i++) {
            final JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;
            try {
                final JSONObject copy = new JSONObject(entry.toString());
                copy.put("ln", liveName);
                out.put(copy);
            } catch (org.json.JSONException e) {
                out.put(entry);
            }
        }
        return out;
    }

    /** Every string field of every camera entry counts as a target name. */
    static Set<String> cameraNames(final JSONArray list) {
        final Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < list.length(); i++) {
            final JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;
            final JSONArray keys = entry.names();
            if (keys == null) continue;
            for (int k = 0; k < keys.length(); k++) {
                final String value = entry.optString(keys.optString(k), null);
                if (value != null && !value.isEmpty()) names.add(value);
            }
        }
        return names;
    }

    /** Entries de_comm can read; one missing a required key would throw there. */
    static JSONArray entries(final JSONArray source) {
        final JSONArray out = new JSONArray();
        if (source == null) return out;
        for (int i = 0; i < source.length(); i++) {
            final JSONObject entry = source.optJSONObject(i);
            if (entry == null) continue;
            boolean complete = true;
            for (String key : REQUIRED_KEYS) {
                if (!entry.has(key)) {
                    complete = false;
                    break;
                }
            }
            if (complete) out.put(entry);
        }
        return out;
    }
}
