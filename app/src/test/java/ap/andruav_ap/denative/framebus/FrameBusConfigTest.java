package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** framebus.config.json parsing (AN-0197): defaults and floor values. */
public class FrameBusConfigTest {

    @Test
    public void missingFileGivesDefaults() {
        final FrameBusConfig config = FrameBusConfig.parse(null);
        assertTrue(config.enabled);
        assertTrue(config.headless);
        assertEquals(640, config.width);
        assertEquals(480, config.height);
        assertEquals(15, config.fps);
        assertEquals(4, config.slotCount);
        assertEquals("", config.socketPath);
        assertEquals("", config.replayFile);
        assertEquals(0, config.replayFps);
    }

    @Test
    public void jsonKeysParse() throws Exception {
        final JSONObject json = new JSONObject()
                .put("enabled", false)
                .put("headless", false)
                .put("width", 320)
                .put("height", 240)
                .put("fps", 30)
                .put("slot_count", 6)
                .put("socket_path", "/tmp/fb.sock")
                .put("replay_file", "/sdcard/test.mp4")
                .put("replay_fps", 10);
        final FrameBusConfig config = FrameBusConfig.parse(json);
        assertFalse(config.enabled);
        assertFalse(config.headless);
        assertEquals(320, config.width);
        assertEquals(240, config.height);
        assertEquals(30, config.fps);
        assertEquals(6, config.slotCount);
        assertEquals("/tmp/fb.sock", config.socketPath);
        assertEquals("/sdcard/test.mp4", config.replayFile);
        assertEquals(10, config.replayFps);
    }

    @Test
    public void nonPositiveSizesFloorToDefaults() throws Exception {
        final JSONObject json = new JSONObject()
                .put("width", 0).put("height", -1).put("slot_count", 0);
        final FrameBusConfig config = FrameBusConfig.parse(json);
        assertEquals(640, config.width);
        assertEquals(480, config.height);
        assertEquals(4, config.slotCount);
    }
}
