package ap.andruav_ap.denative.providers.phone;

import android.content.Context;
import android.util.DisplayMetrics;

import org.json.JSONException;
import org.json.JSONObject;

import ap.andruav_ap.activities.drone.FlashActivity;

/**
 * The real {@link MarkerDriver}: reads the panel's display metrics,
 * picks the largest marker that fits (or the largest under a requested
 * {@code size_mm}), and brings up {@link FlashActivity} in marker mode.
 *
 * The reported {@code size_mm} is the physical edge of the drawn marker
 * (data + black border), derived from {@code xdpi} - the number the
 * de_precland screen-target layout is built from. {@code xdpi} falls
 * back to {@code densityDpi} when a panel reports 0.
 */
public final class ScreenMarker implements MarkerDriver {

    private final Context m_context;

    public ScreenMarker(final Context context) {
        this.m_context = context;
    }

    @Override
    public String show(final MarkerTags.Family family, final int id,
                       final Double sizeMm, final JSONObject result) {
        if (m_context == null) {
            return "no app context";
        }
        final DisplayMetrics metrics = m_context.getResources().getDisplayMetrics();
        final double dpi = metrics.xdpi > 0 ? metrics.xdpi : metrics.densityDpi;
        final int screenMinPx = Math.min(metrics.widthPixels, metrics.heightPixels);

        final int cellPx = MarkerTags.chooseCellPx(family, screenMinPx, sizeMm, dpi);
        if (cellPx <= 0) {
            return "marker does not fit the screen";
        }
        final int markerPx = MarkerTags.markerPx(family, cellPx);

        FlashActivity.requestMarker(m_context, family.name, id, cellPx);
        try {
            result.put("family", family.name)
                    .put("id", id)
                    .put("marker_px", markerPx)
                    .put("size_mm", MarkerTags.pxToMm(markerPx, dpi));
        } catch (JSONException e) {
            return "result: " + e;
        }
        return null;
    }

    @Override
    public String hide() {
        if (m_context == null) {
            return "no app context";
        }
        FlashActivity.stopMarker(m_context);
        return null;
    }
}
