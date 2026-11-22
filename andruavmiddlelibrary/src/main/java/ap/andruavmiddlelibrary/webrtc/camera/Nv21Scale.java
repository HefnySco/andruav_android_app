package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Nearest-neighbour NV21 downscale for the frame bus (AN-0214). The
 * single-YUV path can capture larger than the ring slot; the bus then
 * gets a scaled frame instead of an empty slot.
 */
public final class Nv21Scale {

    private Nv21Scale() {
    }

    /**
     * Largest size with the source aspect whose NV21 frame fits maxBytes.
     * Both sides are even. Returns {w, h}; the source size when it fits.
     */
    public static int[] fitSize(final int width, final int height, final int maxBytes) {
        if (Nv21Copy.nv21Length(width, height) <= maxBytes) {
            return new int[] {width, height};
        }
        final double scale = Math.sqrt((double) maxBytes * 2.0 / 3.0 / ((double) width * height));
        int w = ((int) (width * scale)) & ~1;
        int h = ((int) (height * scale)) & ~1;
        while (w > 2 && h > 2 && Nv21Copy.nv21Length(w, h) > maxBytes) {
            w -= 2;
            h -= 2;
        }
        return new int[] {Math.max(2, w), Math.max(2, h)};
    }

    /** Scale a tightly packed NV21 frame (stride == width) to dstW x dstH. */
    public static void scale(final byte[] src, final int srcW, final int srcH,
                             final byte[] dst, final int dstW, final int dstH) {
        for (int y = 0; y < dstH; y++) {
            final int sy = y * srcH / dstH;
            for (int x = 0; x < dstW; x++) {
                dst[y * dstW + x] = src[sy * srcW + x * srcW / dstW];
            }
        }
        final int srcUv = srcW * srcH;
        final int dstUv = dstW * dstH;
        for (int y = 0; y < dstH / 2; y++) {
            final int sy = y * (srcH / 2) / (dstH / 2);
            for (int x = 0; x < dstW / 2; x++) {
                final int sx = x * (srcW / 2) / (dstW / 2);
                dst[dstUv + y * dstW + 2 * x] = src[srcUv + sy * srcW + 2 * sx];
                dst[dstUv + y * dstW + 2 * x + 1] = src[srcUv + sy * srcW + 2 * sx + 1];
            }
        }
    }
}
