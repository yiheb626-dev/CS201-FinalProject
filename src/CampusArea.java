import java.awt.Polygon;
import java.util.List;

/**
 * Describes a selectable area in the coordinate system of the cropped campus map.
 * Badge positions and polygon vertices are in pixels of the 2791 x 1446 source image.
 * The assigned IDs also appear in Areas.md and in saved reports, so keep them stable.
 */
record CampusArea(int id, String name, int labelX, int labelY, Polygon outline) {
    // Vertices follow the annotated reference. Adjacent regions share vertices along their seams.
    // The outer contours follow campus roads or the marker fill, leaving the surrounding land unassigned.
    static final List<CampusArea> ALL = List.of(
            area(1, "Conference Center", 481, 745,
                    312,582, 627,582, 708,922, 844,922, 844,1030, 610,1030, 610,1404,
                    549,1400, 500,1369, 438,1279, 364,1123, 303,960, 230,792, 228,686),
            area(2, "Water Pavilion", 820, 640,
                    256,486, 1008,486, 858,628, 1044,1030, 844,1030, 844,922, 708,922,
                    627,582, 312,582),
            area(3, "Residence Halls NW", 590, 264,
                    256,486, 221,417, 218,374, 235,329, 277,288, 345,247,
                    535,181, 714,153, 858,132, 1018,289, 1018,478, 1008,486),
            area(4, "Innovation Building", 915, 1081,
                    610,1030, 844,1030, 1044,1030, 1256,1030, 1256,1349,
                    1062,1353, 831,1361, 715,1394, 610,1404),
            area(5, "Academic Building", 1115, 693,
                    1008,486, 1018,486, 1254,486, 1254,958, 1256,1030, 1044,1030, 858,628),
            area(6, "Graduate Student Center", 1370, 442,
                    1018,289, 1520,289, 1520,349, 1520,470, 1520,580, 1518,775, 1518,958,
                    1254,958, 1254,486, 1018,486, 1018,478),
            area(7, "Service Buildings", 1265, 166,
                    858,132, 1043,103, 1296,62, 1520,39, 1520,221, 1520,289, 1018,289),
            area(8, "WDR", 1381, 1249,
                    1254,958, 1518,958, 1518,1031, 1518,1327, 1256,1349, 1256,1030),
            area(9, "Duke Kunshan Square", 1923, 1143,
                    1518,1031, 1817,1031, 1817,775, 2026,775, 2026,1031,
                    2190,1031, 2245,1327, 1980,1344, 1697,1352, 1518,1327),
            area(10, "Library", 1710, 970,
                    1518,775, 1798,775, 1817,775, 1817,1031, 1518,1031, 1518,958),
            area(11, "CCTW", 1658, 630,
                    1520,580, 1798,580, 1798,775, 1518,775),
            area(12, "Residence Hall E", 1756, 534,
                    1520,470, 1866,470, 1866,580, 1798,580, 1520,580),
            area(13, "Residence Hall F", 1720, 388,
                    1520,349, 1866,349, 1866,459, 1866,470, 1520,470),
            area(14, "Residence Hall G", 1718, 262,
                    1520,221, 1866,221, 1866,315, 1866,349, 1520,349),
            area(15, "Residence Hall H", 1750, 154,
                    1520,39, 1690,33, 1866,33, 1866,185, 1866,221, 1520,221),
            area(16, "Residence Hall D", 2024, 110,
                    1866,33, 2047,32, 2168,38, 2168,185, 1866,185),
            area(17, "Residence Hall C", 2074, 269,
                    1866,185, 2168,185, 2168,200, 2237,200, 2237,315, 1866,315, 1866,221),
            area(18, "Residence Hall B", 2074, 409,
                    1866,315, 2237,315, 2237,459, 2168,459, 1866,459, 1866,349),
            area(19, "Residence Hall A", 2054, 498,
                    1866,459, 2168,459, 2168,580, 2059,580, 1866,580, 1866,470),
            area(20, "CCTE", 1946, 630,
                    1798,580, 1866,580, 2059,580, 2059,775, 2026,775, 1817,775, 1798,775),
            area(21, "Administration Building", 2146, 970,
                    2026,775, 2059,775, 2188,775, 2190,1031, 2026,1031),
            area(22, "Soccer & Tennis Field", 2395, 411,
                    2168,38, 2362,34, 2608,35, 2608,580, 2168,580, 2168,459,
                    2237,459, 2237,315, 2237,200, 2168,200, 2168,185),
            area(23, "Sports Complex", 2378, 665,
                    2059,580, 2168,580, 2608,580, 2608,775, 2188,775, 2059,775),
            area(24, "Employee Courtyards", 2440, 1038,
                    2188,775, 2608,775, 2608,1287, 2380,1287, 2245,1327, 2190,1031)
    );

    static CampusArea byId(int id) {
        // The catalog is ordered by the consecutive, one-based IDs stored in each report.
        return ALL.get(id - 1);
    }

    static CampusArea at(double x, double y) {
        // With 24 fixed regions, a linear scan is small. Uncovered map space has no area.
        for (CampusArea area : ALL) {
            if (area.outline.contains(x, y)) return area;
        }
        return null;
    }

    private static CampusArea area(int id, String name, int labelX, int labelY, int... coordinates) {
        Polygon outline = new Polygon();
        for (int i = 0; i < coordinates.length; i += 2) {
            outline.addPoint(coordinates[i], coordinates[i + 1]);
        }
        return new CampusArea(id, name, labelX, labelY, outline);
    }

    @Override public String toString() { return id + "  " + name; }
}
