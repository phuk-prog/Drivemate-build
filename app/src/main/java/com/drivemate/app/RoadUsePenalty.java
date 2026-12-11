package com.drivemate.app;

import org.json.JSONObject;

/**
 * Search-only cost for roads a car should use to reach a place on them, not as a shortcut. It changes which route
 * is chosen, never the travel time shown to the driver ({@link DmTileEngine.State#real} keeps the real seconds).
 * <ul>
 * <li>Service roads (car parks, yards, access roads) are searched no faster than {@link #SERVICE_SEARCH_KMH} (the
 * OSRM car profile's service speed) and living streets no faster than {@link #LIVING_STREET_SEARCH_KMH}, even when a
 * posted maxspeed would make them as fast as a street.</li>
 * <li>Residential and unclassified roads cost {@link #MINOR_FACTOR} times their time, a mild preference for main
 * roads on through journeys that still lets a route use a short side street.</li>
 * <li>Bus streets ({@code bus} or {@code psv = designated}, with no explicit car permission): searched at
 * {@link #BUS_STREET_FACTOR} times their cost, so they are used only when the destination is on one.</li>
 * </ul>
 * Found by the navigation ladder (Drivemate-build lab/navigation/LADDER.md, rung 1): DriveMate was the only engine
 * cutting through a car-park road tagged 30 mph, a bus street and residential side streets between main roads.
 */
final class RoadUsePenalty {
    static final double SERVICE_SEARCH_KMH = 15.0;
    static final double MINOR_FACTOR = 1.0;
    static final double LIVING_STREET_SEARCH_KMH = 10.0;
    static final double BUS_STREET_FACTOR = 10.0;
    /** No penalty: {minimum search seconds per metre, cost factor}. */
    static final double[] NONE = {0.0, 1.0};

    private RoadUsePenalty() { }

    /** The penalty profile of a road from its OSM tags; {@link #NONE} when tags are missing. */
    static double[] profile(JSONObject tags) {
        if (tags == null) return NONE;
        return profile(tags.optString("highway"), tags.optString("bus"), tags.optString("psv"),
                tags.optString("access"), tags.optString("vehicle"), tags.optString("motor_vehicle"),
                tags.optString("motorcar"));
    }

    static double[] profile(String highway, String bus, String psv, String access, String vehicle,
                            String motorVehicle, String motorcar) {
        double kmh = "service".equals(highway) ? SERVICE_SEARCH_KMH
                : "living_street".equals(highway) ? LIVING_STREET_SEARCH_KMH : 0.0;
        double minSecondsPerMetre = kmh > 0 ? 3.6 / kmh : 0.0;
        double factor = ("residential".equals(highway) || "unclassified".equals(highway)) ? MINOR_FACTOR : 1.0;
        if (busStreet(bus, psv, access, vehicle, motorVehicle, motorcar)) factor *= BUS_STREET_FACTOR;
        return minSecondsPerMetre == 0.0 && factor == 1.0 ? NONE : new double[]{minSecondsPerMetre, factor};
    }

    static boolean busStreet(String bus, String psv, String access, String vehicle, String motorVehicle,
                             String motorcar) {
        if (!"designated".equals(bus) && !"designated".equals(psv)) return false;
        for (String v : new String[]{motorcar, motorVehicle, vehicle, access}) {
            if (carAllowed(v)) return false;
        }
        return true;
    }

    private static boolean carAllowed(String v) {
        return "yes".equals(v) || "permissive".equals(v) || "destination".equals(v) || "designated".equals(v);
    }

    /** Search seconds for an edge with these real seconds and metres. */
    static double apply(double[] profile, double seconds, double metres) {
        return Math.max(seconds, metres * profile[0]) * profile[1];
    }
}
