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
 * recorded drives. They are NOT fitted to any other engine. Their only external anchor is the DfT travel-time
 * statistics for England (local 'A' roads, 2022-2025): urban A roads average about 17 mph over the whole day
 * including congestion, so a no-traffic ETA must come out above that and below the speed limit. A first set
 * (signal 12 s from Webster's uniform delay for a 50 % green, crossing 4 s, right turn 5 s) gave a mean of 14 mph on
 * the 20 ladder rung 2 routes, i.e. slower than congested reality, so these are the lower values used for
 * well-coordinated urban signals (about 5 s average control delay at light flow).
 * <ul>
 * <li>Signalised junction, {@link #SIGNAL_SECONDS}.</li>
 * <li>Signal-controlled pedestrian crossing, {@link #CROSSING_SIGNAL_SECONDS}: only stops traffic when called.</li>
 * <li>Zebra crossing, {@link #ZEBRA_SECONDS}: an occasional yield.</li>
 * <li>Turns of 60 degrees or more, {@link #RIGHT_TURN_SECONDS}/{@link #LEFT_TURN_SECONDS}: slowing to turn, and in
 * the UK waiting for a gap in oncoming traffic when turning right. Slighter bends cost nothing.</li>
 * </ul>
 * A signalled crossing within {@link #MERGE_METRES} of a signal is part of the same junction and costs nothing extra;
 * several tagged nodes of one kind within that distance count once.
 */
final class RouteDelays {
    static final double SIGNAL_SECONDS = 5;
    static final double CROSSING_SIGNAL_SECONDS = 2;
    static final double ZEBRA_SECONDS = 1;
    static final double RIGHT_TURN_SECONDS = 3;
    static final double LEFT_TURN_SECONDS = 2;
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
