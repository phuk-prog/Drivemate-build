package com.drivemate.app;

import org.json.JSONObject;

/**
 * Time a car spends waiting at signals, crossings and sharp turns, added to the travel time shown to the driver.
 * Route choice is NOT affected (the search still uses road seconds only), so this changes ETAs, never routes.
 *
 * Without it the engine time is length / posted speed, i.e. a car that never slows for a junction. On the
 * navigation ladder (rung 2, same roads for every engine) that made DriveMate's ETA 20-30 % shorter than OSRM,
 * Valhalla and GraphHopper, which all charge for junctions.
 *
 * The values are engineering estimates, not measurements, and are meant to be replaced by values fitted to
 * recorded drives. They are deliberately modest and are NOT fitted to any other engine.
 * <ul>
 * <li>Signalised junction, {@link #SIGNAL_SECONDS}: Webster's uniform delay d = C(1-g/C)^2 / (2(1-(g/C)x)) with a
 * typical urban cycle C = 80 s, g/C = 0.5 and flow ratio x = 0.5 gives about 13 s per vehicle with no queue; 12 s.</li>
 * <li>Signal-controlled pedestrian crossing, {@link #CROSSING_SIGNAL_SECONDS}: it only stops traffic when called
 * (assumed in about a third of passes, red about 12 s).</li>
 * <li>Zebra crossing, {@link #ZEBRA_SECONDS}: an occasional yield.</li>
 * <li>Turns of 60 degrees or more, {@link #RIGHT_TURN_SECONDS}/{@link #LEFT_TURN_SECONDS}: slowing to turn, and in
 * the UK waiting for a gap in oncoming traffic when turning right. Slighter bends cost nothing.</li>
 * </ul>
 * Several tagged nodes of one junction (a signal node plus the crossing nodes on its arms) count once per kind
 * within {@link #MERGE_METRES} along the route.
 */
final class RouteDelays {
    static final double SIGNAL_SECONDS = 12;
    static final double CROSSING_SIGNAL_SECONDS = 4;
    static final double ZEBRA_SECONDS = 2;
    static final double RIGHT_TURN_SECONDS = 5;
    static final double LEFT_TURN_SECONDS = 3;
    static final double TURN_DEGREES = 60;
    static final double MERGE_METRES = 30;
    /** Metres each side of a junction used to measure its turn angle, so tiny kinks in the geometry are not turns. */
    static final double TURN_ARM_METRES = 12;

    static final int NONE = 0, SIGNAL = 1, CROSSING_SIGNAL = 2, ZEBRA = 3;

    private RouteDelays() { }

    /** The kind of delay a roadside node causes, from its OSM tags (null tags: none). */
    static int kind(JSONObject tags) {
        if (tags == null) return NONE;
        String highway = tags.optString("highway"), crossing = tags.optString("crossing");
        if ("traffic_signals".equals(highway)) return SIGNAL;
        if ("crossing".equals(highway)) {
            if ("traffic_signals".equals(crossing) || "yes".equals(tags.optString("crossing:signals"))) return CROSSING_SIGNAL;
            if ("zebra".equals(crossing) || "marked".equals(crossing) || "uncontrolled".equals(crossing)
                    || "zebra".equals(tags.optString("crossing_ref"))) return ZEBRA;
        }
        return NONE;
    }

    static double seconds(int kind) {
        return kind == SIGNAL ? SIGNAL_SECONDS : kind == CROSSING_SIGNAL ? CROSSING_SIGNAL_SECONDS
                : kind == ZEBRA ? ZEBRA_SECONDS : 0;
    }

    /** Delay for a turn of this many degrees (positive = right, as {@link TurnPenalty#turnDegrees}). */
    static double turnSeconds(double degrees) {
        if (!Double.isFinite(degrees) || Math.abs(degrees) < TURN_DEGREES) return 0;
        return degrees > 0 ? RIGHT_TURN_SECONDS : LEFT_TURN_SECONDS;
    }
}
