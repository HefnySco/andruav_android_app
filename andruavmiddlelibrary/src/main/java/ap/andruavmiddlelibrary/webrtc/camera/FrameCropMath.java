package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * AN-0261: maps the lock-zoom crop (sensor active-array pixels, as
 * {@link LockZoomController} steers it) onto a stream frame buffer. Pure
 * JVM so it runs under plain JUnit.
 *
 * The stream shows the centred part of the active array that has the
 * stream aspect (the HAL fits each output that way), so the crop is
 * measured against that region. The result keeps the region aspect,
 * stays inside the buffer, and has even edges for the YUV converters.
 */
public final class FrameCropMath {

    /** A crop at least this wide (fraction of the frame) counts as no crop. */
    static final float FULL_EPS = 0.995f;

    private FrameCropMath() {
    }

    /**
     * @return {x, y, width, height} in buffer pixels, or null when the crop
     *         covers the whole frame or the input is unusable. mirrorX
     *         flips the crop for a mirrored (front camera) buffer.
     */
    public static int[] bufferCrop(final int arrayLeft, final int arrayTop,
                                   final int arrayWidth, final int arrayHeight,
                                   final int left, final int top, final int right, final int bottom,
                                   final int bufferWidth, final int bufferHeight,
                                   final boolean mirrorX) {
        if (arrayWidth <= 0 || arrayHeight <= 0 || bufferWidth <= 0 || bufferHeight <= 0
                || right <= left || bottom <= top) {
            return null;
        }
        // the part of the active array the stream shows
        final float streamAspect = bufferWidth / (float) bufferHeight;
        final float regionWidth;
        final float regionHeight;
        if (arrayWidth / (float) arrayHeight > streamAspect) {
            regionHeight = arrayHeight;
            regionWidth = arrayHeight * streamAspect;
        } else {
            regionWidth = arrayWidth;
            regionHeight = arrayWidth / streamAspect;
        }
        final float regionX = arrayLeft + (arrayWidth - regionWidth) / 2f;
        final float regionY = arrayTop + (arrayHeight - regionHeight) / 2f;

        float w = (right - left) / regionWidth;
        float h = (bottom - top) / regionHeight;
        // a crop that holds the whole region is no crop
        if (w >= FULL_EPS && h >= FULL_EPS) {
            return null;
        }
        // a crop larger than the region on one side keeps its shape and fits inside
        final float over = Math.max(w, h);
        if (over > 1f) {
            w /= over;
            h /= over;
        }
        float x = ((left + right) / 2f - regionX) / regionWidth - w / 2f;
        float y = ((top + bottom) / 2f - regionY) / regionHeight - h / 2f;
        x = clamp(x, 0f, 1f - w);
        y = clamp(y, 0f, 1f - h);
        if (mirrorX) {
            x = 1f - x - w;
        }

        int cw = even(Math.round(w * bufferWidth));
        int ch = even(Math.round(h * bufferHeight));
        if (cw < 2) cw = 2;
        if (ch < 2) ch = 2;
        if (cw > bufferWidth) cw = bufferWidth & ~1;
        if (ch > bufferHeight) ch = bufferHeight & ~1;
        int cx = even(Math.round(x * bufferWidth));
        int cy = even(Math.round(y * bufferHeight));
        if (cx + cw > bufferWidth) cx = (bufferWidth - cw) & ~1;
        if (cy + ch > bufferHeight) cy = (bufferHeight - ch) & ~1;
        if (cx < 0) cx = 0;
        if (cy < 0) cy = 0;
        return new int[] {cx, cy, cw, ch};
    }

    private static int even(final int v) {
        return v & ~1;
    }

    private static float clamp(final float v, final float lo, final float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
