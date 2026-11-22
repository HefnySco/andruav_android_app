package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * One-shared-camera arbitration (AN-0219): the headless frame-bus
 * capturer must never open the camera while a stream session holds or
 * is opening it - that is what produced the evict ping-pong.
 */
public class DualStreamArbitrationTest {

    @Test
    public void busResumesOnlyWhenNoStreamClaimsTheCamera() {
        // yielded, still wants capture, no session of its own.
        assertTrue(DualStreamPolicy.shouldResumeBus(true, true, false, false, 0));
        // Same state but a stream session holds the camera: the delayed
        // resume firing here is what evicted the live FPV session.
        assertFalse(DualStreamPolicy.shouldResumeBus(true, true, false, false, 1));
        assertFalse(DualStreamPolicy.shouldResumeBus(true, true, false, false, 2));
    }

    @Test
    public void busNeverResumesWithoutYield() {
        assertFalse(DualStreamPolicy.shouldResumeBus(false, true, false, false, 0));
    }

    @Test
    public void busNeverResumesWhenItStoppedWantingCapture() {
        assertFalse(DualStreamPolicy.shouldResumeBus(true, false, false, false, 0));
    }

    @Test
    public void busNeverResumesOverItsOwnLiveSession() {
        assertFalse(DualStreamPolicy.shouldResumeBus(true, true, true, false, 0));
        assertFalse(DualStreamPolicy.shouldResumeBus(true, true, false, true, 0));
    }

    @Test
    public void disconnectResumeIsForTheBusOnly() {
        assertTrue(DualStreamPolicy.resumeAfterDisconnect(true, true));
        assertFalse(DualStreamPolicy.resumeAfterDisconnect(true, false));
        assertFalse(DualStreamPolicy.resumeAfterDisconnect(false, true));
    }

    // AN-0221: a headless still never opens a camera a stream session
    // claims - the open would evict the live FPV session.
    @Test
    public void stillNeverOpensAStreamClaimedCamera() {
        assertFalse(DualStreamPolicy.stillMayOpenCamera(true));
        assertTrue(DualStreamPolicy.stillMayOpenCamera(false));
    }

    // AN-0221: the bus yields only when its session is on the still's
    // camera - or its id is unresolved (auto-pick takes the shared back
    // camera). A still on a different camera leaves the bus alone.
    @Test
    public void busYieldsOnlyForAStillOnItsOwnCamera() {
        assertTrue(DualStreamPolicy.busYieldsForStill(true, "0", "0"));
        assertTrue(DualStreamPolicy.busYieldsForStill(true, null, "0"));
        assertFalse(DualStreamPolicy.busYieldsForStill(true, "1", "0"));
        assertFalse(DualStreamPolicy.busYieldsForStill(false, "0", "0"));
    }
}
