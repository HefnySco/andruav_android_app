package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import ap.andruavmiddlelibrary.webrtc.camera.CameraProfile;
import ap.andruavmiddlelibrary.webrtc.camera.CameraProfileHolder;
import ap.andruavmiddlelibrary.webrtc.camera.DualStreamPolicy;
import ap.andruavmiddlelibrary.webrtc.camera.FrameClock;
import ap.andruavmiddlelibrary.webrtc.camera.Nv21Copy;
import ap.andruavmiddlelibrary.webrtc.camera.Nv21Scale;

/** AN-0214: pure-logic proofs for the six frame-bus producer fixes. */
public class FrameBusProducerDefectsTest {

    @Test
    public void requestedProfileSurvivesCapturerHandover() {
        CameraProfileHolder.request(CameraProfile.LANDING);
        // a new capturer instance starts at DEFAULT but reads the holder
        assertEquals(CameraProfile.LANDING, CameraProfileHolder.requested());
        CameraProfileHolder.request(CameraProfile.DEFAULT);
        assertEquals(CameraProfile.DEFAULT, CameraProfileHolder.requested());
    }

    @Test
    public void busResumesAfterDisconnect() {
        assertTrue(DualStreamPolicy.resumeAfterDisconnect(true, true));
        assertFalse(DualStreamPolicy.resumeAfterDisconnect(false, true));
        assertFalse(DualStreamPolicy.resumeAfterDisconnect(true, false));
        assertTrue(DualStreamPolicy.shouldResumeBus(true, true, false, false, 0));
        assertFalse(DualStreamPolicy.shouldResumeBus(true, true, true, false, 0));
        assertFalse(DualStreamPolicy.shouldResumeBus(false, true, false, false, 0));
    }

    @Test
    public void oneMonotonicClockForCameraAndReplay() {
        // MONOTONIC-source sensor: timestamp passes through
        assertEquals(5_000_000L, FrameClock.toMonotonicUsec(5_000_000_000L, false, 9L, 1L));
        // BOOTTIME-source sensor: boot is 3 s ahead of monotonic
        final long boot = 13_000_000_000L;
        final long mono = 10_000_000_000L;
        assertEquals(7_000_000L, FrameClock.toMonotonicUsec(10_000_000_000L, true, boot, mono));
        // a frame taken "now" on BOOTTIME equals monotonic now
        assertEquals(mono / 1000L, FrameClock.toMonotonicUsec(boot, true, boot, mono));
    }

    @Test
    public void largeFrameFitsRingSlotAndKeepsPayload() {
        final int max = Nv21Copy.nv21Length(1280, 720);
        final int[] fit = Nv21Scale.fitSize(1920, 1080, max);
        assertTrue(fit[0] % 2 == 0 && fit[1] % 2 == 0);
        assertTrue(Nv21Copy.nv21Length(fit[0], fit[1]) <= max);
        assertTrue(Nv21Copy.nv21Length(fit[0], fit[1]) > 0);
        assertArrayEquals(new int[] {640, 480}, Nv21Scale.fitSize(640, 480, max));

        final byte[] src = new byte[Nv21Copy.nv21Length(1920, 1080)];
        java.util.Arrays.fill(src, (byte) 7);
        final byte[] dst = new byte[Nv21Copy.nv21Length(fit[0], fit[1])];
        Nv21Scale.scale(src, 1920, 1080, dst, fit[0], fit[1]);
        assertEquals(7, dst[0]);
        assertEquals(7, dst[dst.length - 1]);
    }

    @Test
    public void stopBeforeStartRunsNoStartBody() {
        final StartStopGate gate = new StartStopGate();
        final AtomicBoolean producerUp = new AtomicBoolean();
        final AtomicBoolean sinkSet = new AtomicBoolean();
        gate.stop(() -> { });
        assertFalse(gate.runStart(() -> { producerUp.set(true); sinkSet.set(true); }));
        assertFalse(producerUp.get());
        assertFalse(sinkSet.get());
    }

    @Test
    public void stopDuringStartWaitsThenTearsEverythingDown() throws Exception {
        final StartStopGate gate = new StartStopGate();
        final AtomicBoolean producerUp = new AtomicBoolean();
        final AtomicBoolean sinkSet = new AtomicBoolean();
        final CountDownLatch inBody = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger order = new AtomicInteger();
        final Thread worker = new Thread(() -> gate.runStart(() -> {
            producerUp.set(true);
            inBody.countDown();
            try {
                release.await();
            } catch (InterruptedException ignored) {
            }
            sinkSet.set(true);
            order.set(1);
        }));
        worker.start();
        inBody.await();
        final Thread stopper = new Thread(() -> gate.stop(() -> {
            assertEquals("teardown runs after the start body", 1, order.get());
            producerUp.set(false);
            sinkSet.set(false);
        }));
        stopper.start();
        release.countDown();
        worker.join();
        stopper.join();
        assertFalse(producerUp.get());
        assertFalse(sinkSet.get());
        assertTrue(gate.isStopped());
    }
}
