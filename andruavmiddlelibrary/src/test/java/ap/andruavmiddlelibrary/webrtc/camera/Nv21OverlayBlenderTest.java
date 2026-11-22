package ap.andruavmiddlelibrary.webrtc.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * DE-0276: the ARGB->NV21 blend on the YUV capture path. The overlay
 * alpha-blends the luma and chroma planes; transparent pixels pass
 * through.
 */
public class Nv21OverlayBlenderTest {

    @Test
    public void opaquePixelWritesLumaAndChroma() {
        final int width = 4, height = 4;
        final byte[] nv21 = new byte[width * height * 3 / 2];
        Arrays.fill(nv21, (byte) 128); // mid grey
        final int[] overlay = new int[width * height];
        overlay[0] = 0xFFFFFFFF; // opaque white at (0,0)
        Nv21OverlayBlender.blend(overlay, nv21, width, height);
        // Y plane: (0,0) brightens toward 235+, an undrawn pixel stays 128.
        assertTrue((nv21[0] & 0xFF) > 220);
        assertEquals(128, nv21[1] & 0xFF);
        // Chroma of a white pixel stays neutral ~128.
        final int chroma = width * height;
        assertTrue(Math.abs((nv21[chroma] & 0xFF) - 128) <= 8);
        assertTrue(Math.abs((nv21[chroma + 1] & 0xFF) - 128) <= 8);
    }

    @Test
    public void redPixelRaisesVPlane() {
        final int width = 4, height = 4;
        final byte[] nv21 = new byte[width * height * 3 / 2];
        Arrays.fill(nv21, (byte) 0);
        final int[] overlay = new int[width * height];
        overlay[0] = 0xFFFF0000; // opaque red
        Nv21OverlayBlender.blend(overlay, nv21, width, height);
        final int chroma = width * height;
        // NV21 stores V first: red has a strong V, a weak U.
        assertTrue((nv21[chroma] & 0xFF) > 200);
        assertTrue((nv21[chroma + 1] & 0xFF) < 120);
    }

    @Test
    public void transparentPixelLeavesTheFrame() {
        final int width = 4, height = 4;
        final byte[] nv21 = new byte[width * height * 3 / 2];
        Arrays.fill(nv21, (byte) 77);
        Nv21OverlayBlender.blend(new int[width * height], nv21, width, height);
        for (byte b : nv21) {
            assertEquals(77, b);
        }
    }
}
