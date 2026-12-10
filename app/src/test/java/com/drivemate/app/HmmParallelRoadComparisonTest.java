package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Random;
import org.junit.Test;

/**
 * Quality-lab B05: the route-only {@link NavigationMatch} against a map-aware HMM prototype on the SAME synthetic
 * parallel-road traces as {@link ParallelRoadMatchTest}. Test-only code: the prototype is not used by the app.
 *
 * The prototype is a two-state forward filter (on the route / on the parallel road beside it) with a Gaussian
 * emission on lateral distance and a small switch probability per second. It needs the parallel road's geometry,
 * which a route-only matcher does not have. "Wrong-carriageway seconds" counts fixes taken on the parallel road
 * for which the method still says the car is on the route.
 */
public class HmmParallelRoadComparisonTest {
    static final double SWITCH = 0.005, DECIDE = 0.9;

    static final class Result { int wrongRoute, wrongHmm; double hmmDecidedAt = Double.NaN; int hmmFalseOnRoute; }

    /** One drive: 5 s joining on the route, then up to 40 s at lateralMetres beside it (0 = stays on the route). */
    static Result drive(double lateral, double noise, float accuracy, float speed, long seed) {
        List<GeoMath.Point> route = ParallelRoadMatchTest.route();
        NavigationMatch m = new NavigationMatch(route);
        Random r = new Random(seed);
        double mLon = ParallelRoadMatchTest.METRES_PER_DEG_LAT * Math.cos(Math.toRadians(ParallelRoadMatchTest.LAT));
        double pOnParallel = 0.01;           // prior: just joined the route
        Result res = new Result();
        for (int s = 0; s < 45; s++) {
            double lat = s < 5 ? 0 : lateral;
            double north = lat + r.nextGaussian() * noise, east = 20 + s * speed + r.nextGaussian() * noise;
            GeoMath.Point gps = new GeoMath.Point(ParallelRoadMatchTest.LAT + north / ParallelRoadMatchTest.METRES_PER_DEG_LAT,
                    ParallelRoadMatchTest.LON + east / mLon);
            NavigationMatch.State st = m.match(gps, accuracy, speed, 90, 1000L + s * 1000L);
            // HMM: predict, then weight by how well each road explains the lateral distance.
            double sigma = Math.max(3.0, accuracy * 0.5);
            double predP = pOnParallel * (1 - SWITCH) + (1 - pOnParallel) * SWITCH;
            double eR = Math.exp(-0.5 * Math.pow(north / sigma, 2)), eP = Math.exp(-0.5 * Math.pow((north - lateral) / sigma, 2));
            pOnParallel = predP * eP / (predP * eP + (1 - predP) * eR + 1e-300);
            if (s < 5) continue;
            boolean onParallel = lateral != 0;
            if (onParallel && st.confident) res.wrongRoute++;
            if (onParallel && pOnParallel <= 0.5) res.wrongHmm++;
            if (onParallel && Double.isNaN(res.hmmDecidedAt) && pOnParallel >= DECIDE) res.hmmDecidedAt = s - 5;
            if (!onParallel && pOnParallel >= DECIDE) res.hmmFalseOnRoute++;
        }
        return res;
    }

    @Test public void onRouteTracesAreNeverCalledParallelByTheHmm() {
        for (long seed = 1; seed <= 20; seed++) assertEquals("seed " + seed, 0, drive(0, 4, 8f, 13.4f, seed).hmmFalseOnRoute);
    }

    /** Good GPS, a road 25 m away: both methods stop calling it the route at once (zero wrong-carriageway seconds beyond the join lag). */
    @Test public void closeParallelRoadGoodGpsBothMethodsAgree() {
        int route = 0, hmm = 0;
        for (long seed = 1; seed <= 20; seed++) { Result x = drive(25, 3, 5f, 22f, seed); route += x.wrongRoute; hmm += x.wrongHmm;
            assertTrue("seed " + seed + " hmm decided " + x.hmmDecidedAt, x.hmmDecidedAt <= 2); }
        System.out.println("B05 25 m/good GPS: wrong-carriageway fixes route-only=" + route + " hmm=" + hmm + " (of 20 drives)");
        assertTrue("route-only wrong seconds " + route, route <= 20 * 2);
        assertTrue("hmm wrong seconds " + hmm, hmm <= 20 * 2);
    }

    /** Poor GPS, a road 15 m away: the HMM separates it from accumulated evidence within seconds; route-only keeps calling it the route far longer. */
    @Test public void poorGpsCloseParallelRoadIsSeparatedByTheHmmFarSooner() {
        int routeWrong = 0, hmmWrong = 0, hmmDecided = 0; double sum = 0, worst = 0;
        for (long seed = 1; seed <= 20; seed++) {
            Result x = drive(15, 6, 15f, 22f, seed);
            routeWrong += x.wrongRoute; hmmWrong += x.wrongHmm;
            if (!Double.isNaN(x.hmmDecidedAt)) { hmmDecided++; sum += x.hmmDecidedAt; worst = Math.max(worst, x.hmmDecidedAt); }
        }
        System.out.println("B05 15 m/poor GPS (20 drives x 40 s on the parallel road): wrong-carriageway fixes route-only=" + routeWrong
                + " hmm=" + hmmWrong + "; hmm decided " + hmmDecided + "/20, mean " + sum / Math.max(1, hmmDecided) + " s, worst " + worst + " s");
        assertEquals(20, hmmDecided);
        assertTrue("worst hmm decision " + worst, worst <= 12);
        assertTrue("hmm " + hmmWrong + " should be far fewer than route-only " + routeWrong, hmmWrong * 4 <= routeWrong);
    }
}
