package com.drivemate.app;

import static org.junit.Assert.*;

import com.drivemate.app.DriveVariants.Fix;
import com.drivemate.app.DriveVariants.Noise;
import com.drivemate.app.DriveVariants.Profile;
import com.drivemate.app.DriveVariants.Result;
import com.drivemate.app.DriveVariants.Route;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import org.junit.Test;

/**
 * Fault-injection and variant matrix (test overhaul, phase 4). A fix to the matcher must hold up on many variants
 * of a drive, not only the one it was found on, so every family below replays seeded variants of a drive through
 * the sequence the guidance worker uses (see {@link DriveVariants#run}): FixQualityPolicy gate, NavigationMatch,
 * the NavigationGuidanceEngine.assess off-route / lost-match timers with ReroutePolicy, and WeakFixHold.
 *
 * Two kinds of test live here. INVARIANT tests assert what should hold (on-route driving with ordinary noise never
 * re-routes, a sustained offset re-routes within a bounded time, a brief loss is held off the screen, ...).
 * CHARACTERISATION tests (named ...Limitation...) freeze what the code measurably does where it is weaker than a
 * sensible invariant; if a product change improves one, the test fails with a message saying to update the
 * inventory. Run {@link #main} to print the whole measured matrix.
 */
public class FaultInjectionReplayTest {
    static final int SEEDS = 20;
    static final Route STRAIGHT = DriveVariants.straight();

    /** Measured matrix rows (label -> summary), printed by main. */
    static final Map<String, String> MATRIX = new LinkedHashMap<>();

    interface Scenario { Result run(long seed); }

    /** Aggregate over seeds. */
    static final class Agg {
        int runs, falseReroutes, neverRerouted, maxLongestUnconfident, maxSuspended, maxLongestHeld, maxRejected, minFed = Integer.MAX_VALUE;
        double minConfident = 1, maxAlongError, maxBackwards, maxAhead;
        final List<Double> rerouteAt = new ArrayList<>();

        double medianReroute() {
            if (rerouteAt.isEmpty()) return Double.NaN;
            List<Double> s = new ArrayList<>(rerouteAt);
            Collections.sort(s);
            return s.get(s.size() / 2);
        }
        double maxReroute() { return rerouteAt.isEmpty() ? Double.NaN : Collections.max(rerouteAt); }
        double minReroute() { return rerouteAt.isEmpty() ? Double.NaN : Collections.min(rerouteAt); }
    }

    /** @param eventAt seconds from the first fix at which the thing being detected starts (0 for none). */
    static Agg sweep(String label, double eventAt, Scenario sc) {
        Agg a = new Agg();
        for (long seed = 1; seed <= SEEDS; seed++) {
            Result r = sc.run(seed);
            a.runs++;
            if (r.reroutes > 0) a.falseReroutes++;
            if (Double.isNaN(r.firstRerouteAt)) a.neverRerouted++; else a.rerouteAt.add(r.firstRerouteAt - eventAt);
            a.minConfident = Math.min(a.minConfident, r.confidentFraction());
            a.maxAlongError = Math.max(a.maxAlongError, r.maxAlongError);
            a.maxBackwards = Math.max(a.maxBackwards, r.maxBackwards);
            a.maxAhead = Math.max(a.maxAhead, r.maxAhead);
            a.maxLongestUnconfident = Math.max(a.maxLongestUnconfident, r.longestUnconfident);
            a.maxSuspended = Math.max(a.maxSuspended, r.suspended);
            a.maxLongestHeld = Math.max(a.maxLongestHeld, r.longestHeld);
            a.maxRejected = Math.max(a.maxRejected, r.rejected);
            a.minFed = Math.min(a.minFed, r.fed);
        }
        MATRIX.put(label, String.format("reroutedRuns=%2d/%d minConfident=%5.1f%% maxAlongErr=%5.1fm maxBack=%.1f longestUnconf=%2d "
                        + "suspended<=%2d heldRun<=%d rejected<=%3d rerouteAfter(min/med/max)=%s/%s/%s",
                a.runs - a.neverRerouted, a.runs, a.minConfident * 100, a.maxAlongError, a.maxBackwards, a.maxLongestUnconfident,
                a.maxSuspended, a.maxLongestHeld, a.maxRejected, f(a.minReroute()), f(a.medianReroute()), f(a.maxReroute())));
        return a;
    }

    static String f(double d) { return Double.isNaN(d) ? "-" : String.format("%.0f", d); }

    // ---- drive builders -------------------------------------------------------------------------------------------

    /** A steady drive on the route: starts 20 m in, one fix a second, ends before the route does. */
    static List<Fix> onRoute(Route route, double speed, double sigma, double accuracy, long seed) {
        int seconds = (int) Math.min(200, (route.total - 40) / Math.max(speed, 0.1));
        return DriveVariants.generate(route, DriveVariants.constant(20, speed, seconds, accuracy, null),
                DriveVariants.noise().sigma(sigma).seed(seed));
    }

    /** On the route for 5 s, then offsetMetres to its left for durationSeconds (forever if <= 0), then back. */
    static List<Fix> withOffset(Route route, double speed, double accuracy, double sigma, double offset, int durationSeconds, long seed) {
        return DriveVariants.generate(route, DriveVariants.constant(20, speed, 60, accuracy,
                t -> t >= 5 && (durationSeconds <= 0 || t < 5 + durationSeconds) ? offset : 0),
                DriveVariants.noise().sigma(sigma).seed(seed));
    }

    static Result gated(Route route, List<Fix> fixes) { return DriveVariants.run(route, fixes, true); }

    /** The invariants every ordinary on-route variant must meet. */
    static void assertHealthy(String what, Agg a, double minConfidentPercent, double maxErrorMetres) {
        assertEquals(what + " false reroutes (runs with a reroute)", 0, a.falseReroutes);
        assertTrue(what + " minConfident " + a.minConfident, a.minConfident * 100 >= minConfidentPercent);
        assertTrue(what + " maxAlongError " + a.maxAlongError, a.maxAlongError <= maxErrorMetres);
        assertTrue(what + " progress went backwards by " + a.maxBackwards, a.maxBackwards <= 0.001);
    }

    // ---- 0. the golden drives, through the engine sequence -----------------------------------------------------------

