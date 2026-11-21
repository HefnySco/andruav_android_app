package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ap.andruavmiddlelibrary.webrtc.camera.DualStreamPolicy;

/**
 * Second-stream layout decisions (AN-0197): when the session must be
 * the single-YUV shape and when a configure failure retries into it.
 */
public class DualStreamPolicyTest {

    @Test
    public void yuvSelectorAlwaysForcesSingleStream() {
        assertTrue(DualStreamPolicy.useSingleYuvSession(true, false, true, false));
        assertTrue(DualStreamPolicy.useSingleYuvSession(true, false, false, false));
    }

    @Test
    public void headlessBusOnlyCapturerIsAlwaysSingleStream() {
        assertTrue(DualStreamPolicy.useSingleYuvSession(false, true, true, false));
        assertTrue(DualStreamPolicy.useSingleYuvSession(false, true, false, true));
    }

    @Test
    public void legacyHardwareWithBusGoesSingleStream() {
        assertTrue(DualStreamPolicy.useSingleYuvSession(false, false, true, true));
    }

    @Test
    public void normalSessionAddsTheSecondStream() {
        assertFalse(DualStreamPolicy.useSingleYuvSession(false, false, true, false));
    }

    @Test
    public void noBusNoSecondStreamMatters() {
        // Without the bus there is no second output; the policy only
        // picks the YUV shape when something forces it.
        assertFalse(DualStreamPolicy.useSingleYuvSession(false, false, false, false));
        assertFalse(DualStreamPolicy.useSingleYuvSession(false, false, false, true));
    }

    @Test
    public void configureFailureRetriesOnlyWithBusStream() {
        assertTrue(DualStreamPolicy.retryAsYuv(true));
        assertFalse(DualStreamPolicy.retryAsYuv(false));
    }
}
