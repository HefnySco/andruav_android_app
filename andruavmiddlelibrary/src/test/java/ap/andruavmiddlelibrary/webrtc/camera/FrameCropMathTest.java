package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** AN-0261: the lock crop (active-array pixels) mapped onto a stream buffer. */
public class FrameCropMathTest {

    // 4:3 sensor, 16:9 stream: the stream shows the centred 4000x2250 band
    private static final int AW = 4000;
    private static final int AH = 3000;
    private static final int BW = 1280;
    private static final int BH = 720;

    @Test
    public void fullArrayIsNoCrop() {
        assertNull(FrameCropMath.bufferCrop(0, 0, AW, AH, 0, 0, AW, AH, BW, BH, false));
    }

    @Test
    public void streamBandIsNoCrop() {
        assertNull(FrameCropMath.bufferCrop(0, 0, AW, AH, 0, 375, AW, 2625, BW, BH, false));
    }

    @Test
    public void centredHalfCropMapsToTheCentredHalf() {
        // half the band, centred: 2000x1125 at (1000, 937.5)
        final int[] c = FrameCropMath.bufferCrop(0, 0, AW, AH, 1000, 937, 3000, 2062, BW, BH, false);
        assertNotNull(c);
        assertEquals(640, c[2], 2);
        assertEquals(360, c[3], 2);
        assertEquals(320, c[0], 2);
        assertEquals(180, c[1], 2);
    }

    @Test
    public void cropKeepsTheStreamAspectAndEvenEdges() {
        final int[] c = FrameCropMath.bufferCrop(0, 0, AW, AH, 200, 600, 1800, 1500, BW, BH, false);
        assertNotNull(c);
        assertEquals(BW / (float) BH, c[2] / (float) c[3], 0.03f);
        for (int v : c) assertEquals(0, v & 1);
    }

    @Test
    public void cropAboveTheBandIsShiftedInside() {
        // a crop at the top of the 4:3 array, partly outside the 16:9 band
        final int[] c = FrameCropMath.bufferCrop(0, 0, AW, AH, 1500, 0, 2500, 562, BW, BH, false);
        assertNotNull(c);
        assertEquals(0, c[1]);
        assertTrue(c[0] + c[2] <= BW);
        assertTrue(c[1] + c[3] <= BH);
    }

    @Test
    public void mirroredBufferFlipsTheCropX() {
        final int[] plain = FrameCropMath.bufferCrop(0, 0, AW, AH, 200, 937, 1200, 1500, BW, BH, false);
        final int[] mirror = FrameCropMath.bufferCrop(0, 0, AW, AH, 200, 937, 1200, 1500, BW, BH, true);
        assertNotNull(plain);
        assertNotNull(mirror);
        assertEquals(BW - plain[0] - plain[2], mirror[0], 2);
        assertEquals(plain[1], mirror[1]);
    }

    @Test
    public void nonZeroArrayOriginIsRespected() {
        final int[] a = FrameCropMath.bufferCrop(0, 0, AW, AH, 1000, 937, 3000, 2062, BW, BH, false);
        final int[] b = FrameCropMath.bufferCrop(100, 50, AW, AH, 1100, 987, 3100, 2112, BW, BH, false);
        assertNotNull(a);
        assertNotNull(b);
        for (int i = 0; i < 4; i++) assertEquals(a[i], b[i], 2);
    }

    @Test
    public void badInputIsNoCrop() {
        assertNull(FrameCropMath.bufferCrop(0, 0, 0, AH, 0, 0, 10, 10, BW, BH, false));
        assertNull(FrameCropMath.bufferCrop(0, 0, AW, AH, 10, 10, 10, 20, BW, BH, false));
    }
}
