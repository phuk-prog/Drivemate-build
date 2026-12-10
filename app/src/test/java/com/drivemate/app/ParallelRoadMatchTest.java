package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Test;

/**
 * Parallel roads and slip roads (quality-lab B05): a car on a road beside the route must not be treated as on
 * the route for long, and a car on the route with ordinary GPS noise must not be treated as off it.
 * One fix per second along a straight 3 km route through {@link NavigationMatch} and {@link ReroutePolicy},
 * as the guidance worker uses them. Measured numbers are asserted so a change that worsens them fails.
 *
 * Measured 30 Nov 2026 (20 seeds each):
 *   on route, 4 m noise, accuracy 8 m, 30 mph ......... 0/20 false reroutes
 *   road 20-40 m away, accuracy 5 m, 50 mph ........... rerouted after 16 s (12 s lost match + 4 s confirm; ~350 m)
 *   road 25 m away, 70 mph ............................ 16 s (~500 m driven on the wrong road)
 *   road 60 m away ..................................... 4 s
 *   road 15 m away with accuracy 15 m ................. never (indistinguishable by position)
 * Candidate improvement (not made without recorded real drives): shorter lost-match time with good GPS.
 */
public class ParallelRoadMatchTest {
    static final double LAT = 53.40, LON = -2.20, METRES_PER_DEG_LAT = 111195;

    static List<GeoMath.Point> route() {
        List<GeoMath.Point> p = new ArrayList<>();
        for (int i = 0; i <= 30; i++) p.add(new GeoMath.Point(LAT, LON + i * 100 / (METRES_PER_DEG_LAT * Math.cos(Math.toRadians(LAT)))));
        return p;
    }

    /** Result of a drive at a lateral offset from the route: seconds until first not-matched fix and until reroute. */
    static final class Drive { int matched, fixes; double firstUnmatched = Double.NaN, reroute = Double.NaN; }

    static Drive drive(double lateralMetres, double noiseMetres, float accuracy, float speed, long seed) {
        List<GeoMath.Point> route = route();
        NavigationMatch m = new NavigationMatch(route);
        Random r = new Random(seed);
        Drive d = new Drive();
        long offSince = -1, uncertainSince = -1;
        boolean onceOnRoute = false;
        double metresPerDegLon = METRES_PER_DEG_LAT * Math.cos(Math.toRadians(LAT));
        // Join on the route for 5 s, then drive at the lateral offset (a parallel road) for up to 60 s.
        for (int s = 0; s < 65 && (s * speed) < 2900; s++) {
            double lateral = s < 5 ? 0 : lateralMetres;
            double along = 20 + s * speed;
            double north = lateral + r.nextGaussian() * noiseMetres, east = along + r.nextGaussian() * noiseMetres;
            GeoMath.Point gps = new GeoMath.Point(LAT + north / METRES_PER_DEG_LAT, LON + east / metresPerDegLon);
            long t = 1000L + s * 1000L;
            NavigationMatch.State st = m.match(gps, accuracy, speed, 90, t);
            if (s < 5) { if (st.confident) onceOnRoute = true; continue; }
            d.fixes++;
            if (st.confident) d.matched++;
            else if (Double.isNaN(d.firstUnmatched)) d.firstUnmatched = s - 5;
            // Same sequence as NavigationGuidanceEngine.assess: the lost-match timer restarts on a confident (or
            // poor-accuracy) fix; off-route or lost-match starts the off timer, which then needs its own confirmation.
            if (st.confident || st.reason == NavigationMatch.Reason.POOR_ACCURACY) uncertainSince = -1;
            else if (uncertainSince < 0) uncertainSince = t;
            boolean off = ReroutePolicy.offRoute(st.progress.offRouteMetres, accuracy);
            if (off || ReroutePolicy.lostMatch(uncertainSince, t, speed, accuracy, onceOnRoute)) { if (offSince < 0) offSince = t; }
            else offSince = -1;
            boolean reroute = ReroutePolicy.confirmed(offSince, t, speed, false);
            if (reroute && Double.isNaN(d.reroute)) { d.reroute = s - 5; break; }
        }
        return d;
    }

    @Test public void onRouteWithOrdinaryGpsNoiseStaysMatchedAndNeverReroutes() {
        for (long seed = 1; seed <= 20; seed++) {
            Drive d = drive(0, 4, 8f, 13.4f, seed);           // 30 mph, 4 m noise, reported accuracy 8 m
            assertTrue("seed " + seed + " matched " + d.matched + "/" + d.fixes, d.matched >= d.fixes * 0.95);
            assertTrue("seed " + seed + " false reroute", Double.isNaN(d.reroute));
        }
    }

    /** A slip road or service road 25 m beside the route, good GPS: unmatched at once; rerouted after 12 s lost + 4 s confirmation. */
    @Test public void closeParallelRoadIsDetectedWithGoodGps() {
        for (long seed = 1; seed <= 20; seed++) {
            Drive d = drive(25, 3, 5f, 22f, seed);            // ~50 mph
            assertTrue("seed " + seed + " first unmatched " + d.firstUnmatched, d.firstUnmatched <= 2);
            assertTrue("seed " + seed + " reroute at " + d.reroute, d.reroute <= 17);
        }
    }

    /** A road 60 m away is plainly off the route: rerouted after the 4 s confirmation. */
    @Test public void distantParallelRoadReroutesQuickly() {
        for (long seed = 1; seed <= 20; seed++) {
            Drive d = drive(60, 3, 5f, 22f, seed);
            assertTrue("seed " + seed + " reroute at " + d.reroute, d.reroute <= 5);
        }
    }

    /**
     * Known limitation, recorded rather than hidden: with poor GPS (accuracy 15 m) a road 15 m away cannot be told
     * from the route by position alone; it stays matched. Distance-only matching cannot do better; a map-aware
     * matcher (HMM over the road network) is the candidate improvement.
     */
    @Test public void poorGpsCannotSeparateAVeryCloseParallelRoad() {
        int stillMatched = 0;
        for (long seed = 1; seed <= 20; seed++) if (Double.isNaN(drive(15, 6, 15f, 22f, seed).reroute)) stillMatched++;
        assertTrue("limitation changed (" + stillMatched + "/20 still matched): update the inventory", stillMatched >= 15);
    }
}
