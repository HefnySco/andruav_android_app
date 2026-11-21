package ap.andruav_ap.denative.providers.phone;

import org.json.JSONObject;

/**
 * The screen landing-target surface behind {@code phone.show_marker} /
 * {@code phone.hide_marker} (AN-0208). The real impl
 * ({@link ScreenMarker}) launches the marker mode of the full-screen
 * activity; tests inject a fake.
 */
public interface MarkerDriver {

    /**
     * Show the marker. On success {@code result} carries
     * {@code {family, id, size_mm, marker_px}} for the invoke reply.
     * @return null on success, an error text otherwise.
     */
    String show(MarkerTags.Family family, int id, Double sizeMm, JSONObject result);

    /**
     * Hide the marker (no-op when none is shown).
     * @return null on success, an error text otherwise.
     */
    String hide();
}
