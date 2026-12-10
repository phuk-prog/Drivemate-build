package com.drivemate.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Stops after the destination currently being navigated to (multi-stop trips, Phase 3.3). Guidance always
 * works on one destination at a time, so a trip is a queue of single legs: on arrival at a stop the driver is
 * offered the next one. Pure Java so the queue rules can be unit tested.
 */
final class TripStops {
    /** Stops after the current destination. */
    static final int MAX_LATER = 4;
    /** A new stop closer than this to the current destination or an already queued stop is the same place. */
    static final double SAME_PLACE_METRES = 40;

    private final List<TomTomApi.Destination> later = new ArrayList<>();

    enum Add { ADDED, DUPLICATE, FULL }

    /** Adds a stop after the current destination (or the last queued stop). */
    Add add(TomTomApi.Destination current, TomTomApi.Destination stop) {
        if (stop == null || stop.point == null) return Add.DUPLICATE;
        if (current != null && current.point != null && GeoMath.distance(current.point, stop.point) < SAME_PLACE_METRES) return Add.DUPLICATE;
        for (TomTomApi.Destination d : later) if (GeoMath.distance(d.point, stop.point) < SAME_PLACE_METRES) return Add.DUPLICATE;
        if (later.size() >= MAX_LATER) return Add.FULL;
        later.add(stop);
        return Add.ADDED;
    }

    boolean hasNext() { return !later.isEmpty(); }
    int size() { return later.size(); }
    TomTomApi.Destination peek() { return later.isEmpty() ? null : later.get(0); }
    /** The next stop, removed from the queue; null when none. */
    TomTomApi.Destination pop() { return later.isEmpty() ? null : later.remove(0); }
    void clear() { later.clear(); }
    List<TomTomApi.Destination> snapshot() { return new ArrayList<>(later); }

    /** "2 more stops after this: A, then B". Empty when none. */
    String summary() {
        if (later.isEmpty()) return "";
        StringBuilder s = new StringBuilder(later.size() == 1 ? "1 more stop after this: " : later.size() + " more stops after this: ");
        for (int i = 0; i < later.size(); i++) s.append(i == 0 ? "" : ", then ").append(later.get(i).title);
        return s.toString();
    }

    /** Only a completed arrival continues the trip; ending guidance or choosing another destination drops the stops. */
    static boolean offerContinue(boolean arrived, boolean hasNext) { return arrived && hasNext; }
}
