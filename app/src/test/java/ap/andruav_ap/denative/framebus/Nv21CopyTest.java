package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.ByteBuffer;

import ap.andruavmiddlelibrary.webrtc.camera.Nv21Copy;

/**
 * NV21 packing from YUV_420_888 planes (AN-0197): contiguous, padded
 * row strides and semi-planar (pixelStride 2) chroma all produce the
 * same packed NV21.
 */
public class Nv21CopyTest {

    private static final int W = 8;
    private static final int H = 4;

    private static byte[] plane(final int start, final int step, final int len) {
        final byte[] data = new byte[len];
        for (int i = 0; i < len; ++i) {
            data[i] = (byte) (start + i * step);
        }
        return data;
    }

    /** Expected NV21 for the given plane content. */
    private static byte[] expected(final byte[] y, final byte[] u, final byte[] v,
                                   final int w, final int h) {
        final byte[] out = new byte[Nv21Copy.nv21Length(w, h)];
        System.arraycopy(y, 0, out, 0, w * h);
        int offset = w * h;
        for (int i = 0; i < w * h / 4; ++i) {
            out[offset++] = v[i];
            out[offset++] = u[i];
        }
        return out;
    }

    @Test
    public void nv21LengthIsThreeHalves() {
        assertEquals(8 * 4 * 3 / 2, Nv21Copy.nv21Length(8, 4));
    }

    @Test
    public void contiguousPlanesPackInOrder() {
        final byte[] y = plane(0, 1, W * H);
        final byte[] u = plane(100, 1, W * H / 4);
        final byte[] v = plane(200, 1, W * H / 4);
        final byte[] out = new byte[Nv21Copy.nv21Length(W, H)];

        Nv21Copy.copy(ByteBuffer.wrap(y), W, 1,
                ByteBuffer.wrap(u), W / 2, 1,
                ByteBuffer.wrap(v), W / 2, 1,
                W, H, out);

        assertArrayEquals(expected(y, u, v, W, H), out);
    }

    @Test
    public void paddedRowStrideSkipsPadding() {
        final int rowStride = W + 4;
        final int chromaRowStride = W / 2 + 3;
        final byte[] yPadded = new byte[rowStride * H];
        final byte[] uPadded = new byte[chromaRowStride * H / 2];
        final byte[] vPadded = new byte[chromaRowStride * H / 2];
        final byte[] y = new byte[W * H];
        final byte[] u = new byte[W * H / 4];
        final byte[] v = new byte[W * H / 4];
        for (int row = 0; row < H; ++row) {
            for (int col = 0; col < W; ++col) {
                y[row * W + col] = (byte) (row * W + col);
                yPadded[row * rowStride + col] = y[row * W + col];
            }
        }
        for (int row = 0; row < H / 2; ++row) {
            for (int col = 0; col < W / 2; ++col) {
                u[row * W / 2 + col] = (byte) (100 + row * W / 2 + col);
                v[row * W / 2 + col] = (byte) (200 + row * W / 2 + col);
                uPadded[row * chromaRowStride + col] = u[row * W / 2 + col];
                vPadded[row * chromaRowStride + col] = v[row * W / 2 + col];
            }
        }
        final byte[] out = new byte[Nv21Copy.nv21Length(W, H)];

        Nv21Copy.copy(ByteBuffer.wrap(yPadded), rowStride, 1,
                ByteBuffer.wrap(uPadded), chromaRowStride, 1,
                ByteBuffer.wrap(vPadded), chromaRowStride, 1,
                W, H, out);

        assertArrayEquals(expected(y, u, v, W, H), out);
    }

    @Test
    public void semiPlanarChromaWithPixelStride2() {
        // Common ImageReader layout: one VU buffer, V at even offsets
        // and U at odd - the U plane is the same buffer shifted by one
        // byte with pixelStride 2.
        final byte[] y = plane(0, 1, W * H);
        final byte[] u = new byte[W * H / 4];
        final byte[] v = new byte[W * H / 4];
        final byte[] vu = new byte[W * H / 2 + 1];
        for (int i = 0; i < W * H / 4; ++i) {
            v[i] = (byte) (200 + i);
            u[i] = (byte) (100 + i);
            vu[i * 2] = v[i];
            vu[i * 2 + 1] = u[i];
        }
        final ByteBuffer vuBuffer = ByteBuffer.wrap(vu);
        final ByteBuffer vBuffer = vuBuffer.duplicate();
        final ByteBuffer uBuffer = vuBuffer.duplicate();
        uBuffer.position(1);
        final ByteBuffer uView = uBuffer.slice();
        final byte[] out = new byte[Nv21Copy.nv21Length(W, H)];

        Nv21Copy.copy(ByteBuffer.wrap(y), W, 1,
                uView, W, 2,
                vBuffer, W, 2,
                W, H, out);

        assertArrayEquals(expected(y, u, v, W, H), out);
    }

    @Test
    public void pixelStridedLuma() {
        // Rare but legal: pixelStride 2 on the Y plane.
        final int rowStride = W * 2;
        final byte[] yWide = new byte[rowStride * H];
        final byte[] y = new byte[W * H];
        for (int row = 0; row < H; ++row) {
            for (int col = 0; col < W; ++col) {
                y[row * W + col] = (byte) (row * W + col);
                yWide[row * rowStride + col * 2] = y[row * W + col];
            }
        }
        final byte[] u = plane(100, 1, W * H / 4);
        final byte[] v = plane(200, 1, W * H / 4);
        final byte[] out = new byte[Nv21Copy.nv21Length(W, H)];

        Nv21Copy.copy(ByteBuffer.wrap(yWide), rowStride, 2,
                ByteBuffer.wrap(u), W / 2, 1,
                ByteBuffer.wrap(v), W / 2, 1,
                W, H, out);

        assertArrayEquals(expected(y, u, v, W, H), out);
    }
}