    @Test public void goldenDrivesMeetTheirExpectationsUnderTheEngineSequence() throws IOException {
        List<String> names = DriveVariants.goldenNames();
        assertFalse(names.isEmpty());
        for (String name : names) {
            Route route = DriveVariants.goldenRoute(name);
            List<Fix> fixes = DriveVariants.goldenFixes(route, name);
            Properties want = new Properties();
            try (InputStream in = FaultInjectionReplayTest.class.getResourceAsStream("/golden/" + name + ".expect.properties")) {
                assertNotNull("missing expectations for " + name, in);
                want.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            Result r = gated(route, fixes);
            String m = name + " fed=" + r.fed + " conf=" + r.confident + " longest=" + r.longestUnconfident + " susp=" + r.suspended
                    + " rr=" + r.firstRerouteAt;
            assertEquals(m, Integer.parseInt(want.getProperty("fixes")), r.fed);
            assertEquals(m + " (the quality gate must accept every recorded fix)", 0, r.rejected);
            assertTrue(m, r.longestUnconfident <= Integer.parseInt(want.getProperty("max_unconfident_fixes")));
            assertTrue(m, r.suspended <= Integer.parseInt(want.getProperty("max_suspended_fixes")));
            assertTrue(m, r.confidentFraction() >= Double.parseDouble(want.getProperty("min_confident_fraction")));
            assertEquals(m, "yes".equals(want.getProperty("reroute")), !Double.isNaN(r.firstRerouteAt));
        }
    }

    // ---- 1. position noise ------------------------------------------------------------------------------------------

    /** Realistic reported accuracy (1.5 x the real noise, at least 5 m): never re-routes, stays mostly confident. */
    @Test public void gaussianNoiseSweepNeverReroutesAndStaysConfident() {
        double previousMean = 101;
        for (double sigma : new double[] {0, 2, 4, 6, 8, 10, 12, 15}) {
            final double acc = Math.max(5, 1.5 * sigma);
            final double sg = sigma;
            Agg a = sweep("noise sigma=" + sigma + "m accuracy=" + acc + "m 13.4m/s", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, sg, acc, s)));
            assertHealthy("sigma " + sigma, a, 90, 4 * sigma + 3);
            // monotone: more noise never makes the drive more confident (mean over seeds, 1 point of slack)
            double mean = 0;
            for (long s = 1; s <= SEEDS; s++) mean += gated(STRAIGHT, onRoute(STRAIGHT, 13.4, sg, acc, s)).confidentFraction() * 100 / SEEDS;
            assertTrue("sigma " + sigma + " mean confidence " + mean + " vs previous " + previousMean, mean <= previousMean + 1.0);
            previousMean = mean;
        }
    }

    /** Reported accuracy 5..35 m with ordinary 4 m noise: the matcher accepts every one of them. */
    @Test public void accuracySweepUpToTheMatcherLimitStaysConfident() {
        for (double acc : new double[] {5, 8, 12, 15, 20, 25, 30, 35}) {
            final double ac = acc;
            Agg a = sweep("accuracy=" + acc + "m sigma=4m 13.4m/s", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 4, ac, s)));
            assertHealthy("accuracy " + acc, a, 97, 20);
        }
    }

    /**
     * LIMITATION. FixQualityPolicy accepts fixes up to 50 m, but NavigationMatch treats anything above 35 m as POOR_ACCURACY:
     * a car driving perfectly on the route is never confident (so guidance is suspended; WeakFixHold does not cover
     * POOR_ACCURACY) and, equally, never re-routes. Candidate improvement: match 35-50 m fixes with a wider threshold.
     */
    @Test public void limitationFixesWorseThan35MetresAreNeverMatchedAndNeverReroute() {
        for (double acc : new double[] {36, 40, 50}) {
            final double ac = acc;
            Agg a = sweep("LIMITATION accuracy=" + acc + "m sigma=4m", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 4, ac, s)));
            assertEquals("accuracy " + acc, 0.0, a.minConfident, 0.0);
            assertEquals(0, a.falseReroutes);
            assertEquals("every unconfident fix is suspended (no hold for POOR_ACCURACY)", a.maxLongestUnconfident, a.maxSuspended);
            assertEquals("the gate itself accepts every fix up to 50 m", 0, a.maxRejected);
        }
        Result r = gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 4, 36, 1));
        assertEquals(0, r.confident);
        // 51 m and worse is not even passed on to a matcher that would use it: the gate holds it back for 5 s at a time
        Result poor = gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 4, 60, 1));
        assertTrue("poor fixes are mostly held back by the gate, accepted=" + poor.accepted + "/" + poor.fed, poor.rejected > poor.fed / 2);
        assertEquals(0, poor.reroutes);
    }

    /**
     * LIMITATION. A receiver that reports a much better accuracy than its real error (here 8-15 m of real noise
     * reported as 5-8 m) makes the matcher reject ordinary fixes; after 4 s of that the lost-match timer re-routes a
     * car that is on the route. Candidate improvement: widen the match threshold from the observed residual, not only
     * the reported accuracy.
     */
    @Test public void limitationOverConfidentReceiverCausesFalseReroutes() {
        Agg ok = sweep("over-confident sigma=6m reported 3m", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 6, 3, s)));
        assertEquals("sigma 6 m reported 3 m is still safe", 0, ok.falseReroutes);
        Agg bad = sweep("LIMITATION over-confident sigma=15m reported 8m", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 15, 8, s)));
        assertTrue("limitation changed: " + bad.falseReroutes + "/20 runs falsely re-route, update the inventory", bad.falseReroutes >= 10);
        Agg mid = sweep("over-confident sigma=10m reported 5m", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4, 10, 5, s)));
        assertTrue("falseReroutes " + mid.falseReroutes, mid.falseReroutes >= 1 && mid.falseReroutes <= 10);
        assertTrue("monotone: worse over-confidence is never safer", bad.falseReroutes >= mid.falseReroutes);
    }

    // ---- 2. dropped fixes -------------------------------------------------------------------------------------------

    @Test public void droppedFixesEveryNthAndInBurstsAreHarmless() {
        for (int n : new int[] {2, 3, 5, 10}) {
            final int nn = n;
            Agg a = sweep("drop every " + n + "th", 0, s -> {
                List<Fix> base = onRoute(STRAIGHT, 13.4, 4, 8, s);
                List<Fix> v = DriveVariants.dropEveryNth(base, nn);
                assertTrue("fixes were dropped", v.size() < base.size());
                return gated(STRAIGHT, v);
            });
            assertHealthy("drop every " + n, a, 96, 20);
        }
        for (int[] b : new int[][] {{10, 2}, {10, 3}, {20, 4}, {15, 5}}) {
            final int[] bb = b;
            Agg a = sweep("drop bursts " + b[1] + " of every " + b[0], 0, s -> gated(STRAIGHT, DriveVariants.dropBursts(onRoute(STRAIGHT, 13.4, 4, 8, s), bb[0], bb[1])));
            assertHealthy("burst " + b[1] + "/" + b[0], a, 96, 20);
        }
    }

    /** Signal gaps of 5-15 s (a tunnel, an underpass) at town and A-road speed, on a straight and across a 90 degree turn. */
    @Test public void tunnelGapsUpToFifteenSecondsDoNotLoseTheRoute() {
        for (double speed : new double[] {13.4, 22}) {
            for (int gap : new int[] {5, 8, 10, 12, 15}) {
                final double sp = speed;
                final int g = gap;
                Agg a = sweep("tunnel " + gap + "s straight " + speed + "m/s", 0, s -> {
                    List<Fix> base = onRoute(STRAIGHT, sp, 4, 8, s);
                    List<Fix> v = DriveVariants.dropWindow(base, 30, 30 + g);
                    assertEquals("exactly the gap was dropped", base.size() - g, v.size());
                    return gated(STRAIGHT, v);
                });
                assertHealthy("tunnel " + gap + "s at " + speed, a, 96, 20);
            }
        }
        Route turn = DriveVariants.turn90();
        for (int gap : new int[] {5, 10, 15}) {
            final int g = gap;
            Agg a = sweep("tunnel " + gap + "s centred on the 90-degree corner", 0, s -> {
                double cornerAt = (500 - 20) / 13.4;
                List<Fix> v = DriveVariants.dropWindow(DriveVariants.generate(turn, DriveVariants.constant(20, 13.4, 35, 8, null),
                        DriveVariants.noise().sigma(4).seed(s)), cornerAt - g / 2.0, cornerAt + g / 2.0);
                return gated(turn, v);
            });
            assertHealthy("corner tunnel " + gap, a, 95, 20);
        }
    }

    /**
     * LIMITATION. A gap longer than the matcher's 12 s time cap (about 20 s at 25 m/s, 30 s at 13.4 m/s, where the car
     * moves further than the search window allows) is treated as losing the route: every run falsely re-routes once the
     * signal returns. Candidate improvement: widen the window from the true elapsed time and the last speed.
     */
    @Test public void limitationLongTunnelGapsLoseTheRoute() {
        Agg fast = sweep("LIMITATION tunnel 20s 25m/s", 0, s -> gated(STRAIGHT, DriveVariants.dropWindow(onRoute(STRAIGHT, 25, 4, 8, s), 30, 50)));
        Agg slow = sweep("LIMITATION tunnel 30s 13.4m/s", 0, s -> gated(STRAIGHT, DriveVariants.dropWindow(onRoute(STRAIGHT, 13.4, 4, 8, s), 30, 60)));
        Agg ok = sweep("tunnel 20s 13.4m/s", 0, s -> gated(STRAIGHT, DriveVariants.dropWindow(onRoute(STRAIGHT, 13.4, 4, 8, s), 30, 50)));
        assertEquals("20 s at 13.4 m/s is still fine", 0, ok.falseReroutes);
        assertTrue("limitation changed (" + fast.falseReroutes + "/20), update the inventory", fast.falseReroutes >= 15);
        assertTrue("limitation changed (" + slow.falseReroutes + "/20), update the inventory", slow.falseReroutes >= 15);
    }

    // ---- 3. duplicated, reordered and mis-timed fixes ---------------------------------------------------------------

    @Test public void duplicatedAndOutOfOrderFixesAreRejectedAndHarmless() {
        for (int n : new int[] {2, 5}) {
            final int nn = n;
            Agg dup = sweep("duplicate every " + n + "th fix", 0, s -> gated(STRAIGHT, DriveVariants.duplicateEveryNth(onRoute(STRAIGHT, 13.4, 4, 8, s), nn)));
            assertHealthy("duplicates " + n, dup, 97, 20);
            assertTrue("the gate rejected the duplicates: " + dup.maxRejected, dup.maxRejected >= 40);
            Agg swap = sweep("swap every " + n + "th fix with the next", 0, s -> gated(STRAIGHT, DriveVariants.swapEveryNth(onRoute(STRAIGHT, 13.4, 4, 8, s), nn)));
            assertHealthy("out of order " + n, swap, 96, 20);
            assertTrue("the gate rejected the late fixes: " + swap.maxRejected, swap.maxRejected >= 40);
        }
    }

    /** Without the gate the matcher itself answers a repeated timestamp with DUPLICATE and keeps its state. */
    @Test public void theMatcherAloneIgnoresRepeatedTimestamps() {
        List<Fix> base = onRoute(STRAIGHT, 13.4, 3, 8, 1);
        Result clean = DriveVariants.run(STRAIGHT, base, false);
        Result dup = DriveVariants.run(STRAIGHT, DriveVariants.duplicateEveryNth(base, 2), false);
        assertEquals("same confident fixes", clean.confident, dup.confident);
        assertEquals(0, dup.reroutes);
        assertEquals("same final progress", clean.finalAlong, dup.finalAlong, 0.001);
    }

    @Test public void clockJitterAndForwardJumpsAreHarmless() {
        for (long jitter : new long[] {100, 300, 499, 700, 1500}) {
            final long j = jitter;
            Agg a = sweep("timestamp jitter +-" + jitter + "ms", 0, s -> gated(STRAIGHT, DriveVariants.jitterClock(onRoute(STRAIGHT, 13.4, 4, 8, s), j, s)));
            assertHealthy("jitter " + jitter, a, 96, 20);
        }
        for (long jump : new long[] {3000, 10_000, 60_000}) {
            final long j = jump;
            Agg a = sweep("clock jumps forward " + jump + "ms", 0, s -> gated(STRAIGHT, DriveVariants.shiftClock(onRoute(STRAIGHT, 13.4, 4, 8, s), 40, j)));
            assertHealthy("forward " + jump, a, 96, 20);
        }
    }

    /**
     * LIMITATION (only for fixes without an elapsed-realtime stamp, where the app falls back to wall time). A wall clock
     * that goes back by 7 s or more makes the gate reject the next 7+ fixes as stale; the car has moved on by then
     * but the matcher's clock has advanced by one second, so the position is outside the plausible window and the
     * route is lost: every run falsely re-routes. Up to 5 s back is harmless. Candidate improvement: re-base the
     * matcher clock when the gate has rejected a run of stale fixes.
     */
    @Test public void limitationWallClockRollbackOfSevenSecondsOrMoreCausesAFalseReroute() {
        int previous = -1;
        for (long back = 1000; back <= 12_000; back += 1000) {
            final long b = back;
            Agg a = sweep("clock rolls back " + back + "ms", 0, s -> gated(STRAIGHT, DriveVariants.shiftClock(onRoute(STRAIGHT, 13.4, 4, 8, s), 40, -b)));
            assertTrue("monotone: a bigger rollback is never safer (" + a.falseReroutes + " after " + previous + ")", a.falseReroutes >= previous);
            previous = a.falseReroutes;
            if (back <= 5000) assertEquals("rollback " + back, 0, a.falseReroutes);
            if (back >= 8000) assertEquals("limitation changed at " + back + ", update the inventory", SEEDS, a.falseReroutes);
            assertTrue("never goes backwards", a.maxBackwards <= 0.001);
        }
    }

    /** LIMITATION. One fix stamped an hour in the future passes the gate and then every real fix is "stale" for an hour. */
    @Test public void limitationOneFarFutureTimestampSilencesTheGateAndMatcher() {
        List<Fix> fixes = onRoute(STRAIGHT, 13.4, 3, 8, 1);
        fixes.get(40).ms += 3_600_000L;
        Result r = gated(STRAIGHT, fixes);
        assertEquals("only the fixes up to the poisoned one are used", 41, r.accepted);
        assertEquals(fixes.size() - 41, r.rejected);
        // The matcher alone is poisoned too: every later fix is answered DUPLICATE (not confident).
        Result raw = DriveVariants.run(STRAIGHT, fixes, false);
        assertEquals(41, raw.confident);
    }

    // ---- 4. speed ---------------------------------------------------------------------------------------------------

    @Test public void speedScalingOfAnOnRouteDriveNeverReroutes() throws IOException {
        for (double k : new double[] {0.3, 0.5, 1, 1.5, 2, 3}) {
            final double kk = k;
            Agg a = sweep("speed x" + k + " of 13.4m/s", 0, s -> gated(STRAIGHT, onRoute(STRAIGHT, 13.4 * kk, 4, 8, s)));
            assertHealthy("speed x" + k, a, 96, 20);
        }
        // the recorded urban drive, re-timed
        Route route = DriveVariants.goldenRoute("clean-urban-drive");
        Profile p = DriveVariants.fromFixes(route, DriveVariants.goldenFixes(route, "clean-urban-drive"));
        for (double k : new double[] {0.3, 0.5, 0.75, 1, 1.5, 2}) {
            Result r = gated(route, DriveVariants.generate(route, p.scaled(k), DriveVariants.noise()));
            assertEquals("clean urban drive x" + k + " fully confident", r.accepted, r.confident);
            assertEquals(0, r.reroutes);
            assertEquals(0, r.suspended);
        }
    }

    @Test public void stopAndGoTrafficNeverReroutesAndKeepsProgressForward() {
        for (int[] sg : new int[][] {{10, 8}, {5, 15}, {20, 30}}) {
            final int[] x = sg;
            Agg a = sweep("stop-and-go " + sg[0] + "s moving / " + sg[1] + "s stopped", 0,
                    s -> gated(STRAIGHT, DriveVariants.generate(STRAIGHT, DriveVariants.stopAndGo(20, 13.4, x[0], x[1], 200, 8), DriveVariants.noise().sigma(4).seed(s))));
            assertHealthy("stop-and-go " + sg[0] + "/" + sg[1], a, 96, 20);
        }
    }

    /** The recorded drives re-timed: the sustained parallel road still re-routes at every speed, sooner when faster in metres. */
    @Test public void goldenSustainedOffsetReroutesAtEverySpeedAndTheBriefSlipRoadIsHeldWhenFast() throws IOException {
        Route sus = DriveVariants.goldenRoute("sustained-parallel-offset");
        Profile ps = DriveVariants.fromFixes(sus, DriveVariants.goldenFixes(sus, "sustained-parallel-offset"));
        double previous = 0;
        for (double k : new double[] {2, 1.5, 1, 0.75, 0.5, 0.3}) {
            Result r = gated(sus, DriveVariants.generate(sus, ps.scaled(k), DriveVariants.noise()));
            assertFalse("sustained offset x" + k + " must re-route", Double.isNaN(r.firstRerouteAt));
            assertTrue("slower drive re-routes later in time (monotone): " + r.firstRerouteAt + " after " + previous, r.firstRerouteAt >= previous);
            previous = r.firstRerouteAt;
            assertTrue("held no more than 5 fixes at a time", r.longestHeld <= 5);
        }
        Route slip = DriveVariants.goldenRoute("m60-slip-road-synthetic");
        Profile pl = DriveVariants.fromFixes(slip, DriveVariants.goldenFixes(slip, "m60-slip-road-synthetic"));
        for (double k : new double[] {2, 1.5, 1, 0.75}) {
            Result r = gated(slip, DriveVariants.generate(slip, pl.scaled(k), DriveVariants.noise()));
            assertEquals("brief slip-road loss x" + k + " is held off the screen", 0, r.suspended);
            assertTrue("and does not re-route", Double.isNaN(r.firstRerouteAt));
        }
        // Slowed to 0.3x the same 3 s of the drive becomes 10 s beside the route: that really is a parallel road.
        Result slow = gated(slip, DriveVariants.generate(slip, pl.scaled(0.3), DriveVariants.noise()));
        assertFalse("10 s beside the route re-routes", Double.isNaN(slow.firstRerouteAt));
    }

    // ---- 5. start position ------------------------------------------------------------------------------------------

    @Test public void startingEarlyOrAnywhereInTheFirst150MetresIsMatchedQuickly() {
        int[][] expectedFirstConfidentFixMax = {{-60, 6}, {-30, 4}, {-10, 3}, {0, 1}, {30, 1}, {60, 1}, {100, 1}, {150, 1}};
        for (int[] e : expectedFirstConfidentFixMax) {
            final double start = e[0];
            Agg a = sweep("start at " + e[0] + "m along the route", 0, s -> gated(STRAIGHT,
                    DriveVariants.generate(STRAIGHT, DriveVariants.constant(start, 13.4, 60, 6, null), DriveVariants.noise().sigma(3).seed(s))));
            assertEquals("start " + e[0], 0, a.falseReroutes);
            NavigationMatch m = new NavigationMatch(STRAIGHT.points);
            int firstConfident = -1, k = 0;
            for (Fix q : DriveVariants.generate(STRAIGHT, DriveVariants.constant(start, 13.4, 60, 6, null), DriveVariants.noise().sigma(3).seed(1))) {
                if (m.match(new GeoMath.Point(q.lat, q.lon), q.accuracy, q.speed, q.bearing, q.ms).confident) { firstConfident = k; break; }
                k++;
            }
            assertTrue("start " + e[0] + " first confident fix " + firstConfident, firstConfident >= 0 && firstConfident < e[1]);
        }
    }

    /**
     * LIMITATION. The first fix is only searched for within 150 m of the route start. Joining a route 200 m or more
     * along (resuming a trip) is never confident until the 8 s recovery rule plus three good fixes: 10-16 s with
     * guidance suspended, though it does not falsely re-route. Candidate improvement: search the whole route for the
     * first fix.
     */
    @Test public void limitationStartingFarAlongTheRouteTakesTenSecondsOrMoreToMatch() {
        int[] firstConfident = new int[2];
        int idx = 0;
        for (double start : new double[] {200, 500}) {
            final double st = start;
            Agg a = sweep("LIMITATION start at " + start + "m along", 0, s -> gated(STRAIGHT,
                    DriveVariants.generate(STRAIGHT, DriveVariants.constant(st, 13.4, 60, 6, null), DriveVariants.noise().sigma(3).seed(s))));
            assertEquals(0, a.falseReroutes);
            NavigationMatch m = new NavigationMatch(STRAIGHT.points);
            int k = 0;
            for (Fix q : DriveVariants.generate(STRAIGHT, DriveVariants.constant(start, 13.4, 60, 6, null), DriveVariants.noise().sigma(3).seed(1))) {
                if (m.match(new GeoMath.Point(q.lat, q.lon), q.accuracy, q.speed, q.bearing, q.ms).confident) break;
                k++;
            }
            firstConfident[idx++] = k;
        }
        assertTrue("start 200 m: first confident fix " + firstConfident[0], firstConfident[0] >= 8 && firstConfident[0] <= 14);
        assertTrue("start 500 m: first confident fix " + firstConfident[1], firstConfident[1] >= 12 && firstConfident[1] <= 20);
        assertTrue("monotone: starting further along is never matched sooner", firstConfident[1] >= firstConfident[0]);
    }

    // ---- 6. parallel / slip road ------------------------------------------------------------------------------------

    /** 22 m/s, accuracy 5 m, 3 m noise: the offset must be clear of the 12 m match threshold to be seen at all. */
    @Test public void lateralOffsetSweepIsMonotoneAndBounded() {
        double[] offsets = {0, 5, 8, 10, 12, 15, 18, 20, 25, 30, 40, 50, 60};
        int previousRerouted = -1;
        double previousMedian = Double.POSITIVE_INFINITY;
        for (double off : offsets) {
            final double o = off;
            Agg a = sweep("offset " + off + "m forever, acc 5m, 22m/s", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 5, 3, o, 0, s)));
            int rerouted = a.runs - a.neverRerouted;
            assertTrue("monotone: a larger offset is never noticed by fewer runs (" + rerouted + " after " + previousRerouted + ")", rerouted >= previousRerouted);
            previousRerouted = rerouted;
            if (off <= 8) assertEquals("offset " + off + " is on the road as far as the matcher can tell", 0, a.falseReroutes);
            if (off >= 18) {
                assertEquals("offset " + off + " must always be caught", SEEDS, rerouted);
                assertTrue("offset " + off + " re-route after " + a.maxReroute() + " s", a.maxReroute() <= 8);
            }
            if (off >= 20) assertTrue("offset " + off + " re-route after " + a.maxReroute() + " s", a.maxReroute() <= 5);
            if (off >= 15) {
                assertTrue("median time never grows with the offset: " + a.medianReroute() + " vs " + previousMedian, a.medianReroute() <= previousMedian);
                previousMedian = a.medianReroute();
            }
        }
        // a road 80 m away: the sudden 80 m jump is itself rejected once by the gate as a teleport, so it takes one second longer
        Agg far = sweep("offset 80m forever (jump rejected once by the gate)", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 5, 3, 80, 0, s)));
        assertEquals(0, far.neverRerouted);
        assertTrue(far.maxReroute() <= 4);
    }

    /**
     * LIMITATION (extends ParallelRoadMatchTest). With 15 m reported accuracy and 6 m noise a road 15 m away is
     * indistinguishable from the route; 20 m is caught only sometimes; 25 m and beyond always.
     */
    @Test public void limitationPoorGpsCannotSeparateRoadsCloserThanAboutTwentyMetres() {
        Agg fifteen = sweep("LIMITATION offset 15m, acc 15m, sigma 6m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 15, 6, 15, 0, s)));
        Agg twenty = sweep("offset 20m, acc 15m, sigma 6m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 15, 6, 20, 0, s)));
        Agg twentyFive = sweep("offset 25m, acc 15m, sigma 6m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 15, 6, 25, 0, s)));
        assertTrue("limitation changed (" + fifteen.neverRerouted + "/20 never re-route), update the inventory", fifteen.neverRerouted >= 15);
        assertTrue("20 m caught by " + (20 - twenty.neverRerouted), twenty.neverRerouted >= 1 && twenty.neverRerouted <= 14);
        assertEquals(0, twentyFive.neverRerouted);
        assertTrue(twentyFive.maxReroute() <= 30);
        assertTrue("monotone", fifteen.neverRerouted >= twenty.neverRerouted && twenty.neverRerouted >= twentyFive.neverRerouted);
    }

    /** Clearly off the route (60 m): accurate fixes confirm in 2 s, ordinary ones in 3 s, and a stray one or two fixes never do. */
    @Test public void clearlyOffRouteRerouteTimingFollowsFixAccuracyAndNeedsThreeFixes() {
        Agg accurate = sweep("offset 60m forever, acc 10m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 10, 3, 60, 0, s)));
        Agg ordinary = sweep("offset 60m forever, acc 20m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 20, 3, 60, 0, s)));
        assertEquals(0, accurate.neverRerouted);
        assertEquals(0, ordinary.neverRerouted);
        assertEquals("accurate fixes confirm after 2 s", 2.0, accurate.maxReroute(), 0.001);
        assertEquals("ordinary fixes confirm after 3 s", 3.0, ordinary.maxReroute(), 0.001);
        assertEquals(2.0, accurate.minReroute(), 0.001);
        assertEquals(3.0, ordinary.minReroute(), 0.001);
        for (int d : new int[] {1, 2}) {
            final int dd = d;
            Agg stray = sweep("offset 60m for only " + d + " fix(es)", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 10, 3, 60, dd, s)));
            assertEquals("a stray " + d + " fix(es) never re-routes", 0, stray.falseReroutes);
        }
        Agg three = sweep("offset 60m for 3 fixes", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 10, 3, 60, 3, s)));
        assertEquals("three off-route fixes in a row do", SEEDS, three.runs - three.neverRerouted);
    }

    /** Fix rates other than 1 Hz: healthy on route, and the reroute decision follows the fix times and counts, not the rate. */
    @Test public void fixRatesFromHalfToFiveHertzBehaveAndRerouteTimingFollowsTimeAndCount() {
        for (double step : new double[] {2, 1, 0.5, 0.2}) {
            final double st = step;
            Agg a = sweep("fix every " + step + "s on route", 0, s -> gated(STRAIGHT, DriveVariants.generate(STRAIGHT,
                    DriveVariants.constantEvery(st, 20, 13.4, 150, 8, null), DriveVariants.noise().sigma(4).seed(s))));
            assertHealthy("fix every " + step, a, 96, 20);
        }
        // 2 Hz, 45 m off (a bigger sudden jump is rejected once by the gate as a teleport at this rate), accurate fixes: three fixes are there after 1 s but the 2 s accurate-confirmation time still applies
        Agg hz2 = sweep("offset 45m acc 10m at 2Hz", 5, s -> gated(STRAIGHT, DriveVariants.generate(STRAIGHT,
                DriveVariants.constantEvery(0.5, 20, 22, 40, 10, t -> t >= 5 ? 45 : 0), DriveVariants.noise().seed(s))));
        assertEquals(2.0, hz2.minReroute(), 0.001);
        assertEquals(2.0, hz2.maxReroute(), 0.001);
        Agg hz2ordinary = sweep("offset 45m acc 20m at 2Hz", 5, s -> gated(STRAIGHT, DriveVariants.generate(STRAIGHT,
                DriveVariants.constantEvery(0.5, 20, 22, 40, 20, t -> t >= 5 ? 45 : 0), DriveVariants.noise().seed(s))));
        assertEquals(3.0, hz2ordinary.minReroute(), 0.001);
        assertEquals(3.0, hz2ordinary.maxReroute(), 0.001);
        // one fix every 2 s: the time (2 s) is reached after two off fixes, but three fixes are needed: 4 s
        Agg slow = sweep("offset 60m acc 10m, one fix every 2s", 5, s -> gated(STRAIGHT, DriveVariants.generate(STRAIGHT,
                DriveVariants.constantEvery(2, 20, 22, 60, 10, t -> t >= 5 ? 60 : 0), DriveVariants.noise().sigma(3).seed(s))));
        assertEquals(0, slow.neverRerouted);
                assertTrue("re-route after " + slow.minReroute(), slow.minReroute() >= 4.0);
    }

    /** The match threshold is capped at 30 m however poor the reported accuracy: 36 m beside the route with 30 m accuracy is never matched. */
    @Test public void matchThresholdIsCappedAtThirtyMetres() {
        Agg near = sweep("offset 20m acc 30m sigma 3m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 30, 3, 20, 0, s)));
        Agg far = sweep("offset 36m acc 30m sigma 3m", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 30, 3, 36, 0, s)));
        assertTrue("20 m is inside the 30 m threshold and stays matched: " + near.minConfident, near.minConfident >= 0.9);
        assertTrue("36 m is outside the capped threshold: " + far.minConfident, far.minConfident <= 0.2);
    }

    /** 15 m/s at 22 m beside the route, then back: up to 4 s is held off the screen; 5 s or more re-routes. */
    @Test public void offsetDurationDecidesHoldVersusReroute() {
        for (int d : new int[] {1, 2, 3, 4, 5, 6, 8, 10, 15, 25}) {
            final int dd = d;
            Agg a = sweep("22m beside the route for " + d + "s at 15m/s", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 15, 6, 2, 22, dd, s)));
            assertTrue("held at most 5 fixes in a row, never longer (MAX_HOLD 4 s): " + a.maxLongestHeld, a.maxLongestHeld <= 5);
            assertTrue("a sustained loss is not held beyond the hold limit: suspended " + a.maxSuspended + " of " + a.maxLongestUnconfident,
                    a.maxSuspended >= a.maxLongestUnconfident - 5);
            if (d <= 4) {
                assertEquals("a brief loss never re-routes (d=" + d + ")", 0, a.falseReroutes);
                assertEquals("and is held off the screen (d=" + d + ")", 0, a.maxSuspended);
                assertTrue(a.maxLongestUnconfident >= d - 1);
            } else {
                assertEquals("a sustained loss always re-routes (d=" + d + ")", 0, a.neverRerouted);
            }
        }
    }

    /** The hold only helps fast cars within 60 m: slower than 8 m/s, or 70 m away, guidance is suspended at once. */
    @Test public void holdDoesNotApplyBelowEightMetresPerSecondOrBeyondSixtyMetres() {
        Agg slow = sweep("22m beside the route for 3s at 5m/s", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 5, 6, 2, 22, 3, s)));
        assertEquals("not held at walking-pace driving", slow.maxLongestUnconfident, slow.maxSuspended);
        assertTrue(slow.maxSuspended >= 2);
        Agg far = sweep("70m beside the route for 2s at 15m/s", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 15, 6, 2, 70, 2, s)));
        assertEquals("not held when far from the route", far.maxLongestUnconfident, far.maxSuspended);
        Agg fast = sweep("22m beside the route for 3s at 8.5m/s", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 8.5, 6, 2, 22, 3, s)));
        assertEquals(0, fast.maxSuspended);
    }

    @Test public void missingBearingDoesNotChangeHowQuicklyAParallelRoadIsCaught() {
        for (double off : new double[] {22, 60}) {
            final double o = off;
            Agg with = sweep("offset " + off + "m with bearing", 5, s -> gated(STRAIGHT, withOffset(STRAIGHT, 22, 6, 3, o, 0, s)));
            Agg without = sweep("offset " + off + "m without bearing", 5, s -> {
                List<Fix> v = withOffset(STRAIGHT, 22, 6, 3, o, 0, s);
                for (Fix q : v) q.bearing = Double.NaN;
                return gated(STRAIGHT, v);
            });
            assertEquals(0, without.neverRerouted);
            assertEquals(with.maxReroute(), without.maxReroute(), 1.0);
        }
    }

    /** A real U-turn: caught in 3 s with a bearing (wrong-way rule), 7-8 s without one (lost-match rule). */
    @Test public void aUTurnIsCaughtQuicklyWithBearingAndStillCaughtWithout() {
        for (boolean bearing : new boolean[] {true, false}) {
            final boolean b = bearing;
            Agg a = sweep("u-turn at 30s, bearing=" + bearing, 30, s -> {
                List<Fix> fx = DriveVariants.generate(STRAIGHT, DriveVariants.constant(20, 13.4, 60, 6, null), DriveVariants.noise().sigma(3).seed(s));
                double base = fx.get(30).trueAlong;
                for (int i = 31; i < fx.size(); i++) {
                    double along = base - (i - 30) * 13.4;
                    double[] pos = STRAIGHT.position(along, 0);
                    Random r = new Random(s * 100 + i);
                    Fix q = fx.get(i);
                    q.lat = DriveVariants.lat(pos[1] + r.nextGaussian() * 3);
                    q.lon = DriveVariants.lon(pos[0] + r.nextGaussian() * 3);
                    q.bearing = b ? 270 : Double.NaN;
                    q.trueAlong = along;
                }
                return gated(STRAIGHT, fx);
            });
            assertEquals(0, a.neverRerouted);
            assertTrue("u-turn re-route after " + a.maxReroute(), a.maxReroute() <= (bearing ? 4 : 9));
        }
    }

    // ---- 7. heading ------------------------------------------------------------------------------------------------

    static Agg headingNoise(double sigmaDegrees) {
        return sweep("heading noise sigma=" + sigmaDegrees + "deg", 0, s -> {
            Random r = new Random(s);
            List<Fix> v = onRoute(STRAIGHT, 13.4, 4, 8, s);
            for (Fix q : v) q.bearing = (90 + r.nextGaussian() * sigmaDegrees + 360) % 360;
            return gated(STRAIGHT, v);
        });
    }

    @Test public void headingNoiseUpToSixtyDegreesNeverReroutes() {
        double previous = 101;
        for (double sigma : new double[] {0, 10, 20, 30, 45, 60}) {
            Agg a = headingNoise(sigma);
            assertHealthy("heading sigma " + sigma, a, sigma <= 30 ? 97 : sigma <= 45 ? 93 : 85, 20);
            assertTrue("monotone: " + a.minConfident * 100 + " after " + previous, a.minConfident * 100 <= previous + 1.0);
            previous = a.minConfident * 100;
        }
    }

    /**
     * LIMITATION. A bearing that is essentially random (sigma 90 degrees) is taken at face value by the wrong-way rule and
     * the matcher's 100 degree filter; some runs falsely re-route and confidence drops to about 70%. Real devices
     * report a bearing accuracy that the engine uses to ignore bad bearings (not modelled here: fixes carry none).
     */
    @Test public void limitationRandomBearingCausesFalseWrongWayReroutes() {
        Agg a = headingNoise(90);
        assertTrue("limitation changed (" + a.falseReroutes + "/20), update the inventory", a.falseReroutes >= 2);
        assertTrue(a.minConfident * 100 < 80);
    }

    @Test public void missingBearingOnEveryRouteShapeIsFine() {
        for (Route route : new Route[] {STRAIGHT, DriveVariants.curved(), DriveVariants.turn90(), DriveVariants.crossing(), DriveVariants.hairpin()}) {
            for (double speed : new double[] {5, 13.4, 22}) {
                final Route rt = route;
                final double sp = speed;
                Agg a = sweep(route.name + " " + speed + "m/s no bearing", 0, s -> {
                    int seconds = (int) Math.min(200, (rt.total - 40) / sp);
                    return gated(rt, DriveVariants.generate(rt, DriveVariants.constant(20, sp, seconds, 8, null), DriveVariants.noise().sigma(4).noBearing().seed(s)));
                });
                assertHealthy(route.name + " " + speed + " no bearing", a, 96, 22);
            }
        }
    }

    // ---- 8. route shapes --------------------------------------------------------------------------------------------

    @Test public void curvedLoopTurnAndHairpinRoutesStayMatchedAtEverySpeed() {
        for (Route route : new Route[] {DriveVariants.curved(), DriveVariants.turn90(), DriveVariants.crossing(), DriveVariants.hairpin()}) {
            for (double speed : new double[] {5, 13.4, 22}) {
                final Route rt = route;
                final double sp = speed;
                Agg a = sweep(route.name + " " + speed + "m/s", 0, s -> gated(rt, onRoute(rt, sp, 4, 8, s)));
                assertHealthy(route.name + " " + speed, a, 96, 22);
                assertTrue(route.name + " ahead of the car by " + a.maxAhead, a.maxAhead <= 22);
            }
        }
        for (double gap : new double[] {10, 15, 20, 30}) {
            final double g = gap;
            Route h = DriveVariants.polyline("hairpin" + gap, 20, 0, 0, 600, 0, 600, g, 0, g);
            Agg a = sweep("hairpin legs " + gap + "m apart", 0, s -> gated(h, onRoute(h, 13.4, 4, 8, s)));
            assertHealthy("hairpin " + gap, a, 96, 22);
        }
    }

    @Test public void parallelRoadIsCaughtOnCurvesAndAfterTheTurnToo() {
        for (Route route : new Route[] {DriveVariants.curved(), DriveVariants.turn90()}) {
            final Route rt = route;
            Agg a = sweep("offset 30m on " + route.name, 5, s -> gated(rt, withOffset(rt, 13.4, 5, 3, 30, 0, s)));
            assertEquals(route.name, 0, a.neverRerouted);
            assertTrue(route.name + " re-route after " + a.maxReroute(), a.maxReroute() <= 6);
        }
    }

    // ---- 9. garbage values -----------------------------------------------------------------------------------------

    private static final float[] BAD_FLOATS = {Float.NaN, -1f, -1e9f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, 1e9f, 0f};
    private static final double[] BAD_DOUBLES = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e308, -1e308, 1e9, -1e9, 91, -91, 181};

    /** Every field of one fix in five replaced by garbage, in all combinations of field and value: no exception, with or without the gate. */
    @Test public void garbageValuesNeverThrowAndTheDriveRecoversAfterThem() {
        int cases = 0;
        for (boolean gate : new boolean[] {true, false}) {
            for (int field = 0; field < 5; field++) {
                int count = field < 2 ? BAD_DOUBLES.length : BAD_FLOATS.length;
                for (int v = 0; v < count; v++) {
                    List<Fix> fixes = onRoute(STRAIGHT, 13.4, 3, 8, 7);
                    for (int i = 10; i < fixes.size() - 40; i += 5) {
                        Fix q = fixes.get(i);
                        if (field == 0) q.lat = BAD_DOUBLES[v];
                        else if (field == 1) q.lon = BAD_DOUBLES[v];
                        else if (field == 2) q.accuracy = BAD_FLOATS[v];
                        else if (field == 3) q.speed = BAD_FLOATS[v];
                        else q.bearing = BAD_FLOATS[v];
                    }
                    Result r;
                    try {
                        r = DriveVariants.run(STRAIGHT, fixes, gate);
                    } catch (RuntimeException e) {
                        throw new AssertionError("threw for gate=" + gate + " field=" + field + " value index " + v + ": " + e, e);
                    }
                    assertTrue("progress never goes backwards (gate=" + gate + " field=" + field + " v=" + v + ")", r.maxBackwards <= 0.001);
                    assertTrue("progress stays on the route", r.finalAlong >= 0 && r.finalAlong <= STRAIGHT.total + 0.001);
                    cases++;
                    assertTrue("the clean tail is matched again (gate=" + gate + " field=" + field + " v=" + v + "): last confident at fix "
                            + r.lastConfidentFed + " of " + fixes.size(), r.lastConfidentFed >= fixes.size() - 3);
                    assertTrue("some fixes were confident (gate=" + gate + " field=" + field + " v=" + v + ")", r.confident > fixes.size() / 3);
                }
            }
        }
        assertEquals("cases run", 2 * (2 * BAD_DOUBLES.length + 3 * BAD_FLOATS.length), cases);
    }

    @Test public void garbageTimestampsNeverThrow() {
        long[] bad = {0, -1, Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE - 1, 1, 1000};
        for (boolean gate : new boolean[] {true, false}) {
            for (long t : bad) {
                List<Fix> fixes = onRoute(STRAIGHT, 13.4, 3, 8, 3);
                for (int i = 10; i < fixes.size(); i += 7) fixes.get(i).ms = t;
                try {
                    DriveVariants.run(STRAIGHT, fixes, gate);
                } catch (RuntimeException e) {
                    throw new AssertionError("threw for gate=" + gate + " time=" + t + ": " + e, e);
                }
            }
        }
    }

    @Test public void aWholeStreamOfGarbageNeverThrows() {
        Random r = new Random(42);
        for (int round = 0; round < 20; round++) {
            List<Fix> fixes = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                Fix q = new Fix();
                q.ms = r.nextInt(5) == 0 ? r.nextLong() : 1000 + i * 1000L + r.nextInt(3000) - 1500;
                q.lat = pick(r, BAD_DOUBLES, DriveVariants.lat(r.nextGaussian() * 500));
                q.lon = pick(r, BAD_DOUBLES, DriveVariants.lon(r.nextGaussian() * 500));
                q.accuracy = r.nextInt(4) == 0 ? BAD_FLOATS[r.nextInt(BAD_FLOATS.length)] : (float) (r.nextDouble() * 60);
                q.speed = r.nextInt(4) == 0 ? BAD_FLOATS[r.nextInt(BAD_FLOATS.length)] : (float) (r.nextDouble() * 40);
                q.bearing = r.nextInt(4) == 0 ? BAD_FLOATS[r.nextInt(BAD_FLOATS.length)] : r.nextDouble() * 360;
                fixes.add(q);
            }
            for (boolean gate : new boolean[] {true, false}) {
                try {
                    Result res = DriveVariants.run(STRAIGHT, fixes, gate);
                    assertTrue(res.maxBackwards <= 0.001);
                } catch (RuntimeException e) {
                    throw new AssertionError("threw in round " + round + " gate=" + gate + ": " + e, e);
                }
            }
        }
    }

    private static double pick(Random r, double[] bad, double normal) { return r.nextInt(4) == 0 ? bad[r.nextInt(bad.length)] : normal; }

    // ---- the matrix ------------------------------------------------------------------------------------------------

    /** Prints every measured row: java -cp "out;res" com.drivemate.app.FaultInjectionReplayTest */
    public static void main(String[] args) throws Exception {
        FaultInjectionReplayTest t = new FaultInjectionReplayTest();
        List<Method> methods = new ArrayList<>();
        for (Method m : FaultInjectionReplayTest.class.getDeclaredMethods()) if (m.isAnnotationPresent(Test.class)) methods.add(m);
        methods.sort((a, b) -> a.getName().compareTo(b.getName()));
        for (Method m : methods) {
            try { m.invoke(t); } catch (Exception e) { System.out.println("!! " + m.getName() + " failed: " + e.getCause()); }
        }
        List<String> keys = new ArrayList<>(MATRIX.keySet());
        Collections.sort(keys);
        for (String k : keys) System.out.println(String.format("%-62s %s", k, MATRIX.get(k)));
    }
}
