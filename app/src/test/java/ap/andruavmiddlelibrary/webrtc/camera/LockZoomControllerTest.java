package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/**
 * AN-0205: feed target boxes and check the steered crop region, its
 * deadband, its rate limit and the restore path.
 *
 * Frame: a 4000x3000 sensor active array at (0,0), 4:3 output, zoomMax 8.
 */
public class LockZoomControllerTest {

    private static final int W = 4000;
    private static final int H = 3000;
    private static final float ZOOM_MAX = 8.0f;
    private static final float ASPECT = 4.0f / 3.0f;

    private LockZoomController mLock;

    private static int width(final int[] r) { return r[2] - r[0]; }
    private static int height(final int[] r) { return r[3] - r[1]; }
    private static float centreX(final int[] r) { return (r[0] + r[2]) / 2f; }
    private static float centreY(final int[] r) { return (r[1] + r[3]) / 2f; }

    /** Advances the controller in 50 ms ticks until stable or timeout. */
    private int[] settle(final long startMs, final long maxMs) {
        long now = startMs;
        int[] last = mLock.tick(now);
        while (now - startMs < maxMs) {
            now += 50;
            final int[] next = mLock.tick(now);
            if (next[0] == last[0] && next[1] == last[1]
                    && next[2] == last[2] && next[3] == last[3]) {
                return next;
            }
            last = next;
        }
        return last;
    }

    @Before
    public void setUp() {
        mLock = new LockZoomController();
        mLock.setFrame(0, 0, W, H, ZOOM_MAX, ASPECT);
    }

    @Test
    public void noBoxStaysFullFrame() {
        final int[] crop = mLock.tick(0);
        assertFalse(mLock.zoomed());
        assertEquals(W, width(crop));
        assertEquals(H, height(crop));
    }

    @Test
    public void firstLockSnapsCropOntoTarget() {
        // A 10%-sized person box centred at the left quarter.
        mLock.onTargetBox(0.15f, 0.40f, 0.10f, 0.13f, 0);
        final int[] crop = mLock.tick(0);
        assertTrue(mLock.zoomed());
        // The box must sit inside the crop.
        final float boxCx = (0.15f + 0.05f) * W;
        final float boxCy = (0.40f + 0.065f) * H;
        assertTrue(crop[0] <= boxCx && crop[2] >= boxCx);
        assertTrue(crop[1] <= boxCy && crop[3] >= boxCy);
        // ~2.2x margin over the bigger edge: box height 390px ->
        // width 520px-equivalent * 2.2 = ~1144px.
        assertTrue(width(crop) > 1000 && width(crop) < 1400);
    }

    @Test
    public void cropAspectMatchesOutput() {
        mLock.onTargetBox(0.3f, 0.3f, 0.1f, 0.1f, 0);
        final int[] crop = mLock.tick(0);
        assertEquals(ASPECT, width(crop) / (float) height(crop), 0.02f);
    }

    @Test
    public void boxAtEdgeClampsCropInsideArray() {
        // Box jammed into the corner: the crop moves to it but stays inside.
        mLock.onTargetBox(0.0f, 0.0f, 0.08f, 0.10f, 0);
        final int[] crop = mLock.tick(0);
        assertTrue(crop[0] >= 0);
        assertTrue(crop[1] >= 0);
        assertTrue(crop[2] <= W);
        assertTrue(crop[3] <= H);
    }

    @Test
    public void tinyBoxRespectsZoomMax() {
        // A 1% box would want a ~88px crop but the zoom limit is 8x -> 500px.
        mLock.onTargetBox(0.5f, 0.5f, 0.01f, 0.01f, 0);
        final int[] crop = mLock.tick(0);
        assertTrue(width(crop) >= W / ZOOM_MAX - 1);
    }

    @Test
    public void hugeBoxKeepsFullFrame() {
        mLock.onTargetBox(0.1f, 0.1f, 0.8f, 0.8f, 0);
        final int[] crop = mLock.tick(0);
        assertFalse(mLock.zoomed());
        assertEquals(W, width(crop));
    }

    @Test
    public void cropFollowsMovingTarget() {
        mLock.onTargetBox(0.4f, 0.4f, 0.1f, 0.13f, 0);
        settle(0, 2000);
        final float centreBefore = centreX(mLock.tick(1000));
        // The target moves far right - the crop must drift after it.
        for (long now = 1000; now <= 3000; now += 50) {
            mLock.onTargetBox(0.75f, 0.4f, 0.1f, 0.13f, now);
            mLock.tick(now);
        }
        final float centreAfter = centreX(mLock.tick(3000));
        assertTrue(centreAfter > centreBefore + W * 0.2f);
    }

