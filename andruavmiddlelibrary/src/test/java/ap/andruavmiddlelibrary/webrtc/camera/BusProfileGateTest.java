package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * AN-0222: a bus-consumer camera profile (de_precland profile=landing)
 * lands only on a headless bus session. A live stream session feeds the
 * user's video - applying the landing mods there froze autofocus and
 * could stop the stream.
 */
public class BusProfileGateTest {

    @Test
    public void busProfileLandsOnlyOnAHeadlessBusSession() {
        assertTrue(DualStreamPolicy.busProfileAppliesToSession(true));
        assertFalse(DualStreamPolicy.busProfileAppliesToSession(false));
    }
}
