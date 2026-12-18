package ap.andruavmiddlelibrary.webrtc.camera;

/**
 * Lock-zoom controller (AN-0205): turns de_tracker's target box into a
 * steered SCALER_CROP_REGION that keeps the locked object near the frame
 * centre at a reasonable size. Pure JVM so the steering runs under plain
 * JUnit - the caller wraps the returned ints in an android.graphics.Rect.
 *
 * Boxes arrive normalized in the frame the tracker reads (the frame-bus
 * image, top-left origin, [0..1]); the controller maps them onto the
 * sensor active array, assuming both describe the same orientation.
 *
 * Behaviour:
 *  - the first box of a lock snaps the crop to the target; later boxes
 *    steer it at TRACK_SLEW so the stream does not jump around;
 *  - a box still inside the centre deadband does not move the crop, and a
 *    size change under the threshold does not resize it - the crop does
 *    not hunt on tracker jitter;
 *  - no box for TARGET_TIMEOUT_MS, or an explicit onTargetLost(), starts
 *    the restore: the crop slews back to the full frame at RESTORE_SLEW,
 *    which lands well inside one second;
 *  - the crop always keeps the stream aspect, stays inside the active
 *    array, and never shrinks below 1/zoomMax.
 */
public final class LockZoomController {

    /** The crop keeps this margin around the box - the object fills ~45%. */
    private static final float BOX_MARGIN = 2.2f;
    /** Recenter only when the box centre leaves this fraction of the crop. */
    private static final float CENTER_DEADBAND = 0.15f;
    /** Resize only when the wanted size differs by more than this fraction. */
    private static final float SIZE_DEADBAND = 0.12f;
    /** Frame fraction per second the crop may move while tracking. */
    private static final float TRACK_SLEW = 0.8f;
    /** Frame fraction per second the crop moves back to the full frame. */
    private static final float RESTORE_SLEW = 2.0f;
    /** Frame fraction per second a smooth engage zooms in (AN-0261). */
    private static final float ENGAGE_SLEW = 1.5f;
    /** No box for this long counts as a lost track. Above the ~1 s
     *  frame-bus gap an FPV open/close costs (the camera changes owners
     *  and de_tracker holds its lock through it), so the crop does not
     *  restore mid-transition and re-zoom after (DE-0279). */
    private static final long TARGET_TIMEOUT_MS = 2500;
    /** Smoothing on incoming boxes - trackers still jitter a little. */
    private static final float BOX_EMA_ALPHA = 0.4f;
    /** A residual smaller than this snaps to the wanted crop. */
    private static final float SNAP = 0.002f;
    /** The crop counts as the full frame once its width is this fraction. */
    private static final float FULL_EPS = 0.995f;
    /** One tick applies at most this much time - a stalled caller must not jump. */
    private static final long MAX_DT_MS = 250;

    // Sensor frame the normalized coordinates map onto -
    // SENSOR_INFO_ACTIVE_ARRAY_SIZE, which need not start at (0,0).
    private int frameLeft;
    private int frameTop;
    private int frameWidth = 1;
    private int frameHeight = 1;
    // The stream output aspect - the crop keeps it or the picture is squeezed.
    private float outputAspect = 1.0f;
    // SCALER_AVAILABLE_MAX_DIGITAL_ZOOM - limits how small the crop gets.
    private float zoomMax = 1.0f;

    private boolean locked;
    private boolean haveBox;
    // AN-0261: a fresh lock zooms in from the current crop instead of
    // jumping; engaging holds until the crop first reaches the box.
    private boolean smoothEngage;
    private boolean engaging;
    private long lastTargetMs;
    private float boxX, boxY, boxW, boxH;
    private float cropCx = 0.5f, cropCy = 0.5f, cropW = 1.0f, cropH = 1.0f;
    private long lastTickMs = -1;

    /**
     * Sets the frame the boxes map onto, once per session: a camera switch
     * re-maps the applied (normalized) crop onto the new active array.
     */
    public void setFrame(final int left, final int top, final int width, final int height,
                         final float maxZoom, final float aspect) {
        frameLeft = left;
        frameTop = top;
        if (width > 0) frameWidth = width;
        if (height > 0) frameHeight = height;
        zoomMax = maxZoom > 1.0f ? maxZoom : 1.0f;
        outputAspect = aspect > 0.0f ? aspect : 1.0f;
    }

    /** True: a fresh lock zooms in at ENGAGE_SLEW instead of snapping to the box. */
    public void setSmoothEngage(final boolean smooth) {
        smoothEngage = smooth;
    }

    /**
     * A target box for the held lock: x/y/w/h normalized 0..1, top-left
     * origin, in the frame the tracker reads.
     */
    public void onTargetBox(final float x, final float y, final float w, final float h,
                            final long nowMs) {
        // Clamp into the frame; a degenerate box is dropped.
        final float bx = clamp01(x);
        final float by = clamp01(y);
        float bw = clamp01(w);
        float bh = clamp01(h);
        if (bx + bw > 1.0f) bw = 1.0f - bx;
        if (by + bh > 1.0f) bh = 1.0f - by;
        if (bw <= 0.0f || bh <= 0.0f) {
            return;
        }
        if (!haveBox) {
            boxX = bx;
            boxY = by;
            boxW = bw;
            boxH = bh;
            haveBox = true;
        } else {
            boxX += BOX_EMA_ALPHA * (bx - boxX);
            boxY += BOX_EMA_ALPHA * (by - boxY);
            boxW += BOX_EMA_ALPHA * (bw - boxW);
            boxH += BOX_EMA_ALPHA * (bh - boxH);
        }
        // A fresh lock jumps to the target; steering is rate-limited from there.
        if (!locked) {
            if (smoothEngage) {
                engaging = true;
            } else {
                snapToDesired();
            }
        }
        locked = true;
        lastTargetMs = nowMs;
    }

