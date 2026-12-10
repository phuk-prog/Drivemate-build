package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

/** Remaining time follows the road ahead (slow sections, traffic delay) and traffic is only trusted while fresh. */
public class TravelTimeAndTrafficTest {
    private static final long MINUTE = 60_000L;

    private static RouteTiming clear() {   // 10 km, 10 minutes, steady
        return new RouteTiming(new double[]{0, 5000, 10000}, new double[]{0, 300, 600});
    }
    private static RouteTiming withJam() { // same road, but 4-6 km takes 8 minutes instead of 2
        return new RouteTiming(new double[]{0, 4000, 6000, 10000}, new double[]{0, 240, 720, 960});
    }

    @Test public void timeLeftNeverIncreasesAsYouDrive() {
        RouteTiming t = withJam();
        long previous = Long.MAX_VALUE;
        for (double along = 0; along <= 10000; along += 50) {
            long left = t.remainingSeconds(along);
            assertTrue("at " + along, left <= previous);
            previous = left;
        }
        assertEquals(0, t.remainingSeconds(10000));
        assertEquals(0, t.remainingSeconds(12000));
    }

    @Test public void atTheStartTheWholeTripRemains() {
        assertEquals(600, clear().remainingSeconds(0));
        assertEquals(960, withJam().remainingSeconds(-5));
    }

    @Test public void trafficAheadAddsItsDelayToEveryPointBeforeIt() {
        for (double along : new double[]{0, 1000, 3999}) {
            assertTrue("at " + along, withJam().remainingSeconds(along) > clear().remainingSeconds(along));
        }
    }

    @Test public void onceThroughTheJamTheDelayIsGone() {
        // 8 km in, the jam is behind: 2 km to go takes the same 120 s on either version of the road.
        assertEquals(120, withJam().remainingSeconds(8000));
        assertEquals(clear().remainingSeconds(8000), withJam().remainingSeconds(8000));
    }

    @Test public void aJamStillAheadKeepsItsOwnLongTime() {
        // Entering the jam at 4 km: 720 s remain (8 minutes of jam, then 4 km more), not a share of the average.
        assertEquals(720, withJam().remainingSeconds(4000));
        assertEquals(480, withJam().remainingSeconds(5000));
    }

    @Test public void arrivalTimeIsNowPlusTimeLeft() {
        long now = 1_000_000L;
        long eta = now + withJam().remainingSeconds(2000) * 1000L;   // 840 s left at 2 km
        assertEquals(now + 840_000L, eta);
    }

    @Test public void liveTrafficIsTrustedForEightMinutesOnly() {
        long fetched = 10 * MINUTE;
        assertTrue(TrafficTimingPolicy.fresh(true, fetched, fetched));
        assertTrue(TrafficTimingPolicy.fresh(true, fetched, fetched + 8 * MINUTE));
        assertFalse(TrafficTimingPolicy.fresh(true, fetched, fetched + 8 * MINUTE + 1));
        assertFalse(TrafficTimingPolicy.fresh(true, fetched, fetched - 1));   // from the future
        assertFalse(TrafficTimingPolicy.fresh(true, 0, fetched));             // never fetched
    }

    @Test public void aRouteWithoutATrafficSourceNeverClaimsLiveTraffic() {
        assertFalse(TrafficTimingPolicy.fresh(false, 1000, 2000));
        assertEquals("Estimate · no live traffic", TrafficTimingPolicy.label(false, 1000, 2000));
    }

    @Test public void theTrafficLabelSaysHowOldTheEstimateIs() {
        assertEquals("Traffic estimate · updated just now", TrafficTimingPolicy.label(true, MINUTE, MINUTE + 30_000));
        assertEquals("Traffic estimate · updated 3 min ago", TrafficTimingPolicy.label(true, MINUTE, 4 * MINUTE + 1000));
        assertEquals("Traffic outdated · ETA estimated", TrafficTimingPolicy.label(true, MINUTE, 20 * MINUTE));
    }

    @Test public void aSummaryOnlyRouteSpreadsTimeEvenlyAndInventsNoTraffic() {
        RouteTiming t = RouteTiming.proportional(8000, 960);
        assertEquals(960, t.remainingSeconds(0));
        assertEquals(480, t.remainingSeconds(4000));
        assertEquals(0, t.remainingSeconds(8000));
    }

    @Test(expected = IllegalArgumentException.class) public void aTimingThatGoesBackwardsIsRefused() {
        new RouteTiming(new double[]{0, 100, 200}, new double[]{0, 90, 60});
    }

    @Test(expected = IllegalArgumentException.class) public void aTimingThatDoesNotStartAtZeroIsRefused() {
        new RouteTiming(new double[]{5, 100}, new double[]{0, 90});
    }
}
