package com.drivemate.app;

/**
 * The spoken road warnings, decided in one place for both the navigation screen (MainActivity) and background
 * navigation (DetachedNavigation), so the two can no longer drift apart (owner request, 1 Dec 2026). Each method
 * returns what to say, or null; a non-null answer also marks it as said in the shared session state.
 * Pure Java so it can be tested.
 */
final class DriveAnnouncements {
    private DriveAnnouncements() { }

    static final String SPEED_CHECK = "Check your speed. You may be above the mapped speed limit.";
    /** No warning this close to the next turn: the turn instruction comes first. */
    static final double SPEED_CHANGE_TURN_GAP = 65, ROADSIDE_TURN_GAP = 100, SPEED_CHECK_TURN_GAP = 300, TRAFFIC_TURN_GAP = 300;
    static final double TRAFFIC_AHEAD_METRES = 450;

    /** The single heads-up about a speed limit change about 500 yd ahead. */
    static String speedChange(RoadGuidanceSnapshot roads, double along, double untilTurn, boolean metric, SpeedChangeAwareness state) {
        if (roads == null || roads.change == null || state == null || !(untilTurn > SPEED_CHANGE_TURN_GAP)) return null;
        String phrase = SpeedChangeAwareness.phrase(roads.change, roads.limit == null ? -1 : roads.limit.kmh, roads.change.offset - along,
                RoadTestDisplayPolicy.atTurn(roads.change.offset, along, untilTurn), metric);
        if (phrase.isEmpty() || !state.shouldAnnounce(roads.change)) return null;
        return phrase;
    }

    /** A camera, crossing or traffic calming ahead (never plain traffic lights; puffin and toucan crossings are banner-only), once each, while moving. */
    static String roadside(RoadGuidanceSnapshot roads, double along, double untilTurn, float speedMps, boolean metric, RouteRoadsideAwareness state) {
        if (roads == null || roads.roadside == null || state == null || !(untilTurn > ROADSIDE_TURN_GAP) || !(speedMps > 1.5f)) return null;
        if (!RouteRoadsideAwareness.speaks(roads.roadside.label) || !state.announce(roads.roadside)) return null;
        return roads.roadside.label + " ahead in " + NavigationUnits.spokenDistance(roads.roadside.offset - along, metric) + ". Check road conditions.";
    }

    /** Reported traffic or roadworks starting within about 450 m. */
    static String traffic(RoadGuidanceSnapshot roads, double along, double untilTurn, long now, NavigationSpeechState state) {
        RouteIntelligence.TrafficSection t = roads == null ? null : roads.traffic;
        if (t == null || state == null || !(t.start > along) || t.start - along > TRAFFIC_AHEAD_METRES || !(untilTurn > TRAFFIC_TURN_GAP)) return null;
        return state.trafficWarning(t.start, now) ? t.label() + " reported ahead. Check road conditions." : null;
    }

    /**
     * Free driving (no trip): the same single heads-up as on a route, for a limit change ahead on the road being
     * driven, once per change point and only within about 500 yd; nothing is said when the new limit starts.
     * @param lastNode the change point already announced (returned value replaces it when something is said)
     */
    static String freeDriveChange(int currentKmh, int nextKmh, double aheadMetres, long node, long lastNode, boolean metric) {
        if (node == lastNode || nextKmh <= 0 || !Double.isFinite(aheadMetres) || aheadMetres < 0
                || aheadMetres > SpeedChangeAwareness.ANNOUNCE_METRES) return null;
        return SpeedChangeAwareness.phrase(new SpeedChangeAwareness.Change(aheadMetres, nextKmh), currentKmh, aheadMetres, false, metric);
    }

    /** Over the mapped limit (with the driver's tolerance), away from a turn, rate-limited. */
    static String speedCheck(boolean overLimit, double untilTurn, long now, NavigationSpeechState state) {
        return overLimit && untilTurn > SPEED_CHECK_TURN_GAP && state != null && state.speedWarning(now) ? SPEED_CHECK : null;
    }
}