    /** The lock is released or the track is lost: the crop returns to the full frame. */
    public void onTargetLost() {
        locked = false;
        haveBox = false;
        engaging = false;
    }

    /** True while the applied crop is smaller than the full frame. */
    public boolean zoomed() {
        return cropW < FULL_EPS || cropH < FULL_EPS;
    }

    /**
     * Advances the controller and returns the crop to apply as
     * {left, top, right, bottom} in active-array pixels. When nothing is
     * locked the rect covers the whole frame - {@link #zoomed()} says
     * whether lock zoom is engaged.
     */
    public int[] tick(final long nowMs) {
        if (locked && nowMs - lastTargetMs > TARGET_TIMEOUT_MS) {
            onTargetLost();
        }
        final long dtMs = lastTickMs < 0 ? 0 : Math.min(nowMs - lastTickMs, MAX_DT_MS);
        lastTickMs = nowMs;

        float desiredCx = 0.5f, desiredCy = 0.5f, desiredW = 1.0f, desiredH = 1.0f;
        if (locked && haveBox) {
            final float[] desired = desiredCrop();
            desiredCx = desired[0];
            desiredCy = desired[1];
            desiredW = desired[2];
            desiredH = desired[3];
            // Deadband: a box still near the crop centre does not move it,
            // and a size change under the threshold does not resize it.
            final float boxCx = boxX + boxW / 2f;
            final float boxCy = boxY + boxH / 2f;
            if (Math.abs(boxCx - cropCx) <= CENTER_DEADBAND * cropW
                    && Math.abs(boxCy - cropCy) <= CENTER_DEADBAND * cropH) {
                desiredCx = cropCx;
                desiredCy = cropCy;
            }
            if (Math.abs(desiredW - cropW) <= SIZE_DEADBAND * cropW) {
                desiredW = cropW;
                desiredH = cropH;
            }
        }

        final float rate = !locked ? RESTORE_SLEW : (engaging ? ENGAGE_SLEW : TRACK_SLEW);
        final float step = rate * dtMs / 1000.0f;
        cropCx = move(cropCx, desiredCx, step);
        cropCy = move(cropCy, desiredCy, step);
        cropW = move(cropW, desiredW, step);
        cropH = move(cropH, desiredH, step);
        if (Math.abs(cropCx - desiredCx) < SNAP && Math.abs(cropCy - desiredCy) < SNAP
                && Math.abs(cropW - desiredW) < SNAP && Math.abs(cropH - desiredH) < SNAP) {
            cropCx = desiredCx;
            cropCy = desiredCy;
            cropW = desiredW;
            cropH = desiredH;
            engaging = false;
        }

        return new int[] {
                frameLeft + Math.round((cropCx - cropW / 2f) * frameWidth),
                frameTop + Math.round((cropCy - cropH / 2f) * frameHeight),
                frameLeft + Math.round((cropCx + cropW / 2f) * frameWidth),
                frameTop + Math.round((cropCy + cropH / 2f) * frameHeight),
        };
    }

    /** The crop the box wants: centred on it, ~BOX_MARGIN larger, frame-clamped. */
    private float[] desiredCrop() {
        final float boxWidthPx = boxW * frameWidth;
        final float boxHeightPx = boxH * frameHeight;
        float cropWidthPx = BOX_MARGIN * Math.max(boxWidthPx, boxHeightPx * outputAspect);
        final float minCropWidth = frameWidth / zoomMax;
        if (cropWidthPx < minCropWidth) cropWidthPx = minCropWidth;
        if (cropWidthPx > frameWidth) cropWidthPx = frameWidth;
        float cropHeightPx = cropWidthPx / outputAspect;
        if (cropHeightPx > frameHeight) {
            cropHeightPx = frameHeight;
            cropWidthPx = cropHeightPx * outputAspect;
        }
        final float w = cropWidthPx / frameWidth;
        final float h = cropHeightPx / frameHeight;
        final float boxCx = boxX + boxW / 2f;
        final float boxCy = boxY + boxH / 2f;
        // Centre on the box but keep the whole crop inside the frame - an
        // object against the edge shifts the crop only as far as it goes.
        final float cx = clamp(boxCx, w / 2f, 1.0f - w / 2f);
        final float cy = clamp(boxCy, h / 2f, 1.0f - h / 2f);
        return new float[] {cx, cy, w, h};
    }

    /** Jump the applied crop straight to the box's wanted crop (lock acquire). */
    private void snapToDesired() {
        final float[] desired = desiredCrop();
        cropCx = desired[0];
        cropCy = desired[1];
        cropW = desired[2];
        cropH = desired[3];
    }

    private static float move(final float from, final float to, final float step) {
        final float delta = to - from;
        if (Math.abs(delta) <= step) {
            return to;
        }
        return from + Math.signum(delta) * step;
    }

    private static float clamp01(final float v) {
        return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v);
    }

    private static float clamp(final float v, final float lo, final float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
