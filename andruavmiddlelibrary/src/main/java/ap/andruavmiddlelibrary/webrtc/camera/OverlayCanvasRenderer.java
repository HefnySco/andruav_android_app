package ap.andruavmiddlelibrary.webrtc.camera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

import java.util.List;

/**
 * Draws OverlayShapeStore shapes on a Canvas. One implementation serves
 * both frame paths: the GL composer uploads the produced Bitmap as a
 * texture, and the YUV path blends its pixels into the NV21 buffer
 * (Nv21OverlayBlender). Coordinates are normalized [0..1] in the drawn
 * frame, top-left origin - the same convention the tracker uses.
 */
public final class OverlayCanvasRenderer {

    private OverlayCanvasRenderer() {
    }

    public static void render(final List<OverlayShapeStore.Shape> shapes,
                              final Bitmap bitmap) {
        if (shapes == null || shapes.isEmpty()) return;
        final int width = bitmap.getWidth();
        final int height = bitmap.getHeight();
        final Canvas canvas = new Canvas(bitmap);
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (OverlayShapeStore.Shape shape : shapes) {
            if (shape == null) continue;
            paint.setColor(shape.argb);
            paint.setStrokeWidth(shape.thickness);
            paint.setStyle(shape.filled ? Paint.Style.FILL : Paint.Style.STROKE);
            final float x1 = (float) (shape.x1 * width);
            final float y1 = (float) (shape.y1 * height);
            final float x2 = (float) (shape.x2 * width);
            final float y2 = (float) (shape.y2 * height);
            switch (shape.type) {
                case "rect":
                    canvas.drawRect(x1, y1, x2, y2, paint);
                    break;
                case "line":
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawLine(x1, y1, x2, y2, paint);
                    break;
                case "circle":
                    canvas.drawCircle(x1, y1, (float) (shape.radius * height), paint);
                    break;
                case "crosshair": {
                    paint.setStyle(Paint.Style.STROKE);
                    final float arm = (float) (shape.radius * height);
                    canvas.drawLine(x1 - arm, y1, x1 + arm, y1, paint);
                    canvas.drawLine(x1, y1 - arm, x1, y1 + arm, paint);
                    break;
                }
                case "text": {
                    final float textSize = (float) (shape.textHeight * height);
                    if (textSize <= 0) break;
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTextSize(textSize);
                    canvas.drawText(shape.text, x1, y1 + textSize, paint);
                    break;
                }
                default:
                    break;
            }
        }
    }
}
