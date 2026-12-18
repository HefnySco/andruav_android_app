package ap.andruav_ap.denative.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The camera module registration: C/V features and the de_camera-format camera list. */
public class PhoneCameraModuleTest {

    private boolean mUsable;
    private JSONArray mList;
    private final List<String> mFeatures = new ArrayList<>();
    private final List<JSONArray> mLists = new ArrayList<>();
    private PhoneCameraModule mCamera;

    private static JSONObject entry(String id) throws Exception {
        return new JSONObject().put("id", id).put("ln", "camera 0").put("r", false)
                .put("v", true).put("active", 1).put("p", 2).put("s", 0).put("a", 15);
    }

    @Before
    public void setUp() throws Exception {
        mUsable = true;
        mList = new JSONArray().put(entry("back"));
        mCamera = new PhoneCameraModule(new PhoneCameraModule.Cameras() {
            @Override
            public boolean usable() {
                return mUsable;
            }

            @Override
            public JSONArray list() {
                return mList;
            }
        }, new PhoneCameraModule.Registrar() {
            @Override
            public void addFeature(String feature) {
                mFeatures.add(feature);
            }

            @Override
            public void setCameraList(JSONArray cameras) {
                mLists.add(cameras);
            }
        });
    }

    @Test
    public void usableCameraAdvertisesFeaturesAndList() {
        assertTrue(mCamera.refresh());
        assertEquals(Arrays.asList("C", "V"), mFeatures);
        assertEquals(1, mLists.size());
        assertEquals("back", mLists.get(0).optJSONObject(0).optString("id"));
    }

    @Test
    public void unchangedRefreshSendsNothing() {
        mCamera.refresh();
        assertFalse(mCamera.refresh());
        assertEquals(2, mFeatures.size());
        assertEquals(1, mLists.size());
    }

    @Test
    public void listChangeIsResent() throws Exception {
        mCamera.refresh();
        mList = new JSONArray().put(entry("front"));
        assertTrue(mCamera.refresh());
        assertEquals(2, mLists.size());
        assertEquals("front", mLists.get(1).optJSONObject(0).optString("id"));
        assertEquals(2, mFeatures.size());
    }

    @Test
    public void noPermissionMeansNoFeaturesUntilGranted() {
        mUsable = false;
        mCamera.refresh();
        assertTrue(mFeatures.isEmpty());
        assertEquals(0, mLists.get(0).length());

        mUsable = true;
        assertTrue(mCamera.refresh());
        assertEquals(Arrays.asList("C", "V"), mFeatures);
        assertEquals(1, mLists.get(mLists.size() - 1).length());
    }

    @Test
    public void incompleteEntriesAreDropped() throws Exception {
        final JSONObject noSpec = entry("usb_0");
        noSpec.remove("s");
        mList = new JSONArray().put(entry("back")).put(noSpec);
        mCamera.refresh();
        assertEquals(1, mLists.get(0).length());
    }

    /////////////////////////////////////////////////////////////////// tracker sink (AN-0205)

    private final List<float[]> mBoxes = new ArrayList<>();
    private int mLostCalls;
    private PhoneCameraModule mTracked;

    private PhoneCameraModule trackedModule() {
        if (mTracked == null) {
            mTracked = new PhoneCameraModule(new PhoneCameraModule.Cameras() {
                @Override
                public boolean usable() {
                    return true;
                }

                @Override
                public JSONArray list() {
                    return new JSONArray();
                }
            }, new PhoneCameraModule.Registrar() {
                @Override
                public void addFeature(String feature) {
                }

                @Override
                public void setCameraList(JSONArray cameras) {
                }
            }, new PhoneCameraModule.Tracker() {
                @Override
                public void onTargetBox(float x, float y, float w, float h) {
                    mBoxes.add(new float[]{x, y, w, h});
                }

                @Override
                public void onTargetLost() {
                    mLostCalls++;
                }
            });
        }
        return mTracked;
    }

    private static JSONObject trackerMsg(final int type, final JSONObject ms) throws Exception {
        return new JSONObject()
                .put("ty", "uv")
                .put("mt", type)
                .put("ms", ms);
    }

    private static JSONObject location(final boolean withTrk) throws Exception {
        final JSONObject ms = new JSONObject()
                .put("box", new JSONArray().put(0.4).put(0.3).put(0.2).put(0.1))
                .put("t", new JSONArray().put(new JSONObject().put("x", 0.1).put("y", 0.0)));
        if (withTrk) {
            ms.put("trk", 7);
        }
        return ms;
    }

    private static JSONObject status(final int a) throws Exception {
        return new JSONObject().put("a", a);
    }

    @Test
    public void detectedLockSteersBoxesWithoutTrk() throws Exception {
        final PhoneCameraModule camera = trackedModule();
        camera.onMessage(trackerMsg(1044, status(1)));          // DETECTED
        camera.onMessage(trackerMsg(1043, location(false)));    // manual-lock box, no trk
        assertEquals(1, mBoxes.size());
        assertEquals(0.4, mBoxes.get(0)[0], 0.001);
        assertEquals(0.3, mBoxes.get(0)[1], 0.001);
        assertEquals(0.2, mBoxes.get(0)[2], 0.001);
        assertEquals(0.1, mBoxes.get(0)[3], 0.001);
    }

