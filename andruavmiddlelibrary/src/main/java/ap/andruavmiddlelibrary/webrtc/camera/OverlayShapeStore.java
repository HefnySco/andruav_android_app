package ap.andruavmiddlelibrary.webrtc.camera;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Process-wide store for CAMERA_OVERLAY_ACTION (6539) shapes, the de_camera
 * overlay contract: SET_SHAPE adds or replaces a shape by id, MOVE_SHAPE
 * updates only the geometry of an existing id, REMOVE_SHAPE drops ids and
 * CLEAR drops all. The andruav_camera module feeds it from the databus;
 * the stream capturer snapshots it per frame and burns the shapes into the
 * video that reaches the encoder. The frame bus never sees the output.
 *
 * Shape fields follow the wire spec (de_common messages.hpp):
 * id int, type "line"|"rect"|"circle"|"text"|"crosshair",
 * x1,y1,x2,y2 normalized 0..1, radius and text_height as a fraction of the
 * frame height, thickness px (min 2), filled, text, color [r,g,b(,a)].
 */
public final class OverlayShapeStore {

    // CAMERA_OVERLAY_ACTION_* action codes (de_common messages.hpp)
    public static final int ACTION_SET_SHAPE = 0;
    public static final int ACTION_REMOVE_SHAPE = 1;
    public static final int ACTION_CLEAR = 2;
    public static final int ACTION_MOVE_SHAPE = 3;

    public static final class Shape {
        public int id;
        public String type = "";
        public double x1, y1, x2, y2;
        public double radius;
        public double textHeight;
        public int thickness = 2;
        public boolean filled;
        public String text = "";
        public int argb = 0xFFFFFF00; // default yellow, like de_camera's rect

        public void moveTo(final double nx1, final double ny1,
                           final double nx2, final double ny2) {
            x1 = nx1;
            y1 = ny1;
            x2 = nx2;
            y2 = ny2;
        }
    }

    private static final Map<Integer, Shape> sShapes = new LinkedHashMap<>();
    // Names a 6539 target "t" may carry for this camera: module matches any.
    private static final Set<String> sIdentity = new LinkedHashSet<>();

    private OverlayShapeStore() {
    }

    /** Registers the strings that count as "this camera" for a target "t". */
    public static synchronized void setIdentity(final Set<String> names) {
        sIdentity.clear();
        if (names == null) return;
        for (String name : names) {
            if (name != null && !name.isEmpty()) sIdentity.add(name);
        }
    }

    /** True when a message target matches this camera or targets none. */
    static synchronized boolean matchesTarget(final String target) {
        if (target == null || target.isEmpty()) return true;
        if (sIdentity.isEmpty()) return false;
        for (String name : sIdentity) {
            if (name.equals(target)) return true;
            // the GCS form "<cap_ns>.<key>" - match on the key tail
            final int dot = target.indexOf('.');
            if (dot >= 0 && name.equals(target.substring(dot + 1))) return true;
        }
        return false;
    }

    /** Applies one 6539 "ms" payload. Returns true when the store changed. */
    public static synchronized boolean applyMessage(final JSONObject ms) {
        if (ms == null) return false;
        final String target = ms.optString("t", null);
        if (!matchesTarget(target)) {
            OverlayDiag.log("target miss", "t=" + target + " identity=" + sIdentity);
            return false;
        }
        OverlayDiag.log("applied", "a=" + ms.optInt("a", -1) + " t=" + target
                + " shapes before=" + sShapes.size());
        switch (ms.optInt("a", -1)) {
            case ACTION_SET_SHAPE:
                return setShapes(ms.opt("s"));
            case ACTION_REMOVE_SHAPE:
                return removeShapes(ms.opt("i"));
            case ACTION_CLEAR:
                if (sShapes.isEmpty()) return false;
                sShapes.clear();
                return true;
            case ACTION_MOVE_SHAPE:
                return moveShapes(ms);
            default:
                return false;
        }
    }

