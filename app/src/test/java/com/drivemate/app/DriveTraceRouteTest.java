package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The route snapshot in the drive trace (test overhaul phase 7): what a replay needs to rebuild the route. */
public class DriveTraceRouteTest {
    private static final double LAT0 = 53.4, LON0 = -2.2, M_PER_DEG = 111195.0;

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @After public void tearDown() { DriveTrace.end(); }

    private static List<String> lines(File f) throws Exception {
        return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
    }

    private static List<String> rows(List<String> all, String kind) {
        List<String> out = new ArrayList<>();
        for (String l : all) if (l.contains("," + kind + ",")) out.add(l);
        return out;
    }

    private static GeoMath.Point at(double eastM, double northM) {
        return new GeoMath.Point(LAT0 + northM / M_PER_DEG, LON0 + eastM / (M_PER_DEG * Math.cos(Math.toRadians(LAT0))));
    }

    /** A staircase of straight 5 m steps with a right-angle corner every {@code leg} points; returns the corner indices too. */
    private static List<GeoMath.Point> staircase(int points, int leg, List<Integer> corners) {
        List<GeoMath.Point> p = new ArrayList<>();
        double e = 0, n = 0;
        boolean east = true;
        for (int i = 0; i < points; i++) {
            p.add(at(e, n));
            if (i > 0 && i % leg == 0) {
                east = !east;
                if (corners != null) corners.add(i);
            }
            if (east) e += 5; else n += 5;
        }
        return p;
    }

    private static int detailIndex(String row) {
        return Integer.parseInt(row.substring(row.lastIndexOf(',') + 1).trim());
    }

    @Test public void doesNothingUnlessStarted() {
        assertFalse(DriveTrace.isActive());
        DriveTrace.route(staircase(10, 3, null), 50, new double[] {1}, new String[] {"a"}, new String[] {"b"});
        assertFalse(DriveTrace.isActive());
    }

