package ap.andruavmiddlelibrary.webrtc.camera;

import java.nio.ByteBuffer;

/**
 * YUV_420_888 planes -> packed NV21 (Y plane then interleaved VU).
 * Pure java.nio so the stride handling runs under plain JUnit; the
 * capturer hands it the Image planes of both its ImageReader outputs
 * (AN-0197).
 */
public final class Nv21Copy {

    private Nv21Copy() {
    }

    /** Packed NV21 byte count for a width x height frame. */
    public static int nv21Length(final int width, final int height) {
        return width * height * 3 / 2;
    }

    /**
     * Copy three YUV_420_888 planes into out[0 .. nv21Length).
     * Strides are the Image.Plane row/pixel strides; buffers are read
     * through duplicates so their positions are untouched.
     */
    public static void copy(final ByteBuffer yBuffer, final int yRowStride, final int yPixelStride,
                            final ByteBuffer uBuffer, final int uRowStride, final int uPixelStride,
                            final ByteBuffer vBuffer, final int vRowStride, final int vPixelStride,
                            final int width, final int height, final byte[] out) {
        final int ySize = width * height;
        int offset = 0;

        final ByteBuffer y = yBuffer.duplicate();
        if (yPixelStride == 1 && yRowStride == width) {
            y.get(out, 0, ySize);
            offset = ySize;
        } else if (yPixelStride == 1) {
            for (int row = 0; row < height; ++row) {
                y.position(row * yRowStride);
                y.get(out, offset, width);
                offset += width;
            }
        } else {
            for (int row = 0; row < height; ++row) {
                for (int col = 0; col < width; ++col) {
                    out[offset++] = y.get(row * yRowStride + col * yPixelStride);
                }
            }
        }
        offset = ySize;

        final ByteBuffer u = uBuffer.duplicate();
        final ByteBuffer v = vBuffer.duplicate();
        final int chromaHeight = height / 2;
        final int chromaWidth = width / 2;
        for (int row = 0; row < chromaHeight; ++row) {
            for (int col = 0; col < chromaWidth; ++col) {
                out[offset++] = v.get(row * vRowStride + col * vPixelStride);
                out[offset++] = u.get(row * uRowStride + col * uPixelStride);
            }
        }
    }
}