    @Test
    public void aiBoundBoxSteersWithoutDetectedFirst() throws Exception {
        final PhoneCameraModule camera = trackedModule();
        camera.onMessage(trackerMsg(1043, location(true)));     // trk bound
        assertEquals(1, mBoxes.size());
    }

    @Test
    public void boxWithoutLockReportsLost() throws Exception {
        final PhoneCameraModule camera = trackedModule();
        camera.onMessage(trackerMsg(1043, location(false)));    // no lock held
        assertEquals(0, mBoxes.size());
        assertEquals(1, mLostCalls);
    }

    @Test
    public void lostAndStoppedReleaseTheLock() throws Exception {
        final PhoneCameraModule camera = trackedModule();
        camera.onMessage(trackerMsg(1044, status(1)));          // DETECTED
        camera.onMessage(trackerMsg(1043, location(false)));
        assertEquals(1, mBoxes.size());
        camera.onMessage(trackerMsg(1044, status(0)));          // LOST
        assertEquals(1, mLostCalls);
        camera.onMessage(trackerMsg(1043, location(false)));    // box after loss
        assertEquals(1, mBoxes.size());
        assertEquals(2, mLostCalls);
        camera.onMessage(trackerMsg(1044, status(1)));
        camera.onMessage(trackerMsg(1044, status(3)));          // STOPPED
        assertEquals(3, mLostCalls);
    }

    @Test
    public void overlayActionFeedsTheShapeStore() throws Exception {
        ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.resetForTest();
        try {
            final PhoneCameraModule camera = trackedModule();
            // a GCS-side frame (not "uv") must not reach the store
            camera.onMessage(new JSONObject()
                    .put("mt", 6539)
                    .put("ms", new JSONObject().put("a", 0)
                            .put("s", new JSONObject().put("id", 1).put("type", "rect"))));
            assertTrue(ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.isEmpty());
            // intermodule 6539 lands
            camera.onMessage(trackerMsg(6539, new JSONObject().put("a", 0)
                    .put("s", new JSONObject().put("id", 1).put("type", "rect"))));
            assertFalse(ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.isEmpty());
        } finally {
            ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.resetForTest();
        }
    }

    @Test
    public void liveCameraNameFollowsASwitchAndKeepsTheId() throws Exception {
        final String[] live = {null};
        final JSONArray stored = new JSONArray().put(entry("front").put("ln", "camera 1"));
        final PhoneCameraModule camera = new PhoneCameraModule(new PhoneCameraModule.Cameras() {
            @Override
            public boolean usable() {
                return true;
            }

            @Override
            public JSONArray list() {
                return stored;
            }

            @Override
            public String liveName() {
                return live[0];
            }
        }, new PhoneCameraModule.Registrar() {
            @Override
            public void addFeature(String feature) {
            }

            @Override
            public void setCameraList(JSONArray cameras) {
                mLists.add(cameras);
            }
        });
        // idle: the entry goes out as stored
        assertTrue(camera.refresh());
        assertEquals("camera 1", mLists.get(0).optJSONObject(0).optString("ln"));
        // the stream switched to camera 0: the name follows, the id stays
        live[0] = "camera 0";
        assertTrue(camera.refresh());
        assertEquals(2, mLists.size());
        assertEquals("camera 0", mLists.get(1).optJSONObject(0).optString("ln"));
        assertEquals("front", mLists.get(1).optJSONObject(0).optString("id"));
        // the app's stored entry is not changed
        assertEquals("camera 1", stored.optJSONObject(0).optString("ln"));
        // no change, nothing re-sent
        assertFalse(camera.refresh());
        assertEquals(2, mLists.size());
    }

    @Test
    public void overlayForAnyPhoneCameraKeyLandsAfterASwitch() throws Exception {
        ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.resetForTest();
        try {
            // AN-0258: the list entry still names front (stream at app start)
            // while the stream switched to back; de_tracker sends t=back
            final JSONArray list = new JSONArray().put(entry("front"));
            final PhoneCameraModule camera = new PhoneCameraModule(new PhoneCameraModule.Cameras() {
                @Override
                public boolean usable() {
                    return true;
                }

                @Override
                public JSONArray list() {
                    return list;
                }

                @Override
                public java.util.Set<String> channelKeys() {
                    return new java.util.LinkedHashSet<>(Arrays.asList("back", "front", "cam_2"));
                }
            }, new PhoneCameraModule.Registrar() {
                @Override
                public void addFeature(String feature) {
                }

                @Override
                public void setCameraList(JSONArray cameras) {
                }
            });
            camera.refresh();
            // a target that is no phone camera is still dropped
            camera.onMessage(trackerMsg(6539, new JSONObject().put("a", 0).put("t", "thermal")
                    .put("s", new JSONObject().put("id", 1).put("type", "rect"))));
            assertTrue(ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.isEmpty());
            camera.onMessage(trackerMsg(6539, new JSONObject().put("a", 0).put("t", "back")
                    .put("s", new JSONObject().put("id", 1).put("type", "rect"))));
            assertFalse(ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.isEmpty());
        } finally {
            ap.andruavmiddlelibrary.webrtc.camera.OverlayShapeStore.resetForTest();
        }
    }
}
