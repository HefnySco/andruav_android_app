package ap.andruav_ap.denative.providers.phone;

/**
 * Screen landing-target marker support (AN-0208): the tag families the
 * {@code phone.show_marker} action can draw, their cell expansion
 * (data grid + 1-cell black border) and the display-metrics math the
 * reported physical size needs.
 *
 * Pure Java - no android classes - so the geometry is unit-testable.
 * The bit tables live in {@link TagTables} (generated from the OpenCV
 * predefined dictionaries).
 */
public final class MarkerTags {

    /** Millimetres per inch - px -> mm needs the physical dpi. */
    private static final double MM_PER_INCH = 25.4;

    /** Black border cells drawn around the data grid (detector quiet zone). */
    public static final int BORDER_CELLS = 1;

    /**
     * White cells kept empty around the drawn marker - AprilTag/ArUco
     * detectors need this quiet zone before they even look at the tag,
     * so a marker that fills the screen edge-to-edge never resolves.
     */
    public static final int QUIET_CELLS = 1;

    /** One supported family: name, data grid size and the packed codes. */
    public static final class Family {
        public final String name;
        /** Data grid cells per side (tag36h11: 6, DICT_5X5: 5, DICT_4X4: 4). */
        public final int dataCells;
        /** One code per id: dataCells*dataCells bits packed row-major, MSB first. */
        private final long[] codes;

        private Family(final String name, final int dataCells, final long[] codes) {
            this.name = name;
            this.dataCells = dataCells;
            this.codes = codes;
        }

        /** Cell count per side of the drawn marker (data + border). */
        public int cells() {
            return dataCells + 2 * BORDER_CELLS;
        }

        /** Marker ids this family knows (id is a valid array index). */
        public int count() {
            return codes.length;
        }

        long code(final int id) {
            return codes[id];
        }
    }

    private static final Family TAG36H11 = new Family("tag36h11", 6, TagTables.TAG36H11);
    private static final Family ARUCO_4X4_50 = new Family("DICT_4X4_50", 4, toLong(TagTables.DICT_4X4_50));
    private static final Family ARUCO_5X5_100 = new Family("DICT_5X5_100", 5, toLong(TagTables.DICT_5X5_100));

    private static final Family[] FAMILIES = {TAG36H11, ARUCO_4X4_50, ARUCO_5X5_100};

    private MarkerTags() {
    }

    /** Family lookup; the name compare is case-insensitive. */
    public static Family find(final String name) {
        if (name == null) return null;
        for (final Family family : FAMILIES) {
            if (family.name.equalsIgnoreCase(name)) return family;
        }
        return null;
    }

    /** Comma list of the known family names, for error text. */
    public static String names() {
        final StringBuilder out = new StringBuilder();
        for (final Family family : FAMILIES) {
            if (out.length() > 0) out.append(", ");
            out.append(family.name);
        }
        return out.toString();
    }

    /**
     * The drawn marker as a flat {@code cells()*cells()} row-major
     * matrix: true = black cell. The outer border ring is black; the
     * data cells carry the packed code (1 bit = white).
     */
    public static boolean[] cells(final Family family, final int id) {
        final int cells = family.cells();
        final boolean[] out = new boolean[cells * cells];
        final int n = family.dataCells;
        final long code = family.code(id);
        for (int r = 0; r < cells; ++r) {
            for (int c = 0; c < cells; ++c) {
                if (r < BORDER_CELLS || r >= cells - BORDER_CELLS
                        || c < BORDER_CELLS || c >= cells - BORDER_CELLS) {
                    out[r * cells + c] = true;      // black border ring
                } else {
                    final int bit = (r - BORDER_CELLS) * n + (c - BORDER_CELLS);
                    final int shift = n * n - 1 - bit;
                    out[r * cells + c] = ((code >> shift) & 1L) == 0L;
                }
            }
        }
        return out;
    }

    /** px measured on the panel -> physical millimetres at {@code dpi}. */
    public static double pxToMm(final double px, final double dpi) {
        return px / dpi * MM_PER_INCH;
    }

    /**
     * The cell size in px for the marker: the largest integer cell whose
     * footprint - marker plus the {@link #QUIET_CELLS} white ring - fits
     * {@code maxMarkerPx} (normally the screen's smaller side), capped
     * so the drawn marker edge stays under {@code requestedMm} when
     * given.
     * @return 0 when even a 1-px cell does not fit.
     */
    public static int chooseCellPx(final Family family, final int maxMarkerPx,
                                   final Double requestedMm, final double dpi) {
        final int cells = family.cells();
        int cellPx = maxMarkerPx / (cells + 2 * QUIET_CELLS);
        if (requestedMm != null) {
            final double requestedPx = requestedMm / MM_PER_INCH * dpi;
            cellPx = Math.min(cellPx, (int) (requestedPx / cells));
        }
        return Math.max(cellPx, 0);
    }

    /** The drawn marker edge in px for a chosen cell size. */
    public static int markerPx(final Family family, final int cellPx) {
        return family.cells() * cellPx;
    }

    private static long[] toLong(final int[] in) {
        final long[] out = new long[in.length];
        for (int i = 0; i < in.length; ++i) {
            out[i] = in[i] & 0xFFFFFFFFL;
        }
        return out;
    }
}