    @Test public void aShortRouteIsWrittenInFullWithItsTurnsAndOnlyOnce() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        List<GeoMath.Point> route = staircase(8, 3, null);
        DriveTrace.route(route, 35, new double[] {15, 30}, new String[] {"TURN_LEFT", "ARRIVE"},
                new String[] {"Turn left, then keep going | now", "You have arrived"});
        DriveTrace.route(staircase(50, 3, null), 245, new double[] {1}, new String[] {"x"}, new String[] {"second call"});
        DriveTrace.fix(53.4, -2.2, 5, 9, 90, "MATCHED", true, 0, 0, "after the route");
        DriveTrace.end();
        List<String> l = lines(f);
        List<String> info = rows(l, "ROUTE_INFO");
        assertEquals(1, info.size());
        assertTrue(info.get(0), info.get(0).endsWith("points=8 | kept=8 | length_m=35 | instructions=2 | instructions_kept=2"));
        List<String> r = rows(l, "ROUTE");
        assertEquals(8, r.size());
        for (int i = 0; i < 8; i++) {
            assertEquals(i, detailIndex(r.get(i)));
            String[] c = r.get(i).split(",");
            assertEquals(String.format(java.util.Locale.ROOT, "%.6f", route.get(i).lat), c[2]);
            assertEquals(String.format(java.util.Locale.ROOT, "%.6f", route.get(i).lon), c[3]);
        }
        List<String> turns = rows(l, "ROUTE_INSTRUCTIONS");
        assertEquals(2, turns.size());
        assertTrue(turns.get(0), turns.get(0).contains(",ROUTE_INSTRUCTIONS,,,,,,,,15,,"));
        assertTrue(turns.get(0), turns.get(0).endsWith("\"instr=0 | TURN_LEFT | Turn left, then keep going / now\""));
        assertTrue(turns.get(1), turns.get(1).endsWith("instr=1 | ARRIVE | You have arrived"));
        assertFalse("a second snapshot in one trace is ignored", String.join("\n", l).contains("second call"));
        assertEquals("rows after the route still work", 1, rows(l, "FIX").size());
    }

    @Test public void aMissingRouteIsNotedAndNeverCrashes() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        DriveTrace.route(null, 0, null, null, null);
        DriveTrace.end();
        List<String> info = rows(lines(f), "ROUTE_INFO");
        assertEquals(1, info.size());
        assertTrue(info.get(0), info.get(0).endsWith("no route geometry"));
        assertEquals(0, rows(lines(f), "ROUTE").size());
    }

    @Test public void turnArraysMayBeNullOrShort() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        DriveTrace.route(staircase(4, 2, null), 0, new double[] {5, 10}, null, new String[] {"only one"});
        DriveTrace.end();
        List<String> turns = rows(lines(f), "ROUTE_INSTRUCTIONS");
        assertEquals(2, turns.size());
        assertTrue(turns.get(0), turns.get(0).endsWith("instr=0 |  | only one"));
        assertTrue(turns.get(1), turns.get(1).endsWith("instr=1 |  |")); // csv() trims the blank text
        assertTrue("length falls back to the measured length", rows(lines(f), "ROUTE_INFO").get(0).contains("length_m=15 |"));
    }

    @Test public void aLongRouteIsThinnedToTheBudgetKeepingEndsAndEveryCorner() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        List<Integer> corners = new ArrayList<>();
        List<GeoMath.Point> route = staircase(6000, 400, corners); // 30 km, 14 corners
        assertTrue(corners.size() >= 10);
        DriveTrace.route(route, 30000, new double[0], null, null);
        DriveTrace.end();
        List<String> r = rows(lines(f), "ROUTE");
        assertEquals(DriveTrace.MAX_ROUTE_ROWS, r.size());
        List<Integer> kept = new ArrayList<>();
        for (String row : r) kept.add(detailIndex(row));
        assertEquals(0, (int) kept.get(0));
        assertEquals(5999, (int) kept.get(kept.size() - 1));
        for (int i = 1; i < kept.size(); i++) assertTrue("indices ascend", kept.get(i) > kept.get(i - 1));
        for (int c : corners) assertTrue("corner " + c + " kept", kept.contains(c));
    }

    @Test public void theThinnedRouteStaysCloseToTheOriginal() {
        // A winding 12 km road of 4000 points: every original point must lie within 10 m of the kept line.
        int n = 4000;
        double[] lat = new double[n], lon = new double[n];
        double e = 0, nn = 0;
        for (int i = 0; i < n; i++) {
            double heading = Math.toRadians(60 * Math.sin(i / 300.0) + 25 * Math.sin(i / 47.0));
            e += 3 * Math.sin(heading);
            nn += 3 * Math.cos(heading);
            GeoMath.Point p = at(e, nn);
            lat[i] = p.lat;
            lon[i] = p.lon;
        }
        int[] keep = DriveTrace.simplifyIndices(lat, lon, DriveTrace.MAX_ROUTE_ROWS);
        assertEquals(DriveTrace.MAX_ROUTE_ROWS, keep.length);
        double worst = 0;
        double cos = Math.cos(Math.toRadians(LAT0));
        for (int i = 0; i < n; i++) {
            double best = Double.MAX_VALUE;
            for (int k = 0; k + 1 < keep.length; k++) {
                if (i < keep[k] || i > keep[k + 1]) continue;
                best = Math.min(best, segDist(lat, lon, cos, i, keep[k], keep[k + 1]));
            }
            worst = Math.max(worst, best);
        }
        assertTrue("worst deviation " + worst + " m", worst < 10);
    }

    private static double segDist(double[] lat, double[] lon, double cos, int p, int a, int b) {
        double px = lon[p] * M_PER_DEG * cos, py = lat[p] * M_PER_DEG, ax = lon[a] * M_PER_DEG * cos, ay = lat[a] * M_PER_DEG;
        double bx = lon[b] * M_PER_DEG * cos, by = lat[b] * M_PER_DEG, dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
        double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / l2));
        return Math.hypot(ax + t * dx - px, ay + t * dy - py);
    }

    @Test public void thinningIsDeterministicAndKeepsAnExactBudgetBoundaryRouteWhole() {
        List<GeoMath.Point> route = staircase(2000, 70, null);
        double[] lat = new double[route.size()], lon = new double[route.size()];
        for (int i = 0; i < lat.length; i++) { lat[i] = route.get(i).lat; lon[i] = route.get(i).lon; }
        assertArrayEquals(DriveTrace.simplifyIndices(lat, lon, 600), DriveTrace.simplifyIndices(lat, lon, 600));
        assertEquals(600, DriveTrace.simplifyIndices(lat, lon, 600).length);
        double[] a = java.util.Arrays.copyOf(lat, 600), b = java.util.Arrays.copyOf(lon, 600);
        assertEquals("exactly the budget is kept whole", 600, DriveTrace.simplifyIndices(a, b, 600).length);
        assertEquals("a budget below two is raised to two", 2, DriveTrace.simplifyIndices(lat, lon, 0).length);
    }

    @Test public void routeAlongMetresGrowAndEndAtTheRouteLength() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        DriveTrace.route(staircase(1000, 100, null), 0, null, null, null);
        DriveTrace.end();
        List<String> r = rows(lines(f), "ROUTE");
        long previous = -1;
        for (String row : r) {
            long along = Long.parseLong(row.split(",")[9]);
            assertTrue(along >= previous);
            previous = along;
        }
        assertEquals("999 steps of 5 m", 4995, previous, 3);
    }

    @Test public void aHugeRouteNeitherBreaksTheByteCapNorStopsLaterRows() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        int turns = 5000;
        double[] along = new double[turns];
        String[] titles = new String[turns], texts = new String[turns];
        for (int i = 0; i < turns; i++) { along[i] = i * 20; titles[i] = "TURN"; texts[i] = "Turn onto Some Long Road Name, number " + i; }
        long t0 = System.nanoTime();
        DriveTrace.route(staircase(60000, 900, null), 300000, along, titles, texts);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        DriveTrace.fix(53.4, -2.2, 5, 9, 90, "MATCHED", true, 0, 0, "later row");
        DriveTrace.end();
        List<String> l = lines(f);
        assertTrue("snapshot took " + ms + " ms", ms < 2000);
        assertEquals(DriveTrace.MAX_ROUTE_ROWS, rows(l, "ROUTE").size());
        assertEquals(DriveTrace.MAX_ROUTE_INSTRUCTIONS, rows(l, "ROUTE_INSTRUCTIONS").size());
        assertTrue(rows(l, "ROUTE_INFO").get(0).contains("instructions=5000 | instructions_kept=" + DriveTrace.MAX_ROUTE_INSTRUCTIONS));
        assertTrue("snapshot is small: " + f.length(), f.length() < 120_000);
        assertEquals(1, rows(l, "FIX").size());
    }

    @Test public void theByteCapStillHoldsAfterARouteSnapshot() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# cap");
        DriveTrace.route(staircase(3000, 300, null), 15000, new double[] {10}, new String[] {"t"}, new String[] {"x"});
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 100; i++) pad.append('x');
        for (int i = 0; i < 20000; i++) DriveTrace.voice("START", "row-" + i + " " + pad);
        DriveTrace.end();
        assertTrue(f.length() <= DriveTrace.MAX_BYTES + 200);
        assertTrue(String.join("\n", lines(f)).contains("size limit reached"));
        assertEquals("the route was written before the cap", DriveTrace.MAX_ROUTE_ROWS, rows(lines(f), "ROUTE").size());
    }

    @Test public void exportKeepsTheRouteWhenOlderRowsAreCut() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# long");
        DriveTrace.route(staircase(3000, 300, null), 15000, new double[] {10, 20}, new String[] {"a", "b"}, new String[] {"x", "y"});
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 60; i++) pad.append('y');
        for (int i = 0; i < 8000; i++) DriveTrace.voice("START", "row-" + i + " " + pad);
        DriveTrace.end();
        String out = DriveTrace.export(f);
        assertTrue(out.length() <= DriveTrace.SHARE_CHARS + 100);
        assertTrue(out.startsWith("# long"));
        assertTrue(out.contains("older rows omitted"));
        assertTrue(out.contains("row-7999 "));
        assertFalse(out.contains("row-0 "));
        int routeRows = 0, infoRows = 0, turnRows = 0;
        for (String l : out.split("\n")) {
            if (l.contains(",ROUTE,")) routeRows++;
            if (l.contains(",ROUTE_INFO,")) infoRows++;
            if (l.contains(",ROUTE_INSTRUCTIONS,")) turnRows++;
        }
        assertEquals(DriveTrace.MAX_ROUTE_ROWS, routeRows);
        assertEquals(1, infoRows);
        assertEquals(2, turnRows);
    }

    @Test public void exportDoesNotRepeatRouteRowsWhenTheCutFallsInsideTheRouteBlock() throws Exception {
        // The route is written late (after other rows) and the newest part just reaches back into it.
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# edge");
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 60; i++) pad.append('z');
        for (int i = 0; i < 500; i++) DriveTrace.voice("START", "pre-" + i + " " + pad);
        DriveTrace.route(staircase(3000, 300, null), 15000, null, null, null);
        DriveTrace.flush();
        long blockEnd = f.length(), routeChars = 0;
        for (String l : lines(f)) if (l.contains(",ROUTE")) routeChars += l.length() + 1;
        long budget = DriveTrace.SHARE_CHARS - ("# edge\n" + DriveTrace.COLUMNS + "\n").length() - routeChars - 60;
        while (true) {
            for (int j = 0; j < 100; j++) DriveTrace.voice("START", "post " + pad);
            DriveTrace.flush();
            if (f.length() - blockEnd >= budget - 10000) break;
        }
        DriveTrace.voice("START", "the-very-last-row");
        DriveTrace.end();
        assertTrue("trace is longer than a share", f.length() > DriveTrace.SHARE_CHARS);
        String out = DriveTrace.export(f);
        assertTrue(out.length() <= DriveTrace.SHARE_CHARS + 100);
        assertTrue(out.contains("the-very-last-row"));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String l : out.split("\n")) {
            if (l.contains(",ROUTE,")) assertTrue("duplicate " + l, seen.add(l.substring(l.indexOf(','))));
        }
        assertEquals("every route row appears exactly once", DriveTrace.MAX_ROUTE_ROWS, seen.size());
    }

    @Test public void extrasListOnlyWhatThePhoneReported() {
        assertEquals("", DriveTrace.extras(Double.NaN, Double.NaN, null, -1, -1, -1));
        assertEquals(" | bacc=3 | sacc=0.4 | prov=gps | sat=14 | l5=6 | age=120ms",
                DriveTrace.extras(3.2, 0.44, "gps", 14, 6, 120));
        assertEquals(" | sat=0", DriveTrace.extras(-1, -1, "", 0, -1, -1));
        assertEquals(" | prov=a?b?c", DriveTrace.extras(Double.NaN, Double.NaN, "a|b,c", -1, -1, -1));
    }

    @Test public void extrasFollowTheExistingDetailPartsAndKeepTheFixRowReadable() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        String detail = "instr=Turn left | LEFT | Turn left | road=A6 | eta=14:05" + DriveTrace.extras(2, 0.3, "fused", 12, 5, 80);
        DriveTrace.fix(53.4, -2.2, 6, 9.5, 90, "MATCHED", true, 10, 1, detail);
        DriveTrace.end();
        String row = rows(lines(f), "FIX").get(0);
        assertTrue(row, row.endsWith("| eta=14:05 | bacc=2 | sacc=0.3 | prov=fused | sat=12 | l5=5 | age=80ms"));
    }

    @Test public void deviceFactsIsOneHashLine() {
        assertEquals("# device: android_release=14 | battery_saver=on | battery_optimisation_exempt=no | charging=yes | battery=87%",
                DriveTrace.deviceFacts("14", true, false, true, 87));
        String unknown = DriveTrace.deviceFacts(null, false, true, false, -1);
        assertEquals("# device: android_release=unknown | battery_saver=off | battery_optimisation_exempt=yes | charging=no | battery=unknown", unknown);
        assertFalse(DriveTrace.deviceFacts("1\n2", false, false, false, 50).contains("\n"));
    }
}
