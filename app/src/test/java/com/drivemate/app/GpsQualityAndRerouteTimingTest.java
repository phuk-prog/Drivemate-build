package com.drivemate.app;

import static org.junit.Assert.*;

import com.drivemate.app.FixQualityPolicy.Reason;
import com.drivemate.app.FixQualityPolicy.Sample;
import org.junit.Test;

/**
 * Low and bad GPS, and how quickly a wrong turn is caught. Pure Java: every number here is a rule the driver
 * feels (a poor fix must not send the car off the road, a real wrong turn must be caught in a few seconds).
 */
public class GpsQualityAndRerouteTimingTest {
    private static final double LAT = 53.40, LON = -2.20;

    private static Sample fix(double northMetres, long timeMs, float accuracy, int source) {
        return new Sample(LAT + northMetres / 111_000.0, LON, timeMs, accuracy, source);
    }
    private static Sample gps(double northMetres, long timeMs, float accuracy) {
        return fix(northMetres, timeMs, accuracy, FixQualityPolicy.SOURCE_GPS);
    }

    // ---- fix quality: low and bad GPS ----

    @Test public void goodFixesAreUsed() {
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5), gps(10, 1000, 8)));
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(null, gps(0, 0, 20)));
    }

    @Test public void aPoorFixRightAfterAGoodOneIsHeldBack() {
        assertEquals(Reason.POOR_ACCURACY, FixQualityPolicy.decide(gps(0, 0, 5), gps(10, 2000, 70)));
        assertEquals(Reason.POOR_ACCURACY, FixQualityPolicy.decide(gps(0, 0, 5), gps(10, 4999, 80)));
    }

    @Test public void aPoorFixIsUsedOnceTheGoodOnesHaveGoneQuiet() {
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5), gps(40, 5000, 70)));
    }

    @Test public void aVeryPoorFixIsOnlyAFallbackAfterTenSeconds() {
        assertEquals(Reason.POOR_ACCURACY, FixQualityPolicy.decide(gps(0, 0, 5), gps(40, 9000, 95)));
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5), gps(100, 10_000, 95)));
    }

    @Test public void aFixWorseThanOneHundredMetresIsNeverUsed() {
        assertEquals(Reason.TOO_POOR, FixQualityPolicy.decide(gps(0, 0, 5), gps(10, 60_000, 150)));
        assertEquals(Reason.TOO_POOR, FixQualityPolicy.decide(gps(0, 0, 5), gps(10, 1000, 101)));
    }

    @Test public void theFirstFixMustBeUsableToo() {
        assertEquals(Reason.FIRST_FIX_TOO_POOR, FixQualityPolicy.decide(null, gps(0, 0, 120)));
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(null, gps(0, 0, 100)));
    }

    @Test public void aJumpAcrossTownIsRejectedButAReacquireAfterAGapIsAllowed() {
        assertEquals(Reason.TELEPORT, FixQualityPolicy.decide(gps(0, 0, 5), gps(2500, 1000, 5)));
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5), gps(2500, 31_000, 5)));
    }

    @Test public void normalMotorwaySpeedIsNotATeleport() {
        // 70 mph = 31 m/s
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5), gps(31, 1000, 5)));
    }

    @Test public void brokenFixesAreRejected() {
        assertEquals(Reason.MISSING, FixQualityPolicy.decide(gps(0, 0, 5), null));
        assertEquals(Reason.INVALID_ACCURACY, FixQualityPolicy.decide(gps(0, 0, 5), gps(1, 1000, -1)));
        assertEquals(Reason.INVALID_ACCURACY, FixQualityPolicy.decide(gps(0, 0, 5), gps(1, 1000, Float.NaN)));
        assertEquals(Reason.INVALID_COORDINATE, FixQualityPolicy.decide(gps(0, 0, 5),
                new Sample(Double.NaN, LON, 1000, 5, true)));
        assertEquals(Reason.INVALID_COORDINATE, FixQualityPolicy.decide(gps(0, 0, 5),
                new Sample(91, LON, 1000, 5, true)));
    }

    @Test public void oldAndRepeatedFixesAreRejected() {
        assertEquals(Reason.STALE_OR_DUPLICATE, FixQualityPolicy.decide(gps(0, 5000, 5), gps(1, 5000, 5)));
        assertEquals(Reason.STALE_OR_DUPLICATE, FixQualityPolicy.decide(gps(0, 5000, 5), gps(1, 4000, 5)));
    }

    @Test public void aNetworkFixDoesNotOverrideFreshSatelliteFixes() {
        assertEquals(Reason.LOWER_RANK_SOURCE, FixQualityPolicy.decide(gps(0, 0, 5),
                fix(10, 3000, 30, FixQualityPolicy.SOURCE_NETWORK)));
        // once GPS has been quiet for eight seconds the network fix may be used
        assertEquals(Reason.ACCEPTED, FixQualityPolicy.decide(gps(0, 0, 5),
                fix(10, 9000, 30, FixQualityPolicy.SOURCE_NETWORK)));
    }

    // ---- off route: poor GPS never causes a reroute ----

    @Test public void theOffRouteDistanceGrowsWithPoorAccuracyButIsCapped() {
        assertEquals(40, ReroutePolicy.offRouteMetres(5), 0.001);
        assertEquals(45, ReroutePolicy.offRouteMetres(30), 0.001);
        assertEquals(75, ReroutePolicy.offRouteMetres(60), 0.001);
        assertEquals(75, ReroutePolicy.offRouteMetres(Float.NaN), 0.001);
        assertEquals(75, ReroutePolicy.offRouteMetres(500), 0.001);
    }

    @Test public void aClearlyOffRouteGoodFixCounts() {
        assertTrue(ReroutePolicy.offRoute(80, 10));
        assertFalse(ReroutePolicy.offRoute(30, 10));
    }

    @Test public void aPoorFixNeverTriggersAReroute() {
        assertFalse(ReroutePolicy.offRoute(500, 51));
        assertFalse(ReroutePolicy.offRoute(500, 120));
        assertFalse(ReroutePolicy.offRoute(500, Float.NaN));
        assertFalse(ReroutePolicy.offRoute(500, -1));
        assertFalse(ReroutePolicy.offRoute(Double.NaN, 10));
    }

    // ---- how quick a reroute is decided ----

    @Test public void aDriverMovingOnAnAccurateFixIsRerouteReadyInTwoSeconds() {
        assertFalse(ReroutePolicy.confirmed(1000, 2999, 12f, false, 3, 10f));
        assertTrue(ReroutePolicy.confirmed(1000, 3000, 12f, false, 3, 10f));
    }

    @Test public void aMovingDriverOnAnOrdinaryFixNeedsThreeSeconds() {
        assertFalse(ReroutePolicy.confirmed(1000, 3999, 12f, false, 3, 30f));
        assertTrue(ReroutePolicy.confirmed(1000, 4000, 12f, false, 3, 30f));
    }

    @Test public void tooFewOffRouteFixesNeverConfirm() {
        assertFalse(ReroutePolicy.confirmed(1000, 60_000, 12f, false, 2, 10f));
        assertFalse(ReroutePolicy.confirmed(1000, 60_000, 12f, false, 0, 10f));
    }

    @Test public void aStandingCarWaitsEightSecondsBeforeRerouting() {
        assertFalse(ReroutePolicy.confirmed(1000, 8999, 0f, false, 5, 10f));
        assertTrue(ReroutePolicy.confirmed(1000, 9000, 0f, false, 5, 10f));
    }

    @Test public void drivingBackTheWrongWayIsCaughtInTwoFixesAndTwoSeconds() {
        assertTrue(ReroutePolicy.wrongWay(0, 180, 10f));
        assertFalse(ReroutePolicy.confirmed(1000, 2999, 10f, true, 2, 20f));
        assertTrue(ReroutePolicy.confirmed(1000, 3000, 10f, true, 2, 20f));
        assertFalse(ReroutePolicy.confirmed(1000, 3000, 10f, true, 1, 20f));
    }

    @Test public void aSlowUTurnIsCaughtFromTwoAndAHalfMetresPerSecond() {
        assertFalse(ReroutePolicy.wrongWay(0, 180, 2.0f));
        assertTrue(ReroutePolicy.wrongWay(0, 180, 2.6f));
        assertFalse(ReroutePolicy.wrongWay(0, 140, 2.7f));   // slow needs a near-complete turn round
        assertTrue(ReroutePolicy.wrongWay(0, 160, 2.7f));
    }

    @Test public void wrongWayNeedsKnownBearings() {
        assertFalse(ReroutePolicy.wrongWay(Double.NaN, 180, 10f));
        assertFalse(ReroutePolicy.wrongWay(0, Double.NaN, 10f));
        assertFalse(ReroutePolicy.wrongWay(0, 180, Float.NaN));
    }

    @Test public void theTimeToDecideKeepsTheCarCloseToTheTurnItMissed() {
        // 30 mph = 13.4 m/s: the longest wait is 3 s (moving), so at most about 40 m past the missed turn.
        double metresAtThirty = 13.4 * (ReroutePolicy.MOVING_CONFIRM_MS / 1000.0);
        assertTrue(metresAtThirty < 45);
        assertTrue(ReroutePolicy.ACCURATE_CONFIRM_MS <= 2000);
        assertTrue(ReroutePolicy.WRONG_WAY_CONFIRM_MS <= 2000);
        assertTrue(ReroutePolicy.MOVING_CONFIRM_MS <= 3000);
    }

    // ---- losing the route, retrying, carrying on ----

    @Test public void theRouteIsDeclaredLostOnlyWhenMovingWithAGoodFix() {
        assertTrue(ReroutePolicy.lostMatch(1000, 5000, 10f, 10f, true));
        assertFalse(ReroutePolicy.lostMatch(1000, 4999, 10f, 10f, true));      // too soon
        assertFalse(ReroutePolicy.lostMatch(1000, 9000, 1f, 10f, true));       // not moving
        assertFalse(ReroutePolicy.lostMatch(1000, 9000, 10f, 40f, true));      // poor fix: do not guess
        assertFalse(ReroutePolicy.lostMatch(1000, 9000, 10f, 10f, false));     // never confirmed on the route
    }

    @Test public void retriesBackOffAndNeverExceedOneMinute() {
        assertEquals(8_000, ReroutePolicy.retryGapMs(0));
        assertEquals(16_000, ReroutePolicy.retryGapMs(1));
        assertEquals(32_000, ReroutePolicy.retryGapMs(2));
        assertEquals(60_000, ReroutePolicy.retryGapMs(3));
        assertEquals(60_000, ReroutePolicy.retryGapMs(50));
    }

    @Test public void requestsAreRateLimitedEvenWhenAttemptsAreAllowed() {
        assertFalse(ReroutePolicy.mayRequest(10_000, 0, 5_000, 0));    // 5 s since the last request
        assertTrue(ReroutePolicy.mayRequest(10_000, 0, 3_000, 0));
        assertFalse(ReroutePolicy.mayRequest(10_000, 5_000, 0, 0));    // 5 s since the last attempt
        assertFalse(ReroutePolicy.mayRequest(20_000, 5_000, 0, 1));    // backing off after one failure
        assertTrue(ReroutePolicy.mayRequest(21_000, 5_000, 0, 1));
    }

    @Test public void aNewRouteIsOnlyTrustedWhenThePositionIsGoodAndOnIt() {
        assertTrue(ReroutePolicy.carriesOnAfterReroute(true, 5, 100, 10f, false));
        assertFalse(ReroutePolicy.carriesOnAfterReroute(true, 5, 100, 10f, true));    // poor accuracy flag
        assertFalse(ReroutePolicy.carriesOnAfterReroute(true, 500, 100, 10f, false)); // still off it
        assertFalse(ReroutePolicy.carriesOnAfterReroute(false, 5, 100, 10f, false));
        assertFalse(ReroutePolicy.carriesOnAfterReroute(true, 5, 100, 80f, false));
    }

    @Test public void theRerouteStartsFromTheDirectionOfTravelOnlyWhenItIsTrusted() {
        assertEquals(90, ReroutePolicy.planningBearing(true, 90, true, 10f, 10f, 45), 0.001);
        assertEquals(45, ReroutePolicy.planningBearing(true, 90, true, 90f, 10f, 45), 0.001);   // unreliable bearing: use the track
        assertTrue(Double.isNaN(ReroutePolicy.planningBearing(true, 90, true, 10f, 0.5f, 45))); // not moving: no direction
    }
}
