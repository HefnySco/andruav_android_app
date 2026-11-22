package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;

/**
 * DE-0276: the CAMERA_OVERLAY_ACTION (6539) store - the de_camera
 * semantics: set/move/remove/clear, unknown-id moves ignored, and the
 * "t" target matched against the camera's names.
 */
public class OverlayShapeStoreTest {

    @Before
    public void setUp() throws Exception {
        reset();
    }

    @After
    public void tearDown() throws Exception {
        reset();
    }

    private static void reset() {
        OverlayShapeStore.resetForTest();
    }

    private static JSONObject setRect(final int id) throws Exception {
        return new JSONObject()
                .put("a", OverlayShapeStore.ACTION_SET_SHAPE)
                .put("s", new JSONObject()
                        .put("id", id)
                        .put("type", "rect")
                        .put("x1", 0.1).put("y1", 0.2)
                        .put("x2", 0.5).put("y2", 0.6)
                        .put("color", new org.json.JSONArray()
                                .put(255).put(0).put(0).put(255)));
    }

    @Test
    public void setMoveRemoveClearFollowTheDeCameraContract() throws Exception {
        assertTrue(OverlayShapeStore.isEmpty());
        assertTrue(OverlayShapeStore.applyMessage(setRect(9001)));
        List<OverlayShapeStore.Shape> shapes = OverlayShapeStore.snapshot();
        assertEquals(1, shapes.size());
        assertEquals("rect", shapes.get(0).type);
        assertEquals(0xFFFF0000, shapes.get(0).argb);
        assertEquals(2, shapes.get(0).thickness); // min 2

        // MOVE_SHAPE updates geometry only, unknown id ignored.
        assertFalse(OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_MOVE_SHAPE)
                .put("i", 4242).put("x1", 0.9).put("y1", 0.9)
                .put("x2", 1.0).put("y2", 1.0)));
        assertTrue(OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_MOVE_SHAPE)
                .put("i", 9001).put("x1", 0.3).put("y1", 0.3)
                .put("x2", 0.7).put("y2", 0.7)));
        shapes = OverlayShapeStore.snapshot();
        assertEquals(0.3, shapes.get(0).x1, 1e-9);
        assertEquals("rect", shapes.get(0).type); // style kept

        // Batch move.
        assertTrue(OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_MOVE_SHAPE)
                .put("m", new org.json.JSONArray().put(new JSONObject()
                        .put("i", 9001).put("x1", 0.4).put("y1", 0.4)
                        .put("x2", 0.8).put("y2", 0.8)))));
        assertEquals(0.4, OverlayShapeStore.snapshot().get(0).x1, 1e-9);

        // REMOVE drops the id; CLEAR drops all.
        assertTrue(OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_REMOVE_SHAPE).put("i", 9001)));
        assertTrue(OverlayShapeStore.isEmpty());
        OverlayShapeStore.applyMessage(setRect(1));
        OverlayShapeStore.applyMessage(setRect(2));
        assertTrue(OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_CLEAR)));
        assertTrue(OverlayShapeStore.isEmpty());
    }

    @Test
    public void targetFieldMatchesCameraIdentity() throws Exception {
        OverlayShapeStore.setIdentity(new HashSet<>(java.util.Arrays.asList(
                "cam1", "camera2.back", "phone_cam")));
        // Empty/absent target draws on every camera.
        assertTrue(OverlayShapeStore.applyMessage(setRect(1)));
        OverlayShapeStore.applyMessage(new JSONObject()
                .put("a", OverlayShapeStore.ACTION_CLEAR));
        // Matching id or the cap_ns.key tail form draws.
        assertTrue(OverlayShapeStore.applyMessage(
                setRect(1).put("t", "cam1")));
        assertTrue(OverlayShapeStore.applyMessage(
                setRect(2).put("t", "perceive_cam1.cam1")));
        // A different camera's target is ignored.
        assertFalse(OverlayShapeStore.applyMessage(
                setRect(3).put("t", "other_cam")));
        assertEquals(2, OverlayShapeStore.snapshot().size());
    }
}
