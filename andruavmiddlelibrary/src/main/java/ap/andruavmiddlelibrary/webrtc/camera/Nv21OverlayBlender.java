package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Blends an ARGB overlay pixel array into an NV21 frame (Y plane then VU
 * interleaved). Used on the ImageReader(YUV_420_888) -> NV21Buffer capture
 * path so the same Canvas-drawn overlay reaches the encoder. Runs only
 * while shapes exist; alpha 0 pixels cost nothing.
 */
public final class Nv21OverlayBlender {

    private Nv21OverlayBlender() {
    }

    /**
     * overlay: width*height ARGB pixels (Bitmap.getPixels output).
     * nv21: width*height*3/2 buffer, same geometry.
     */
    public static void blend(final int[] overlay, final byte[] nv21,
                             final int width, final int height) {
        if (overlay == null || nv21 == null) return;
        final int frameSize = width * height;
        for (int y = 0; y < height; y++) {
            final int rowOffset = y * width;
            final int chromaRow = frameSize + (y >> 1) * width;
            for (int x = 0; x < width; x++) {
                final int pixel = overlay[rowOffset + x];
                final int alpha = (pixel >>> 24) & 0xFF;
                if (alpha == 0) continue;
                final int r = (pixel >>> 16) & 0xFF;
                final int g = (pixel >>> 8) & 0xFF;
                final int b = pixel & 0xFF;
                // BT.601 full-range; the HW encoder accepts the same range
                // the NV21Buffer conversion writes.
                int luminance = (66 * r + 129 * g + 25 * b + 128 >> 8) + 16;
                final int index = rowOffset + x;
                final int base = nv21[index] & 0xFF;
                luminance = (base * (255 - alpha) + luminance * alpha) / 255;
                nv21[index] = (byte) Math.min(255, Math.max(0, luminance));
                // chroma at half resolution, V first then U
                if ((x & 1) == 0 && (y & 1) == 0) {
                    int v = (112 * r - 94 * g - 18 * b + 128 >> 8) + 128;
                    int u = (-38 * r - 74 * g + 112 * b + 128 >> 8) + 128;
                    final int cIndex = chromaRow + x;
                    final int baseV = nv21[cIndex] & 0xFF;
                    final int baseU = nv21[cIndex + 1] & 0xFF;
                    nv21[cIndex] = (byte) Math.min(255, Math.max(0,
                            (baseV * (255 - alpha) + v * alpha) / 255));
                    nv21[cIndex + 1] = (byte) Math.min(255, Math.max(0,
                            (baseU * (255 - alpha) + u * alpha) / 255));
                }
            }
        }
    }
}