    private static boolean setShapes(final Object s) {
        if (s instanceof JSONArray) {
            final JSONArray list = (JSONArray) s;
            boolean changed = false;
            for (int i = 0; i < list.length(); i++) {
                changed |= setShape(list.optJSONObject(i));
            }
            return changed;
        }
        return setShape(s instanceof JSONObject ? (JSONObject) s : null);
    }

    private static boolean setShape(final JSONObject json) {
        if (json == null || !json.has("id")) return false;
        final Shape shape = new Shape();
        shape.id = json.optInt("id", -1);
        if (shape.id < 0) return false;
        shape.type = json.optString("type", "");
        shape.x1 = json.optDouble("x1", 0);
        shape.y1 = json.optDouble("y1", 0);
        shape.x2 = json.optDouble("x2", 0);
        shape.y2 = json.optDouble("y2", 0);
        shape.radius = json.optDouble("radius", 0);
        shape.textHeight = json.optDouble("text_height", 0);
        shape.thickness = Math.max(2, json.optInt("thickness", 2));
        shape.filled = json.optBoolean("filled", false);
        shape.text = json.optString("text", "");
        final JSONArray color = json.optJSONArray("color");
        if (color != null && color.length() >= 3) {
            final int r = color.optInt(0, 255) & 0xFF;
            final int g = color.optInt(1, 255) & 0xFF;
            final int b = color.optInt(2, 0) & 0xFF;
            final int a = color.length() > 3 ? color.optInt(3, 255) & 0xFF : 0xFF;
            shape.argb = (a << 24) | (r << 16) | (g << 8) | b;
        }
        sShapes.put(shape.id, shape);
        return true;
    }

    private static boolean removeShapes(final Object i) {
        if (i instanceof JSONArray) {
            final JSONArray list = (JSONArray) i;
            boolean changed = false;
            for (int n = 0; n < list.length(); n++) {
                changed |= sShapes.remove(list.optInt(n, -1)) != null;
            }
            return changed;
        }
        return sShapes.remove(i instanceof Number ? ((Number) i).intValue() : -1) != null;
    }

    private static boolean moveShapes(final JSONObject ms) {
        // Batch form: {"a":3, "m":[{i,x1,y1,x2,y2}, ...]}
        final JSONArray batch = ms.optJSONArray("m");
        if (batch != null) {
            boolean changed = false;
            for (int n = 0; n < batch.length(); n++) {
                changed |= moveShape(batch.optJSONObject(n));
            }
            return changed;
        }
        // Single form: {"a":3, "i":id, "x1":.., "y1":.., "x2":.., "y2":..}
        return moveShape(ms);
    }

    private static boolean moveShape(final JSONObject json) {
        if (json == null || !json.has("i")) return false;
        final Shape shape = sShapes.get(json.optInt("i", -1));
        if (shape == null) return false; // unknown id is ignored
        shape.moveTo(json.optDouble("x1", shape.x1), json.optDouble("y1", shape.y1),
                json.optDouble("x2", shape.x2), json.optDouble("y2", shape.y2));
        return true;
    }

    /** Ordered copy of the live shapes for one frame pass. */
    public static synchronized List<Shape> snapshot() {
        if (sShapes.isEmpty()) return Collections.emptyList();
        final List<Shape> out = new ArrayList<>(sShapes.size());
        for (Shape shape : sShapes.values()) {
            final Shape copy = new Shape();
            copy.id = shape.id;
            copy.type = shape.type;
            copy.moveTo(shape.x1, shape.y1, shape.x2, shape.y2);
            copy.radius = shape.radius;
            copy.textHeight = shape.textHeight;
            copy.thickness = shape.thickness;
            copy.filled = shape.filled;
            copy.text = shape.text;
            copy.argb = shape.argb;
            out.add(copy);
        }
        return out;
    }

    public static synchronized boolean isEmpty() {
        return sShapes.isEmpty();
    }

    /** Test hook: drops shapes and identity. */
    public static synchronized void resetForTest() {
        sShapes.clear();
        sIdentity.clear();
    }
}
