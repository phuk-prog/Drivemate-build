package com.drivemate.app;

/**
 * Frame-driven navigation motion independent of GPS callback frequency.
 *
 * GPS remains authoritative. For at most {@link #PREDICT_SECONDS} after a trustworthy fix,
 * the visible vehicle is projected along the *existing route* at the measured speed and
 * acceleration. It glides rather than hops: the shown position moves at the car's speed plus a
 * correction that closes any gap to the latest fix within {@link #CATCH_UP_SECONDS}, so a late
 * GPS fix (common: fixes arrive 0.9-1.6 s apart) neither stops the car nor makes it jump.
 * Speed, error and route-progress guards prevent multi-road jumps or unlimited
 * dead reckoning. Visual motion never changes route instructions or rerouting.
 *
 * Camera position, zoom and bearing are smoothed independently. Changes in the
 * next manoeuvre cannot force instantaneous zoom jumps or spinning.
 *
 * This class deliberately has no Android dependency and is unit tested.
 */
public final class SmoothFollowCamera {
    /** How long after a fix the car keeps moving on its own (covers late or skipped 1 Hz fixes). */
    public static final double PREDICT_SECONDS = 2.5;
    /** A gap between the shown car and the predicted position is closed over about this long. */
    public static final double CATCH_UP_SECONDS = 0.8;
    /** Further than this behind, the shown car is re-anchored instead of chasing. */
    public static final double REANCHOR_METRES = 60;
    /** From this far out a junction drives a continuous zoom-in and tilt, instead of stepped changes. */
    static final double APPROACH_GLIDE_METRES = 400;
    public static final class Frame {
        public final GeoMath.Point center;
        public final GeoMath.Point vehicle;
        public final double zoom;
        public final double bearing;
        public final double tilt;
        /** Actual approach-road direction, distinct from smoothed camera bearing. */
        public final double travelBearing;
        public final boolean predicted;
        /** Route distance (m) of the shown car: things on the route before this are behind it. */
        public final double along;
        Frame(GeoMath.Point center, GeoMath.Point vehicle, double zoom,
              double bearing, double tilt, double travelBearing, boolean predicted) {
            this(center, vehicle, zoom, bearing, tilt, travelBearing, predicted, Double.NaN);
        }
        Frame(GeoMath.Point center, GeoMath.Point vehicle, double zoom,
              double bearing, double tilt, double travelBearing, boolean predicted, double along) {
            this.along = along;
            this.center = center;
            this.vehicle = vehicle;
            this.zoom = zoom;
            this.bearing = bearing;
            this.tilt = tilt;
            this.travelBearing = travelBearing;
            this.predicted = predicted;
        }
    }

    private final RouteMotionIndex path;
    private long lastFrame = -1;
    private long lastFix = -1;
    private long lastAcceptedFix = -1;
    private long lastZoomTargetChange = -1;
    private long delayZoomOutUntil = -1;
    private double previouslyUpcoming = Double.NaN;
    private double measuredProgress;
    private double lastAnimatedProgress;
    private double centerAlong;
    private double metresPerSecond;
    /** Smoothed acceleration between fixes (m/s²), for the prediction. */
    private double accel;
    /** Route distance of the shown car; moves continuously, never backwards. */
    private double displayAlong = Double.NaN;
    private volatile Frame latest;
    private double nextUnconfirmedTurn = Double.POSITIVE_INFINITY;
    private double zoom = Double.NaN;
    private double zoomTarget = Double.NaN;
    private double bearing = Double.NaN;
    private double bearingTarget;
    private double tilt = Double.NaN;
    private double tiltTarget;
    private GeoMath.Point center;
    private GeoMath.Point vehicle;
    private GeoMath.Point vehicleFix;
    private boolean gpsConfident;
    private boolean roadSnap;
    private boolean offsetFollowing;
    private double lateralLatitude;
    private double lateralLongitude;
    private boolean northUp;
    private volatile boolean initialized;
    private long initializedAt;
    /** Until the first precise fix after Start (and at most this long), the view jumps straight to each new
     *  target instead of easing: a start on a weak fix (a car park) used to hold an in-between zoom and then
     *  zoom in about a second later (owner video, 29 Nov 2026; Waze goes straight to the driving view). */
    static final long STARTUP_SNAP_MS = 8000;

    public SmoothFollowCamera(RouteMotionIndex path) {
        if (path == null) throw new IllegalArgumentException("route is required");
        this.path = path;
    }

