package ap.andruav_ap.denative.providers.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link MarkerTags} geometry and the generated {@link TagTables}
 * expansion (AN-0208). The bit-matrix anchor is tag36h11 id 3, matched
 * cell-for-cell against {@code cv2.aruco.generateImageMarker} output.
 */
public class MarkerTagsTest {

    /** cv2.aruco DICT_APRILTAG_36H11 id 3 at 8 cells/side ('#' = black). */
    private static final String[] TAG36H11_ID3 = {
            "########",
            "####..##",
            "##.##..#",
            "#.##.#.#",
            "#...##.#",
            "#...####",
            "#.##...#",
            "########",
    };

    @Test
    public void familiesResolveCaseInsensitive() {
        assertNotNull(MarkerTags.find("tag36h11"));
        assertNotNull(MarkerTags.find("TAG36H11"));
        assertNotNull(MarkerTags.find("dict_4x4_50"));
        assertNotNull(MarkerTags.find("DICT_5X5_100"));
        assertNull(MarkerTags.find("warp9"));
        assertNull(MarkerTags.find(null));
        assertTrue(MarkerTags.names().contains("tag36h11"));
    }

    @Test
    public void familyGeometryIsDataPlusBorder() {
        assertEquals(8, MarkerTags.find("tag36h11").cells());
        assertEquals(6, MarkerTags.find("DICT_4X4_50").cells());
        assertEquals(7, MarkerTags.find("DICT_5X5_100").cells());
        assertTrue(MarkerTags.find("tag36h11").count() > 0);
        assertEquals(50, MarkerTags.find("DICT_4X4_50").count());
        assertEquals(100, MarkerTags.find("DICT_5X5_100").count());
    }

    @Test
    public void tag36h11Id3MatchesOpenCv() {
        final MarkerTags.Family family = MarkerTags.find("tag36h11");
        final boolean[] cells = MarkerTags.cells(family, 3);
        assertEquals(64, cells.length);
        for (int r = 0; r < 8; ++r) {
            for (int c = 0; c < 8; ++c) {
                assertEquals("cell " + r + "," + c,
                        TAG36H11_ID3[r].charAt(c) == '#', cells[r * 8 + c]);
            }
        }
    }

    @Test
    public void borderRingIsAlwaysBlack() {
        final MarkerTags.Family family = MarkerTags.find("DICT_4X4_50");
        final boolean[] cells = MarkerTags.cells(family, 0);
        final int n = family.cells();
        for (int i = 0; i < n; ++i) {
            assertTrue(cells[i]);                    // top row
            assertTrue(cells[(n - 1) * n + i]);      // bottom row
            assertTrue(cells[i * n]);                // left column
            assertTrue(cells[i * n + n - 1]);        // right column
        }
    }

    @Test
    public void chooseCellPxFitsScreenQuietZoneAndSize() {
        final MarkerTags.Family family = MarkerTags.find("tag36h11");   // 8 cells

        // the screen fit reserves one quiet cell on each side:
        // footprint = (8 + 2) * cellPx <= 720 -> 72
        assertEquals(72, MarkerTags.chooseCellPx(family, 720, null, 0));
        // one px short of fitting drops a whole cell
        assertEquals(71, MarkerTags.chooseCellPx(family, 719, null, 0));
        // a zero side fits nothing
        assertEquals(0, MarkerTags.chooseCellPx(family, 0, null, 0));

        // 100 mm at ~640 dpi = 2519 px of marker edge; capped by the screen
        final double dpi = 640;
        final double px100mm = 100.0 / 25.4 * dpi;                     // 2519.7
        final int cellFor100mm = (int) (px100mm / 8);                  // 314
        assertEquals(cellFor100mm, MarkerTags.chooseCellPx(family, 4000, 100.0, dpi));
        // a screen smaller than the request wins
        assertEquals(40, MarkerTags.chooseCellPx(family, 400, 100.0, dpi));
    }

    @Test
    public void markerSizeMmComesFromDisplayMetrics() {
        // AN-0208: the reported size_mm follows the display metrics:
        // a 1080x2400 panel at xdpi 400 draws tag36h11 as large as the
        // quiet-zone fit allows and reports its edge in mm.
        final MarkerTags.Family family = MarkerTags.find("tag36h11");
        final int cellPx = MarkerTags.chooseCellPx(family, 1080, null, 400);
        final int markerPx = MarkerTags.markerPx(family, cellPx);
        final double sizeMm = MarkerTags.pxToMm(markerPx, 400);
        assertEquals(108, cellPx);            // 1080 / 10
        assertEquals(864, markerPx);
        assertEquals(54.86, sizeMm, 0.01);    // 864 px / 400 dpi * 25.4
    }

    @Test
    public void pxMmConversionUsesPhysicalDpi() {
        assertEquals(25.4, MarkerTags.pxToMm(300, 300), 0.0001);
        assertEquals(101.6, MarkerTags.pxToMm(640, 160), 0.0001);
        assertEquals(640, MarkerTags.markerPx(MarkerTags.find("tag36h11"), 80));
    }
}
