package com.drivemate.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class ReroutePolicyTest {
    @Test public void stoppedCarDoesNotReuseOldTravelDirection() {
        assertTrue(Double.isNaN(ReroutePolicy.planningBearing(false,0,false,0,0,180)));
        assertEquals(180,ReroutePolicy.planningBearing(true,90,true,Float.NaN,10,180),0);
        assertFalse(ReroutePolicy.offRoute(80,-1));
        assertFalse(ReroutePolicy.offRoute(Double.POSITIVE_INFINITY,8));
    }

    @Test public void fortyMetresOffWithGoodGpsCountsAsOffRoute() {
        assertTrue(ReroutePolicy.offRoute(45, 8));
        assertFalse(ReroutePolicy.offRoute(35, 8));
    }

    @Test public void poorGpsNeedsMoreDistanceAndVeryPoorGpsNeverCounts() {
        assertFalse(ReroutePolicy.offRoute(55, 40));   // threshold 60 m at 40 m accuracy
        assertTrue(ReroutePolicy.offRoute(65, 40));
        assertFalse(ReroutePolicy.offRoute(500, 80));  // too inaccurate to trust
        assertFalse(ReroutePolicy.offRoute(500, Float.NaN));
    }

    @Test public void confirmsAfterThreeSecondsMovingOrEightStopped() {
        assertFalse(ReroutePolicy.confirmed(10_000, 12_999, 10));
        assertTrue(ReroutePolicy.confirmed(10_000, 13_000, 10));
        assertFalse(ReroutePolicy.confirmed(10_000, 15_000, 1));
        assertTrue(ReroutePolicy.confirmed(10_000, 18_000, 1));
        assertFalse(ReroutePolicy.confirmed(0, 99_000, 10));
    }

    @Test public void rateLimitsRequests() {
        assertTrue(ReroutePolicy.mayRequest(100_000, 90_000, 92_000));
        assertFalse(ReroutePolicy.mayRequest(100_000, 95_000, 70_000));
        assertFalse(ReroutePolicy.mayRequest(100_000, 70_000, 96_000));
    }

    @Test public void wrongWayConfirmsInTwoSecondsWhenMoving() {
        assertTrue(ReroutePolicy.confirmed(1000, 3000, 12f, true));
        assertFalse(ReroutePolicy.confirmed(1000, 2500, 12f, true));
        // Not moving: the quick rule does not apply.
        assertFalse(ReroutePolicy.confirmed(1000, 3000, 1f, true));
        // The three-argument form is unchanged.
        assertFalse(ReroutePolicy.confirmed(1000, 3000, 12f));
    }

    @Test public void wrongWayDetection() {
        assertTrue(ReroutePolicy.wrongWay(0, 180, 10f));
        assertTrue(ReroutePolicy.wrongWay(10, 200, 10f));
        assertFalse(ReroutePolicy.wrongWay(0, 90, 10f));
        assertFalse(ReroutePolicy.wrongWay(0, 180, 1f));
        assertFalse(ReroutePolicy.wrongWay(Double.NaN, 180, 10f));
        assertFalse(ReroutePolicy.wrongWay(0, Double.NaN, 10f));
    }

    @Test public void retryBacksOffAfterFailures() {
        assertEquals(8_000, ReroutePolicy.retryGapMs(0));
        assertEquals(16_000, ReroutePolicy.retryGapMs(1));
        assertEquals(32_000, ReroutePolicy.retryGapMs(2));
        assertEquals(60_000, ReroutePolicy.retryGapMs(3));
        assertEquals(60_000, ReroutePolicy.retryGapMs(30));
    }

    @Test public void mayRequestRespectsBackoff() {
        assertTrue(ReroutePolicy.mayRequest(100_000, 0, 0, 0));
        assertFalse(ReroutePolicy.mayRequest(15_000, 0, 0, 1));    // needs 16 s
        assertTrue(ReroutePolicy.mayRequest(16_000, 0, 0, 1));
    }

    @Test public void lostMatchCountsAsOffRouteAfterFourSecondsOfGoodGps() {
        assertFalse(ReroutePolicy.lostMatch(1_000, 4_999, 10f, 8f, true));
        assertTrue(ReroutePolicy.lostMatch(1_000, 5_000, 10f, 8f, true));
    }

    @Test public void lostMatchNeedsMovingGoodGpsAndAnEarlierMatch() {
        assertFalse(ReroutePolicy.lostMatch(1_000, 30_000, 2f, 8f, true));    // crawling
        assertFalse(ReroutePolicy.lostMatch(1_000, 30_000, 10f, 40f, true));  // poor GPS
        assertFalse(ReroutePolicy.lostMatch(1_000, 30_000, 10f, 8f, false));  // still joining the route
        assertFalse(ReroutePolicy.lostMatch(0, 30_000, 10f, 8f, true));       // matching fine
    }

    @Test public void needsSeveralOffRouteFixesNotJustTime() {
        assertFalse(ReroutePolicy.confirmed(10_000, 20_000, 12f, false, 2));
        assertTrue(ReroutePolicy.confirmed(10_000, 13_000, 12f, false, 3));
        assertTrue(ReroutePolicy.confirmed(10_000, 12_000, 12f, true, 2));
        assertFalse(ReroutePolicy.confirmed(10_000, 12_000, 12f, true, 1));
    }

    @Test public void drivingAwayFromANewRouteStartEndsJoining() {
        assertTrue(ReroutePolicy.leavingJoin(true, 12f, 160, 110));
        assertFalse(ReroutePolicy.leavingJoin(true, 12f, 130, 110));   // not far enough yet
        assertFalse(ReroutePolicy.leavingJoin(true, 1f, 200, 110));    // parked, walking to the car
        assertFalse(ReroutePolicy.leavingJoin(false, 12f, 200, 110));
    }

    @Test public void guidanceCarriesOnAtOnceAfterAReroute() {
        assertTrue(ReroutePolicy.carriesOnAfterReroute(true, 12, 30, 8f, false));
        assertFalse(ReroutePolicy.carriesOnAfterReroute(false, 12, 30, 8f, false));
        assertFalse(ReroutePolicy.carriesOnAfterReroute(true, 80, 30, 8f, false));
        assertFalse(ReroutePolicy.carriesOnAfterReroute(true, 12, 30, 8f, true));
    }

    @Test public void planningBearingFallsBackToTheTrack() {
        assertEquals(90, ReroutePolicy.planningBearing(true, 90, true, 45f, 10f, 270), 0);
        assertEquals(270, ReroutePolicy.planningBearing(true, 90, true, 80f, 10f, 270), 0);
        assertEquals(270, ReroutePolicy.planningBearing(false, Double.NaN, false, 0f, 10f, 270), 0);
        assertTrue(Double.isNaN(ReroutePolicy.planningBearing(false, Double.NaN, false, 0f, 10f, Double.NaN)));
    }

    @Test public void slowTurnRoundIsCaughtFromTwoAndAHalfMetresPerSecond() {
        // A clear reversal at 2.5-3 m/s counts; a sideways heading or a slower speed does not.
        assertTrue(ReroutePolicy.wrongWay(0, 180, 2.6f));
        assertTrue(ReroutePolicy.wrongWay(0, 155, 2.6f));
        assertFalse(ReroutePolicy.wrongWay(0, 140, 2.6f));   // below 3 m/s needs 150 degrees
        assertTrue(ReroutePolicy.wrongWay(0, 140, 3.5f));    // at 3 m/s and above 135 is enough
        assertFalse(ReroutePolicy.wrongWay(0, 180, 2.0f));   // reversing / shunting speeds are ignored
        assertTrue(ReroutePolicy.confirmed(1000, 3000, 2.6f, true, 2));
        assertFalse(ReroutePolicy.confirmed(1000, 2500, 2.6f, true, 2));
    }

    @Test public void accurateFixesConfirmADepartureInTwoSeconds() {
        // Three fixes at 12 m/s, 10 m accuracy: two seconds are enough.
        assertTrue(ReroutePolicy.confirmed(10_000, 12_000, 12f, false, 3, 10f));
        assertFalse(ReroutePolicy.confirmed(10_000, 11_999, 12f, false, 3, 10f));
        // Less accurate, or unknown accuracy: the three-second rule still applies.
        assertFalse(ReroutePolicy.confirmed(10_000, 12_000, 12f, false, 3, 20f));
        assertFalse(ReroutePolicy.confirmed(10_000, 12_000, 12f, false, 3, Float.NaN));
        assertTrue(ReroutePolicy.confirmed(10_000, 13_000, 12f, false, 3, 20f));
        // The fix count is still required, and slow driving still waits 8 s.
        assertFalse(ReroutePolicy.confirmed(10_000, 12_000, 12f, false, 2, 10f));
        assertFalse(ReroutePolicy.confirmed(10_000, 15_000, 1f, false, 3, 10f));
        assertTrue(ReroutePolicy.confirmed(10_000, 18_000, 1f, false, 3, 10f));
    }
}
