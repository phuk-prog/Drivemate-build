package com.drivemate.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Start of a trip, before the car is on the route: which way the route start is, and what the map should show.
 * Pure Java so it can be tested.
 *
 * Owner report (1 Dec 2026): the start screen said "GPS ready · join the route using road signs" with no car on
 * the map, so it was not clear where the route began or which way to go.
 */
final class RouteStartGuide {
    private RouteStartGuide() { }

    private static final String[] POINTS = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};

    /** Eight-point compass name for a bearing in degrees. */
    static String compass(double bearing) {
        if (!Double.isFinite(bearing)) return "";
        int i = (int) Math.round((((bearing % 360) + 360) % 360) / 45.0) % 8;
        return POINTS[i];
    }

    /** Name of the road the route starts on: the first instruction that names one, or "". */
    static String startRoad(List<TomTomApi.Instruction> instructions) {
        if (instructions == null) return "";
        for (TomTomApi.Instruction i : instructions) {
            if (i == null) continue;
            String s = i.street == null ? "" : i.street.trim();
            if (!s.isEmpty()) return s;
            if (i.routeOffsetMetres > 400) break;
        }
        return "";
    }

    /** Close enough to treat the car as at the route start (no direction needed). */
    static final double AT_START_METRES = 25;

    /**
     * The start-screen line, e.g. "Head north-east to Hollywood Way · 120 yd", or "Start on Hollywood Way" when
     * the car is already at the start.
     */
    static String line(GeoMath.Point car, GeoMath.Point start, String road, boolean metric) {
        String r = road == null || road.trim().isEmpty() ? "" : road.trim();
        if (car == null || start == null) return r.isEmpty() ? "Drive to the start of the route" : "Drive to " + r;
        double d = GeoMath.distance(car, start);
        if (d <= AT_START_METRES) return r.isEmpty() ? "Start along the highlighted route" : "Start on " + r;
        String dir = compass(GeoMath.bearingDegrees(car, start));
        return "Head " + dir + " to " + (r.isEmpty() ? "the route" : r) + " · " + NavigationUnits.displayDistance(d, metric);
    }

    /** Route kept in view past its start, so the first direction of travel shows too. */
    static final double START_CONTEXT_METRES = 150;

    /** Points the start view frames: the car, the route start, and the first stretch of the route. */
    static List<GeoMath.Point> frame(GeoMath.Point car, List<GeoMath.Point> route) {
        List<GeoMath.Point> out = new ArrayList<>();
        if (car != null) out.add(car);
        if (route == null || route.isEmpty()) return out;
        out.add(route.get(0));
        double run = 0;
        for (int i = 1; i < route.size(); i++) {
            run += GeoMath.distance(route.get(i - 1), route.get(i));
            out.add(route.get(i));
            if (run >= START_CONTEXT_METRES) break;
        }
        return out;
    }

    static String upper(String s) { return s == null ? "" : s.toUpperCase(Locale.UK); }
}