    @Test
    public void movementIsRateLimited() {
        // Lock held on the left (boxes keep arriving), then the target
        // teleports to the right edge: one 50 ms tick may move the centre
        // by at most TRACK_SLEW * dt - the fresh-lock snap does not apply
        // while the lock lives.
        for (long now = 0; now <= 2000; now += 50) {
            mLock.onTargetBox(0.1f, 0.4f, 0.1f, 0.13f, now);
            mLock.tick(now);
        }
        final int[] before = mLock.tick(2000);
        mLock.onTargetBox(0.85f, 0.4f, 0.1f, 0.13f, 2000);
        final int[] after = mLock.tick(2050);
        final float stepLimit = 0.8f * 50 / 1000f * W;
        assertTrue(Math.abs(centreX(after) - centreX(before)) <= stepLimit + 1f);
    }

    @Test
    public void deadbandDoesNotHunt() {
        mLock.onTargetBox(0.4f, 0.4f, 0.1f, 0.13f, 0);
        final int[] settled = settle(0, 2000);
        // A jitter of the box inside the deadband leaves the crop untouched.
        for (long now = 2000; now <= 2400; now += 50) {
            mLock.onTargetBox(0.405f, 0.405f, 0.1f, 0.13f, now);
            final int[] crop = mLock.tick(now);
            assertEquals(settled[0], crop[0]);
            assertEquals(settled[1], crop[1]);
            assertEquals(settled[2], crop[2]);
            assertEquals(settled[3], crop[3]);
        }
    }

    @Test
    public void lostRestoresFullFrameWithinOneSecond() {
        mLock.onTargetBox(0.05f, 0.05f, 0.1f, 0.13f, 0);
        settle(0, 2000);
        assertTrue(mLock.zoomed());
        mLock.onTargetLost();
        // The restore must land inside 1 s.
        final int[] crop = settle(0, 1000);
        assertFalse(mLock.zoomed());
        assertEquals(W, width(crop));
        assertEquals(H, height(crop));
    }

    @Test
    public void staleBoxTimesOutIntoRestore() {
        mLock.onTargetBox(0.05f, 0.05f, 0.1f, 0.13f, 0);
        settle(0, 2000);
        assertTrue(mLock.zoomed());
        // No boxes for longer than the 2500 ms target timeout.
        mLock.tick(2800);
        final int[] crop = settle(2800, 1000);
        assertFalse(mLock.zoomed());
        assertEquals(W, width(crop));
    }

    @Test
    public void smoothEngageZoomsInWithoutAJump() {
        // AN-0261: a fresh lock starts from the full frame and closes in at
        // ENGAGE_SLEW (1.5 frame/s) instead of snapping onto the box
        mLock.setSmoothEngage(true);
        mLock.tick(0);
        mLock.onTargetBox(0.15f, 0.40f, 0.10f, 0.13f, 0);
        final int[] first = mLock.tick(0);
        assertEquals(W, width(first));
        final int[] step = mLock.tick(50);
        assertTrue(width(step) < W);
        assertTrue(W - width(step) <= 1.5f * 50 / 1000f * W + 2f);
        // it still lands on the target within about a second
        long now = 50;
        for (; now <= 1500; now += 50) {
            mLock.onTargetBox(0.15f, 0.40f, 0.10f, 0.13f, now);
            mLock.tick(now);
        }
        final int[] settled = mLock.tick(now);
        assertTrue(width(settled) > 1000 && width(settled) < 1400);
        final float boxCx = (0.15f + 0.05f) * W;
        assertTrue(settled[0] <= boxCx && settled[2] >= boxCx);
    }

    @Test
    public void nonZeroOriginFrameIsRespected() {
        // The active array need not start at (0,0): the crop lands inside it.
        mLock.setFrame(100, 200, W, H, ZOOM_MAX, ASPECT);
        mLock.onTargetBox(0.4f, 0.4f, 0.1f, 0.13f, 0);
        final int[] crop = mLock.tick(0);
        assertTrue(crop[0] >= 100);
        assertTrue(crop[1] >= 200);
        assertTrue(crop[2] <= 100 + W);
        assertTrue(crop[3] <= 200 + H);
    }
}
