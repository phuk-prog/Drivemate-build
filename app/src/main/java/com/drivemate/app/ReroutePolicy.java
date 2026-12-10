package com.drivemate.app;

/**
 * When to recalculate after leaving the route. Pure Java so it can be tested.
 *
 * Mainstream navigation apps reroute a few seconds after the car is clearly
 * off the route. DriveMate used to wait for 90 m off route for 12 s, and then
 * kept the old route unless the new start was over 90 m from it, so in town a
 * wrong turn often never produced a new route.
 */
public final class ReroutePolicy {
    /** Off-route fixes need at least this accuracy to count. */
    public static final float MAX_ACCURACY_METRES = 50f;
    /** Minimum gap between reroute attempts and route requests. */
    public static final long MIN_ATTEMPT_GAP_MS = 8_000L;
    public static final long MIN_REQUEST_GAP_MS = 6_000L;

    private ReroutePolicy() { }

    /** Distance from the route that counts as off it: 40 m, more for poor GPS (max 75 m). */
    public static double offRouteMetres(float accuracyMetres) {
        float accuracy = Float.isFinite(accuracyMetres) ? Math.max(0, accuracyMetres) : 100f;
        return Math.max(40, Math.min(75, accuracy * 1.5));
    }

    /** Whether one fix is clearly off the route. */
    public static boolean offRoute(double offRouteMetres, float accuracyMetres) {
        return Float.isFinite(accuracyMetres) && accuracyMetres >= 0 && accuracyMetres <= MAX_ACCURACY_METRES
                && Double.isFinite(offRouteMetres) && offRouteMetres > offRouteMetres(accuracyMetres);
    }

    /** Off route long enough to reroute: 3 s when moving (about three 1 Hz fixes), 8 s when slow or stopped. */
    public static boolean confirmed(long offSinceMs, long nowMs, float speedMps) {
        return confirmed(offSinceMs, nowMs, speedMps, false);
    }

    public static final long MOVING_CONFIRM_MS = 3_000L;
    /** Off-route fixes needed as well as the time: a few confirmed fixes, not one stray reading. */
    public static final int MOVING_CONFIRM_FIXES = 3, WRONG_WAY_CONFIRM_FIXES = 2;

    /** Both the time and the number of separate off-route fixes. */
    public static boolean confirmed(long offSinceMs, long nowMs, float speedMps, boolean wrongWay, int offFixes) {
        return confirmed(offSinceMs, nowMs, speedMps, wrongWay, offFixes, Float.NaN);
    }

    /** Fixes this accurate (or better) shorten the moving confirmation from 3 s to 2 s: the reading is trustworthy. */
    public static final float ACCURATE_CONFIRM_METRES = 15f;
    public static final long ACCURATE_CONFIRM_MS = 2_000L;

    /** As above, and a clearly accurate fix confirms a normal (not wrong-way) departure sooner. */
    public static boolean confirmed(long offSinceMs, long nowMs, float speedMps, boolean wrongWay, int offFixes, float accuracyMetres) {
        boolean wrongMoving = wrongWay && Float.isFinite(speedMps) && speedMps >= WRONG_WAY_MIN_SPEED_MPS;
        int fixes = wrongMoving ? WRONG_WAY_CONFIRM_FIXES : MOVING_CONFIRM_FIXES;
        if (offFixes < fixes) return false;
        boolean moving = Float.isFinite(speedMps) && speedMps >= 3f;
        if (!wrongMoving && moving && Float.isFinite(accuracyMetres) && accuracyMetres >= 0 && accuracyMetres <= ACCURATE_CONFIRM_METRES)
            return offSinceMs > 0 && nowMs - offSinceMs >= ACCURATE_CONFIRM_MS;
        return confirmed(offSinceMs, nowMs, speedMps, wrongWay);
    }

    /** Driving the opposite way along the route is clear sooner: 2 s. */
    public static final long WRONG_WAY_CONFIRM_MS = 2_000L;
    public static final double WRONG_WAY_DEGREES = 135;
    /**
     * A turn-round is caught from 2.5 m/s (about 5 mph), not only from 3 m/s, so a slow U-turn does not wait
     * 8 s. Below 3 m/s the heading must be a clearer reversal (150 degrees) so shunting and reversing, which
     * also give an opposite GPS bearing, do not trigger a reroute.
     */
    public static final float WRONG_WAY_MIN_SPEED_MPS = 2.5f;
    public static final double WRONG_WAY_SLOW_DEGREES = 150;

    public static boolean confirmed(long offSinceMs, long nowMs, float speedMps, boolean wrongWay) {
        boolean moving = Float.isFinite(speedMps) && speedMps >= 3f;
        boolean wrongMoving = wrongWay && Float.isFinite(speedMps) && speedMps >= WRONG_WAY_MIN_SPEED_MPS;
        long need = wrongMoving ? WRONG_WAY_CONFIRM_MS : moving ? MOVING_CONFIRM_MS : 8_000L;
        return offSinceMs > 0 && nowMs - offSinceMs >= need;
    }

