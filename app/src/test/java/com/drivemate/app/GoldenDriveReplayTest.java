package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.Test;

/**
 * Golden drives (test overhaul, phase 2). Each case in src/test/resources/golden is a route plus the GPS fixes of a
 * drive, in the same CSV the in-app drive trace writes, and a file of expectations. The fixes go through the real
 * {@link NavigationMatch}, {@link ReroutePolicy} and {@link WeakFixHold} exactly as the guidance worker uses them,
 * and the measured result must meet the expectations. A real drive is added by dropping in its route, its FIX rows
 * and an expectations file, then listing it in index.txt (see docs/quality-lab/golden-drives.md).
 */
public class GoldenDriveReplayTest {
    /** What a replay measured. Counts are fixes (one per second in the current cases). */
    static final class Result {
        int fixes, confident, longestUnconfident, suspended;
        /** Seconds from the first fix at which a re-route would be decided, or -1 if none. */
        double rerouteAtSeconds = -1;
        double confidentFraction() { return fixes == 0 ? 0 : confident / (double) fixes; }
    }

    static Result replay(List<GeoMath.Point> route, List<String[]> fixRows) {
        NavigationMatch matcher = new NavigationMatch(route);
        WeakFixHold hold = new WeakFixHold();
        Result r = new Result();
        boolean guidanceConfirmed = false, onceOnRoute = false;
        long uncertainSince = -1, offSince = -1;
        int run = 0;
        for (String[] f : fixRows) {
            long t = Math.round(Double.parseDouble(f[0]) * 1000);
            GeoMath.Point gps = new GeoMath.Point(Double.parseDouble(f[2]), Double.parseDouble(f[3]));
            float accuracy = Float.parseFloat(f[4]), speed = Float.parseFloat(f[5]);
            double bearing = f[6].isEmpty() ? Double.NaN : Double.parseDouble(f[6]);
            NavigationMatch.State st = matcher.match(gps, accuracy, speed, bearing, t);
            r.fixes++;
            if (st.confident) {
                r.confident++;
                run = 0;
                guidanceConfirmed = true;
                onceOnRoute = true;
                hold.reset();
            } else {
                run++;
                r.longestUnconfident = Math.max(r.longestUnconfident, run);
                if (!hold.hold(guidanceConfirmed, false, true, true, speed, st.reason, st.progress.offRouteMetres, t)) r.suspended++;
            }
            // Same sequence as NavigationGuidanceEngine.assess (see ParallelRoadMatchTest).
            if (st.confident || st.reason == NavigationMatch.Reason.POOR_ACCURACY) uncertainSince = -1;
            else if (uncertainSince < 0) uncertainSince = t;
            boolean off = ReroutePolicy.offRoute(st.progress.offRouteMetres, accuracy);
            if (off || ReroutePolicy.lostMatch(uncertainSince, t, speed, accuracy, onceOnRoute)) {
                if (offSince < 0) offSince = t;
            } else offSince = -1;
            if (ReroutePolicy.confirmed(offSince, t, speed, false) && r.rerouteAtSeconds < 0) r.rerouteAtSeconds = t / 1000.0;
        }
        return r;
    }

    static List<String> resourceLines(String name) throws IOException {
        try (InputStream in = GoldenDriveReplayTest.class.getResourceAsStream("/golden/" + name)) {
            assertNotNull("missing golden resource " + name, in);
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            for (String line; (line = reader.readLine()) != null; ) {
                String s = line.trim();
                if (!s.isEmpty() && !s.startsWith("#")) lines.add(s);
            }
            return lines;
        }
    }

    /** One CSV line; a quoted field may contain commas and doubled quotes. */
    static String[] csv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { b.append('"'); i++; }
                else if (c == '"') quoted = false;
                else b.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { out.add(b.toString()); b.setLength(0); }
            else b.append(c);
        }
        out.add(b.toString());
        while (out.size() < 12) out.add("");
        return out.toArray(new String[0]);
    }

    static List<GeoMath.Point> route(String name) throws IOException {
        List<GeoMath.Point> p = new ArrayList<>();
        for (String line : resourceLines(name + ".route.csv")) {
            String[] c = line.split(",");
            if (c.length >= 2 && !c[0].equalsIgnoreCase("lat")) p.add(new GeoMath.Point(Double.parseDouble(c[0]), Double.parseDouble(c[1])));
        }
        return p;
    }

    static List<String[]> fixes(String name) throws IOException {
        List<String[]> rows = new ArrayList<>();
        for (String line : resourceLines(name + ".fixes.csv")) {
            String[] c = csv(line);
            if ("FIX".equals(c[1])) rows.add(c);
        }
        return rows;
    }

    static Properties expectations(String name) throws IOException {
        try (InputStream in = GoldenDriveReplayTest.class.getResourceAsStream("/golden/" + name + ".expect.properties")) {
            assertNotNull("missing expectations for " + name, in);
            Properties p = new Properties();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return p;
        }
    }

    @Test public void everyGoldenDriveMeetsItsExpectations() throws IOException {
        List<String> cases = resourceLines("index.txt");
        assertFalse("no golden drives listed", cases.isEmpty());
        for (String name : cases) {
            List<GeoMath.Point> route = route(name);
            List<String[]> fixes = fixes(name);
            assertTrue(name + ": route needs two points", route.size() >= 2);
            assertFalse(name + ": no FIX rows", fixes.isEmpty());
            Properties want = expectations(name);
            Result got = replay(route, fixes);
            String measured = name + " measured: fixes=" + got.fixes + " confident=" + got.confident + " longestUnconfident="
                    + got.longestUnconfident + " suspended=" + got.suspended + " rerouteAt=" + got.rerouteAtSeconds;
            assertEquals(measured, Integer.parseInt(want.getProperty("fixes")), got.fixes);
            assertTrue(measured + " > max_unconfident_fixes=" + want.getProperty("max_unconfident_fixes"),
                    got.longestUnconfident <= Integer.parseInt(want.getProperty("max_unconfident_fixes")));
            assertTrue(measured + " > max_suspended_fixes=" + want.getProperty("max_suspended_fixes"),
                    got.suspended <= Integer.parseInt(want.getProperty("max_suspended_fixes")));
            assertTrue(measured + " < min_confident_fraction=" + want.getProperty("min_confident_fraction"),
                    got.confidentFraction() >= Double.parseDouble(want.getProperty("min_confident_fraction")));
            boolean rerouteExpected = "yes".equals(want.getProperty("reroute"));
            assertEquals(measured + " (reroute expected: " + rerouteExpected + ")", rerouteExpected, got.rerouteAtSeconds >= 0);
        }
    }

    @Test public void theBriefSlipRoadLossIsHeldOffTheScreenButStillCounted() throws IOException {
        Result r = replay(route("m60-slip-road-synthetic"), fixes("m60-slip-road-synthetic"));
        assertTrue("the matcher really did lose the route for some fixes", r.longestUnconfident > 0);
        assertEquals("a brief loss at speed must not suspend guidance", 0, r.suspended);
        assertTrue("and must not trigger a re-route", r.rerouteAtSeconds < 0);
    }

    @Test public void aSustainedLossIsNotHeldForever() throws IOException {
        Result r = replay(route("sustained-parallel-offset"), fixes("sustained-parallel-offset"));
        assertTrue("held no longer than WeakFixHold allows plus the fixes inside it",
                r.suspended >= r.longestUnconfident - (WeakFixHold.MAX_HOLD_MS / 1000 + 1));
        assertTrue("a sustained loss re-routes", r.rerouteAtSeconds >= 0);
    }
}
