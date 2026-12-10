package com.drivemate.app;

/**
 * Which point a route is planned from. The smoothed vehicle position is steadier
 * than a raw fix, but only while it still agrees with the raw fix.
 */
public final class RerouteStart {
    private RerouteStart() { }

    /** Use the smoothed point only when it lies within this distance of the raw fix. */
    public static final double MAX_DIFFERENCE_METRES = 30;

    public static GeoMath.Point choose(GeoMath.Point raw, GeoMath.Point smoothed) {
        if (raw == null) return smoothed;
        if (smoothed == null) return raw;
        return GeoMath.distance(raw, smoothed) <= MAX_DIFFERENCE_METRES ? smoothed : raw;
    }

    /** Seconds a reroute usually takes, and the furthest the planning point is moved ahead. */
    public static final double LEAD_SECONDS = 2.5, MAX_LEAD_METRES = 50;

    /**
     * Where the car will be when a reroute arrives: moved ahead along its direction of travel by about the
     * calculation time, so the new route does not begin behind the car (owner report, 1 Dec 2026). Kept short so
     * it stays on the road the car is on; unchanged when slow or the direction is unknown.
     */
    public static GeoMath.Point ahead(GeoMath.Point start, double bearing, double speedMps) {
        if (start == null || !Double.isFinite(bearing) || !Double.isFinite(speedMps) || speedMps < 5) return start;
        double metres = Math.min(MAX_LEAD_METRES, speedMps * LEAD_SECONDS), rad = Math.toRadians(bearing);
        double lat = start.lat + Math.cos(rad) * metres / 111320.0;
        double lon = start.lon + Math.sin(rad) * metres / (111320.0 * Math.max(.15, Math.cos(Math.toRadians(start.lat))));
        return new GeoMath.Point(lat, lon);
    }
}