    /** Travelling against the route direction at speed (e.g. after turning round). Needs a real bearing. */
    public static boolean wrongWay(double routeBearing, double travelBearing, float speedMps) {
        if (!Double.isFinite(routeBearing) || !Double.isFinite(travelBearing)
                || !Float.isFinite(speedMps) || speedMps < WRONG_WAY_MIN_SPEED_MPS) return false;
        double d = Math.abs(((travelBearing - routeBearing) % 360 + 540) % 360 - 180);
        return d >= (speedMps < 3f ? WRONG_WAY_SLOW_DEGREES : WRONG_WAY_DEGREES);
    }

    /** How long the position may fail to match the route, while driving with good GPS, before it counts as off it. */
    public static final long LOST_MATCH_MS = 4_000L;
    public static final long RECOVERY_TIMEOUT_MS = 15_000L;

    /**
     * Off the route even when it is still near some other part of it (a road beside a later stretch, a loop):
     * good GPS, moving, and no confident match to where the car should be for {@link #LOST_MATCH_MS}.
     * Only after the trip has been on the route once (joining has its own rules).
     */
    public static boolean lostMatch(long uncertainSinceMs, long nowMs, float speedMps, float accuracyMetres,
                                    boolean confirmedOnRouteBefore) {
        return confirmedOnRouteBefore && uncertainSinceMs > 0 && nowMs - uncertainSinceMs >= LOST_MATCH_MS
                && Float.isFinite(speedMps) && speedMps >= 3f
                && Float.isFinite(accuracyMetres) && accuracyMetres <= 25f;
    }

    /** Retry gap: 8 s with no failure, then 16 s after the first, 32 s after the second, 60 s (cap) after that. */
    public static long retryGapMs(int failures) {
        if (failures <= 0) return MIN_ATTEMPT_GAP_MS;
        return Math.min(60_000L, MIN_ATTEMPT_GAP_MS << Math.min(failures, 3));
    }

    /**
     * Still "joining" a new route but driving away from where it starts (e.g. the route begins behind the car):
     * moving, and the start has got this much further away since the car was nearest to it.
     */
    public static final double JOIN_AWAY_METRES = 35;
    public static boolean leavingJoin(boolean joining, float speedMps, double startDistance, double nearestStartDistance) {
        return joining && Float.isFinite(speedMps) && speedMps >= 3f
                && Double.isFinite(startDistance) && Double.isFinite(nearestStartDistance)
                && startDistance - nearestStartDistance >= JOIN_AWAY_METRES;
    }

    /**
     * Just after a reroute the new route was planned from the car, so guidance starts at once when the car is on
     * it, even before the matcher is fully confident (no "join the route" pause).
     */
    public static boolean carriesOnAfterReroute(boolean rerouted, double offRouteMetres, double alongMetres,
                                                float accuracyMetres, boolean poorAccuracy) {
        return rerouted && !poorAccuracy && Float.isFinite(accuracyMetres) && accuracyMetres <= MAX_ACCURACY_METRES
                && Double.isFinite(offRouteMetres) && offRouteMetres <= offRouteMetres(accuracyMetres)
                && Double.isFinite(alongMetres) && alongMetres >= 0;
    }

    /** Heading to plan a reroute with: the fix's own bearing when usable, else the recent track. */
    public static double planningBearing(boolean hasBearing, double bearing, boolean hasBearingAccuracy,
                                         float bearingAccuracyDegrees, float speedMps, double trackBearing) {
        boolean moving = Float.isFinite(speedMps) && speedMps >= 2f;
        if (moving && hasBearing && Double.isFinite(bearing)
                && (!hasBearingAccuracy || Float.isFinite(bearingAccuracyDegrees) && bearingAccuracyDegrees >= 0 && bearingAccuracyDegrees <= 60)) return bearing;
        return moving && Double.isFinite(trackBearing) ? trackBearing : Double.NaN;
    }

    public static boolean mayRequest(long nowMs, long lastAttemptMs, long lastRequestMs, int failures) {
        return nowMs - lastAttemptMs >= retryGapMs(failures)
                && nowMs - lastRequestMs >= MIN_REQUEST_GAP_MS;
    }

    /** Rate limit so a bad signal can't hammer the routing API. */
    public static boolean mayRequest(long nowMs, long lastAttemptMs, long lastRequestMs) {
        return nowMs - lastAttemptMs >= MIN_ATTEMPT_GAP_MS
                && nowMs - lastRequestMs >= MIN_REQUEST_GAP_MS;
    }
}