    /**
     * Called on each GPS fix (~1Hz), never from an animation frame.
     * routeProgress must be the validated route progress used by guidance.
     */
    public synchronized void onGps(GeoMath.Point filteredGps, double routeProgress,
                      double offRouteMetres, float accuracyMetres,
                      float speedMetresPerSecond, double junctionAheadMetres,
                      NavigationCamera.Frame desired, boolean northUp, long nowMs) {
        if (filteredGps == null || desired == null) return;
        this.northUp = northUp;
        lastFix = nowMs;
        nextUnconfirmedTurn = Math.max(0, junctionAheadMetres);
        double safeSpeed = Math.max(0, Math.min(45, speedMetresPerSecond));
        // Coarse but usable GPS (e.g. ±50m) can still advance the camera
        // along the verified route; only high-confidence fixes snap the car.
        boolean trustworthy = accuracyMetres <= 60 && offRouteMetres <= 75;
        gpsConfident = trustworthy;
        // Only snap the displayed car to TomTom geometry on a high-confidence
        // fix. Never use snapped position for actual routing decisions.
        // This applies when stopped too (lights, queues): a precise fix within a
        // lane-width or two of the route draws the car on the route line rather
        // than beside it.
        roadSnap = trustworthy && accuracyMetres <= 25 && offRouteMetres <= 23;
        offsetFollowing = trustworthy && offRouteMetres <= 50 && safeSpeed >= 1.5;
        vehicleFix = trustworthy ? filteredGps
                : (vehicle == null ? filteredGps : vehicle);
        if (!initialized) {
            measuredProgress = Math.max(0, Math.min(path.lengthMetres, routeProgress));
            lastAnimatedProgress = measuredProgress;
            displayAlong = measuredProgress;
            accel = 0;
            // Find the target centre once at GPS cadence. Animation frames
            // only use the immutable indexed route.
            centerAlong = Double.isFinite(desired.cameraCenterAlongMetres)
                    ? clamp(desired.cameraCenterAlongMetres, 0, path.lengthMetres)
                    : nearbyProgress(desired.center, measuredProgress);
            zoom = zoomTarget = clamp(desired.zoom, NavigationCamera.MIN_ZOOM, NavigationCamera.MAX_ZOOM);
            bearing = bearingTarget = northUp ? 0 : normalize(desired.roadBearingDegrees);
            tilt = tiltTarget = clamp(desired.tiltDegrees, 0, 60);
            center = desired.center;
            GeoMath.Point road = path.pointAt(measuredProgress);
            lateralLatitude = roadSnap ? 0 : filteredGps.lat - road.lat;
            lateralLongitude = roadSnap ? 0 : filteredGps.lon - road.lon;
            vehicle = roadSnap ? road : filteredGps;
            metresPerSecond = safeSpeed;
            previouslyUpcoming = junctionAheadMetres;
            lastZoomTargetChange = nowMs;
            lastAcceptedFix = trustworthy ? nowMs : -1;
            initializedAt = nowMs;
            initialized = true;
            return;
        }
        if (lastAcceptedFix < 0 && nowMs - initializedAt < STARTUP_SNAP_MS) {
            // Camera only (never the car position): take the newest view at once.
            zoom = zoomTarget = clamp(desired.zoom, NavigationCamera.MIN_ZOOM, NavigationCamera.MAX_ZOOM);
            tilt = tiltTarget = clamp(desired.tiltDegrees, 0, 60);
            bearing = bearingTarget = northUp ? 0 : normalize(desired.roadBearingDegrees);
            lastZoomTargetChange = nowMs;
        }

        if (!trustworthy) {
            // Do not move the camera on inaccurate or off-route fixes.
            // Freeze dead reckoning until an accurate fix arrives.
            metresPerSecond = 0;
            accel = 0;
            roadSnap = false;
            offsetFollowing = false;
            return;
        }
        double dt = lastAcceptedFix < 0 ? 1.0
                : Math.max(0.1, Math.min(8, (nowMs - lastAcceptedFix) / 1000.0));
        double maxGain = Math.max(18, safeSpeed * dt * 1.7 + 22);
        double measured = clamp(routeProgress, 0, path.lengthMetres);
        if (measured > measuredProgress + maxGain) measured = measuredProgress + maxGain;
        // Avoid GPS noise going backwards across a parallel road/roundabout.
        measured = Math.max(measuredProgress - 2, measured);
        // Only step backward by a couple of metres if the last predicted frame
        // didn't already progress further down the road.
        // The shown car glides towards this (frame()), so a fix behind the prediction slows it
        // briefly instead of pulling it back.
        measuredProgress = measured;
        // Smoothed acceleration from consecutive speeds (braking for a junction, pulling away).
        double a = clamp((safeSpeed - metresPerSecond) / dt, -3, 3);
        accel = dt > 4 ? 0 : accel * 0.5 + a * 0.5;
        lastAcceptedFix = nowMs;
        metresPerSecond = safeSpeed;
        GeoMath.Point road = path.pointAt(measuredProgress);
        lateralLatitude = roadSnap ? 0 : filteredGps.lat - road.lat;
        lateralLongitude = roadSnap ? 0 : filteredGps.lon - road.lon;
        centerAlong = Double.isFinite(desired.cameraCenterAlongMetres)
                    ? clamp(desired.cameraCenterAlongMetres, 0, path.lengthMetres)
                    : nearbyProgress(desired.center, measuredProgress);
        bearingTarget = northUp ? 0 : normalize(desired.roadBearingDegrees);
        tiltTarget = clamp(desired.tiltDegrees, 0, 60);

        if (Double.isFinite(previouslyUpcoming)
                && junctionAheadMetres > previouslyUpcoming + 135) {
            // A completed turn has handed us a more distant next manoeuvre:
            // hold close detail briefly before gradually zooming back out.
            delayZoomOutUntil = nowMs + 2200;
        }
        previouslyUpcoming = junctionAheadMetres;
        double candidate = clamp(desired.zoom, NavigationCamera.MIN_ZOOM, NavigationCamera.MAX_ZOOM);
        boolean urgentApproach = junctionAheadMetres < 175 && candidate > zoomTarget;
        boolean holdExpired = lastZoomTargetChange < 0
                || nowMs - lastZoomTargetChange >= 1700;
        // Closing on a junction the target follows every fix, so the zoom-in runs as one continuous glide
        // rather than a few separate steps; the frame loop below smooths it.
        boolean approaching = junctionAheadMetres < APPROACH_GLIDE_METRES;
        if (Math.abs(candidate - zoomTarget) >= (approaching ? 0.01 : 0.24)
                && (approaching || holdExpired || Math.abs(candidate - zoomTarget) > 0.95
                        || urgentApproach)) {
            // Wait for the immediate post-junction hold before zooming out.
            if (candidate >= zoomTarget || nowMs >= delayZoomOutUntil) {
                zoomTarget = candidate;
                lastZoomTargetChange = nowMs;
            }
        }
    }

