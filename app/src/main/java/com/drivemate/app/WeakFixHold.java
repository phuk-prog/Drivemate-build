package com.drivemate.app;

/**
 * One or two off-line fixes at speed (a slip road beside a motorway, a viaduct, a tunnel mouth) are usually GPS noise.
 * This keeps the last good guidance on screen for a few seconds instead of flashing "position uncertain". A sustained
 * loss, a poor-accuracy fix, a far-off fix or an active re-route still suspends guidance, and the re-route decision
 * itself is made elsewhere (ReroutePolicy), so this only affects what is drawn. Pure Java so it can be unit tested.
 */
final class WeakFixHold {
    static final float MIN_SPEED_MPS = 8f;
    static final double MAX_OFF_ROUTE_METRES = 60;
    static final long MAX_HOLD_MS = 4000;
    private long sinceMs = -1;

    /** True to keep the current guidance on screen for this unconfident fix. */
    boolean hold(boolean guidanceConfirmed, boolean rerouting, boolean fresh, boolean hasSpeed, float speedMps,
                 NavigationMatch.Reason reason, double offRouteMetres, long nowMs) {
        boolean eligible = guidanceConfirmed && !rerouting && fresh && hasSpeed && speedMps >= MIN_SPEED_MPS
                && (reason == NavigationMatch.Reason.OUTSIDE_WINDOW || reason == NavigationMatch.Reason.AMBIGUOUS)
                && offRouteMetres <= MAX_OFF_ROUTE_METRES;
        if (!eligible) {
            sinceMs = -1;
            return false;
        }
        if (sinceMs < 0) sinceMs = nowMs;
        return nowMs - sinceMs <= MAX_HOLD_MS;
    }

    /** Call when a fix is confidently matched again. */
    void reset() { sinceMs = -1; }
}
