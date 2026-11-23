package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Memory-pressure levels (AN-0223): the watermark entries and exits with
 * hysteresis, the capture-size scaling, and the frame-bus gate.
 */
public class MemoryPressurePolicyTest {

    private static final long MB = 1024L * 1024;
    private static final long TOTAL = 7500 * MB;   // MNA-LX9-class device

    @Test
    public void comfortableMemoryStaysNormal() {
        assertEquals(MemoryPressurePolicy.LEVEL_NORMAL,
                MemoryPressurePolicy.levelFor(2000 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_NORMAL));
        // Above the elevated exit mark (16 % of 7500 MB) -> normal.
        assertEquals(MemoryPressurePolicy.LEVEL_NORMAL,
                MemoryPressurePolicy.levelFor(1200 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_ELEVATED));
    }

    @Test
    public void elevatedEntersAtTwelvePercent() {
        // 974 MB of 7500 MB = 12 % -> elevated; 975 MB = 13 % -> normal.
        assertEquals(MemoryPressurePolicy.LEVEL_ELEVATED,
                MemoryPressurePolicy.levelFor(974 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_NORMAL));
        assertEquals(MemoryPressurePolicy.LEVEL_NORMAL,
                MemoryPressurePolicy.levelFor(975 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_NORMAL));
    }

    @Test
    public void elevatedHoldsUntilFifteenPercent() {
        // Still inside the hysteresis band: 13 % holds ELEVATED.
        assertEquals(MemoryPressurePolicy.LEVEL_ELEVATED,
                MemoryPressurePolicy.levelFor(975 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_ELEVATED));
        // A fresh NORMAL level does not enter on the band alone.
        assertEquals(MemoryPressurePolicy.LEVEL_NORMAL,
                MemoryPressurePolicy.levelFor(975 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_NORMAL));
    }

    @Test
    public void criticalEntersAtSevenPercentOrLowMemoryFlag() {
        assertEquals(MemoryPressurePolicy.LEVEL_CRITICAL,
                MemoryPressurePolicy.levelFor(525 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_ELEVATED));
        // The system's lowMemory flag forces critical at any availMem.
        assertEquals(MemoryPressurePolicy.LEVEL_CRITICAL,
                MemoryPressurePolicy.levelFor(3000 * MB, TOTAL, true,
                        MemoryPressurePolicy.LEVEL_NORMAL));
    }

    @Test
    public void criticalHoldsUntilTenPercentThenStepsDown() {
        assertEquals(MemoryPressurePolicy.LEVEL_CRITICAL,
                MemoryPressurePolicy.levelFor(700 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_CRITICAL));
        // Above the critical exit but inside the elevated band: one
        // level down at a time, never straight to normal.
        assertEquals(MemoryPressurePolicy.LEVEL_ELEVATED,
                MemoryPressurePolicy.levelFor(826 * MB, TOTAL, false,
                        MemoryPressurePolicy.LEVEL_CRITICAL));
    }

    @Test
    public void zeroTotalFallsBackToTheFlagOnly() {
        assertEquals(MemoryPressurePolicy.LEVEL_NORMAL,
                MemoryPressurePolicy.levelFor(0, 0, false,
                        MemoryPressurePolicy.LEVEL_CRITICAL));
        assertEquals(MemoryPressurePolicy.LEVEL_CRITICAL,
                MemoryPressurePolicy.levelFor(0, 0, true,
                        MemoryPressurePolicy.LEVEL_NORMAL));
    }

    @Test
    public void captureSizeScalesPerLevel() {
        assertArrayEquals(new int[] {1280, 720},
                MemoryPressurePolicy.captureSize(1280, 720,
                        MemoryPressurePolicy.LEVEL_NORMAL));
        assertArrayEquals(new int[] {960, 540},
                MemoryPressurePolicy.captureSize(1280, 720,
                        MemoryPressurePolicy.LEVEL_ELEVATED));
        assertArrayEquals(new int[] {640, 360},
                MemoryPressurePolicy.captureSize(1280, 720,
                        MemoryPressurePolicy.LEVEL_CRITICAL));
    }

    @Test
    public void captureSizeKeepsEvenSidesAndAFloor() {
        final int[] odd = MemoryPressurePolicy.captureSize(1279, 721,
                MemoryPressurePolicy.LEVEL_ELEVATED);
        assertEquals(0, odd[0] & 1);
        assertEquals(0, odd[1] & 1);
        final int[] tiny = MemoryPressurePolicy.captureSize(3, 3,
                MemoryPressurePolicy.LEVEL_CRITICAL);
        assertTrue(tiny[0] >= 2 && tiny[1] >= 2);
    }

    @Test
    public void busSecondOutputDropsOnlyAtCritical() {
        assertTrue(MemoryPressurePolicy.busStreamAllowed(
                MemoryPressurePolicy.LEVEL_NORMAL));
        assertTrue(MemoryPressurePolicy.busStreamAllowed(
                MemoryPressurePolicy.LEVEL_ELEVATED));
        assertFalse(MemoryPressurePolicy.busStreamAllowed(
                MemoryPressurePolicy.LEVEL_CRITICAL));
    }
}