    /** Estimate a camera centre's route progress without scanning every vertex. */
    private double nearbyProgress(GeoMath.Point point, double progress) {
        // The camera always looks ahead. Sample up to 1.2 km ahead of the car
        // in 25m steps, then refine around the nearest sample to 2m.
        double from = Math.max(0, progress - 100);
        double to = Math.min(path.lengthMetres, progress + 1500);
        double best = progress;
        double off = Double.POSITIVE_INFINITY;
        for (double d = from; d <= to; d += 25) {
            double gap = GeoMath.distance(path.pointAt(d), point);
            if (gap < off) { off = gap; best = d; }
        }
        double step = 2;
        from = Math.max(0, best - 25);
        to = Math.min(path.lengthMetres, best + 25);
        for (double d = from; d <= to; d += step) {
            double gap = GeoMath.distance(path.pointAt(d), point);
            if (gap < off) { off = gap; best = d; }
        }
        return best;
    }

    /**
     * Called from the UI frame clock. All elapsed-time maths is independent of
     * the actual frame rate: delayed or dropped frames cannot accelerate zoom.
     */
    public synchronized Frame frame(long nowMs) {
        if (!initialized) return null;
        double dt = lastFrame < 0 ? 0 : clamp((nowMs - lastFrame) / 1000.0, 0, 0.2);
        lastFrame = nowMs;
        double age = lastFix < 0 ? 100 : Math.max(0, (nowMs - lastFix) / 1000.0);
        // A stale GPS fix cannot propel the car across an unconfirmed junction.
        boolean extrapolating = gpsConfident && metresPerSecond >= 1.5 && age <= PREDICT_SECONDS;
        double t = Math.min(age, PREDICT_SECONDS);
        // Speed now from the last fix's speed and acceleration (never negative).
        double speedNow = extrapolating ? Math.max(0, metresPerSecond + accel * t) : 0;
        double travelled = extrapolating
                ? (speedNow > 0 ? (metresPerSecond + speedNow) / 2 * t
                        : metresPerSecond * metresPerSecond / (2 * Math.max(0.1, -accel))) : 0;
        double turnLimit = measuredProgress + Math.max(0, nextUnconfirmedTurn - 4);
        double target = clamp(Math.min(measuredProgress + Math.min(travelled, 80), turnLimit),
                0, path.lengthMetres);
        if (!Double.isFinite(displayAlong) || target - displayAlong > REANCHOR_METRES) {
            displayAlong = target;
        } else if (dt > 0) {
            // Glide: the car's own speed plus a correction that closes the gap within CATCH_UP_SECONDS.
            // Never backwards (a fix behind the prediction just slows the car for a moment).
            double rate = Math.max(0, speedNow + (target - displayAlong) / CATCH_UP_SECONDS);
            rate = Math.min(rate, speedNow * 1.6 + 6);
            double moved = displayAlong + rate * dt;
            displayAlong = Math.min(moved, Math.max(displayAlong, turnLimit));
        }
        displayAlong = clamp(displayAlong, 0, path.lengthMetres);
        double visualAlong = Math.max(lastAnimatedProgress, displayAlong);
        lastAnimatedProgress = visualAlong;
        GeoMath.Point wantedVehicle = vehicleFix;
        if (offsetFollowing || roadSnap) {
            // Preserve the measured lateral offset rather than falsely
            // snapping moderate-accuracy GPS to the centreline. The road
            // supplies only the short forward movement between real fixes.
            GeoMath.Point road = path.pointAt(visualAlong);
            wantedVehicle = new GeoMath.Point(
                    road.lat + lateralLatitude, road.lon + lateralLongitude);
        }
        if (wantedVehicle == null) wantedVehicle = vehicle;
        // Faster tracking at road speed, gentle smoothing when nearly stopped.
        double vehicleTau = metresPerSecond < 1.5 ? 0.60 : 0.22;
        vehicle = blend(vehicle, wantedVehicle, alpha(dt, vehicleTau));
        // The view moves with the shown car, including while it glides after a fix.
        double centrePredicted = Math.max(0, visualAlong - measuredProgress);
        GeoMath.Point wantedCenter = path.pointAt(
                clamp(centerAlong + centrePredicted, 0, path.lengthMetres));
        if (GeoMath.distance(center, wantedCenter) > 500) {
            // Re-anchor only on a recent accepted fix; never fly across a gap.
            if (gpsConfident && age <= PREDICT_SECONDS) center = wantedCenter;
            else wantedCenter = center;
        }
        double positionFraction = alpha(dt, 0.45);
        center = blend(center, wantedCenter, positionFraction);

        if (Double.isFinite(zoomTarget)) {
            double zoomDelta = zoomTarget - zoom;
            // Maximum 0.75 zoom levels/second, even after a long GPS outage.
            double maxRate = nextUnconfirmedTurn < APPROACH_GLIDE_METRES ? 1.1 : 0.75;
            double step = clamp(zoomDelta * alpha(dt, 1.55),
                    -maxRate * dt, maxRate * dt);
            if (Math.abs(zoomDelta) > 0.03) zoom += step;
        }

        // Smooth perspective separately from position, bearing and zoom.
        // A 20-degree/second cap prevents abrupt pitching near a junction.
        double tiltStep = clamp((tiltTarget - tilt) * alpha(dt, 0.8),
                -20 * dt, 20 * dt);
        if (Math.abs(tiltTarget - tilt) > 0.1) tilt += tiltStep;

        if (northUp) bearingTarget = 0;
        if (northUp || metresPerSecond > 1.3) {
            double yaw = shortestAngle(bearingTarget, bearing);
            double rotationSpeed = metresPerSecond < 4 ? 25 : 48;
            double step = clamp(yaw * alpha(dt, 0.85),
                    -rotationSpeed * dt, rotationSpeed * dt);
            if (Math.abs(yaw) > 0.35) bearing = normalize(bearing + step);
        }
        // Sample only the route *before* the unconfirmed junction so the
        // vehicle arrow cannot point down the exit before making the turn.
        double toTurn = Math.max(0, nextUnconfirmedTurn
                - Math.max(0, visualAlong - measuredProgress));
        double ahead = Math.min(toTurn, clamp(toTurn - 5, 0, 22));
        GeoMath.Point headingStart = path.pointAt(Math.max(0, visualAlong - 3));
        GeoMath.Point headingEnd = path.pointAt(
                Math.min(path.lengthMetres, visualAlong + ahead));
        double travelBearing = GeoMath.distance(headingStart, headingEnd) > 1
                ? GeoMath.bearingDegrees(headingStart, headingEnd)
                : path.bearingAt(visualAlong, 12);
        Frame out = new Frame(center, vehicle, zoom, bearing, tilt, travelBearing,
                extrapolating, visualAlong);
        latest = out;
        return out;
    }

    /** The last frame made (any thread), or null. */
    public Frame latest() { return latest; }

    public boolean initialized() { return initialized; }

    private static double alpha(double dt, double seconds) {
        return dt <= 0 ? 0 : 1 - Math.exp(-dt / seconds);
    }
    private static GeoMath.Point blend(GeoMath.Point a, GeoMath.Point b, double t) {
        if (a == null) return b;
        if (b == null) return a;
        return new GeoMath.Point(a.lat + (b.lat - a.lat) * t,
                a.lon + (b.lon - a.lon) * t);
    }
    private static double shortestAngle(double desired, double current) {
        return (desired - current + 540) % 360 - 180;
    }
    private static double normalize(double degrees) {
        return (degrees % 360 + 360) % 360;
    }
    private static double clamp(double n, double low, double high) {
        return Math.max(low, Math.min(high, n));
    }
}
