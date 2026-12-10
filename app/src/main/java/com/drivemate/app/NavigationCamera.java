package com.drivemate.app;

import java.util.List;

/**
 * Route-aware navigation camera planner. The driver and the upcoming junction
 * must both remain in the usable viewport between the top guidance overlay
 * and the bottom controls. Coordinates come from the original TomTom route.
 *
 * The perspective is applied by DriveMate's GPU engine.
 */
public final class NavigationCamera {
    private NavigationCamera() {}

    /** Zoom limits (256-pixel tiles in screen pixels). */
    public static final double MIN_ZOOM = 14.2;
    public static final double MAX_ZOOM = 20.5;

    public static final class Frame {
        public final GeoMath.Point center;
        public final double zoom;
        /** Direction of the road at the driver's current location. */
        public final double roadBearingDegrees;
        public final double junctionMetres;
        /** Exact arc length of the camera centre on the original route. */
        public final double cameraCenterAlongMetres;
        /** Camera pitch: 0 = overhead, 60 = strongly tilted. */
        public final double tiltDegrees;

        public Frame(GeoMath.Point center, double zoom, double roadBearingDegrees,
                     double junctionMetres) {
            this(center, zoom, roadBearingDegrees, junctionMetres, Double.NaN, 0);
        }
        public Frame(GeoMath.Point center, double zoom, double roadBearingDegrees,
                     double junctionMetres, double cameraCenterAlongMetres) {
            this(center, zoom, roadBearingDegrees, junctionMetres,
                    cameraCenterAlongMetres, 0);
        }
        public Frame(GeoMath.Point center, double zoom, double roadBearingDegrees,
                     double junctionMetres, double cameraCenterAlongMetres,
                     double tiltDegrees) {
            this.center = center;
            this.zoom = zoom;
            this.roadBearingDegrees = roadBearingDegrees;
            this.junctionMetres = junctionMetres;
            this.cameraCenterAlongMetres = cameraCenterAlongMetres;
            this.tiltDegrees = tiltDegrees;
        }
    }

    public static Frame calculate(List<GeoMath.Point> path,
                                  GeoMath.Point gps, double routeProgressMetres,
                                  double nextJunctionOffsetMetres, float speedMetresPerSecond,
                                  int screenHeightPx, int headerHeightPx, int panelHeightPx) {
        return calculate(path, gps, routeProgressMetres, nextJunctionOffsetMetres,
                speedMetresPerSecond, screenHeightPx, headerHeightPx,
                panelHeightPx, false);
    }

    /**
     * Driver-selectable junction detail. A clear overhead view is favoured
     * near turns without sacrificing route coverage at road speed.
     */
    public static Frame calculate(List<GeoMath.Point> path,
                                  GeoMath.Point gps, double routeProgressMetres,
                                  double nextJunctionOffsetMetres, float speedMetresPerSecond,
                                  int screenHeightPx, int headerHeightPx, int panelHeightPx,
                                  boolean junctionDetail) {
        return calculate(path, gps, routeProgressMetres, nextJunctionOffsetMetres, speedMetresPerSecond,
                screenHeightPx, headerHeightPx, panelHeightPx, junctionDetail, Double.NaN, AUTO_ZOOM_ON);
    }

    /** Auto-zoom choices (Settings → Map and display → Auto-zoom), like TomTom's. */
    public static final int AUTO_ZOOM_ON = 0, AUTO_ZOOM_TURNS = 1, AUTO_ZOOM_OFF = 2;
    static String autoZoomName(int mode) {
        return mode == AUTO_ZOOM_TURNS ? "Turns only" : mode == AUTO_ZOOM_OFF ? "Off" : "On";
    }
    /** Fixed road ahead (metres) when auto-zoom does not follow speed and road type. */
    static final double FIXED_HORIZON = 250;
    /** From here the view eases toward {@link #NEAR_TURN_TILT}, so the junction shape reads clearly. */
    static final double FLATTEN_FROM_METRES = 150;
    /** Tilt kept at a turn: a clear 3D view of the junction with the car in front of it (Google-style),
     *  not the near-overhead plan used before 2.3.2 (owner road test, Lindal, 29 Nov 2026). */
    static final double NEAR_TURN_TILT = 34;
    /** Junction close-up (roundabout, fork, exit) within the last 120 m: flatter, never fully overhead. */
    static final double CLOSE_UP_TILT = 26;
    /** Cruise tilt at walking pace; grows with speed up to {@link #MAX_TILT}. */
    static final double BASE_TILT = 40;
    /** Road shown beyond the turn while approaching it. */
    static final double AFTER_TURN_METRES = 100;
    /** Only a turn this close is framed on its own; further away the cruise view rules. */
    static final double FRAME_TURN_METRES = 250;
    /** Road kept in view past a turn while approaching it (more at speed), and the closest approach view. */
    static final double APPROACH_AFTER_METRES = 60, APPROACH_MIN_HORIZON = 80;

    /**
     * @param roadLimitMps speed limit of the road the car is on (NaN if unknown): wider view on faster roads
     *                     even in slow traffic, so a motorway queue does not zoom into the tarmac.
     * @param autoZoom     {@link #AUTO_ZOOM_ON}, {@link #AUTO_ZOOM_TURNS} or {@link #AUTO_ZOOM_OFF}
     */
    public static Frame calculate(List<GeoMath.Point> path,
                                  GeoMath.Point gps, double routeProgressMetres,
                                  double nextJunctionOffsetMetres, float speedMetresPerSecond,
                                  int screenHeightPx, int headerHeightPx, int panelHeightPx,
                                  boolean junctionDetail, double roadLimitMps, int autoZoom) {
        if (path == null || path.size() < 2) {
            return new Frame(gps, 16.5, 0, 0);
        }

        return calculatePrepared(GeoMath.length(path),d->GeoMath.pointAtDistance(path,d),gps,routeProgressMetres,nextJunctionOffsetMetres,speedMetresPerSecond,screenHeightPx,headerHeightPx,panelHeightPx,junctionDetail,roadLimitMps,autoZoom);
    }
    static Frame calculateIndexed(RouteRenderGeometry geometry,GeoMath.Point gps,double routeProgressMetres,double nextJunctionOffsetMetres,float speedMetresPerSecond,int screenHeightPx,int headerHeightPx,int panelHeightPx,boolean junctionDetail,double roadLimitMps,int autoZoom){
        return calculateIndexed(geometry,gps,routeProgressMetres,nextJunctionOffsetMetres,speedMetresPerSecond,screenHeightPx,headerHeightPx,panelHeightPx,junctionDetail,roadLimitMps,autoZoom,Ahead.NONE);
    }
    /**
     * What lies beyond the next junction, so the view can show all of it: the length of route through the
     * junction (entry to exit of a roundabout), the route offset of a closely following manoeuvre, and
     * whether the immersive 3D view is on.
     */
    public static final class Ahead {
        public final double spanMetres, followingOffsetMetres;
        public final boolean immersive;
        public Ahead(double spanMetres, double followingOffsetMetres, boolean immersive) {
            this.spanMetres = Double.isFinite(spanMetres) ? Math.max(0, Math.min(MAX_SPAN_METRES, spanMetres)) : 0;
            this.followingOffsetMetres = followingOffsetMetres;
            this.immersive = immersive;
        }
        public static final Ahead NONE = new Ahead(0, Double.NaN, false);
    }
    /** Longest route stretch through one junction the view will try to keep whole (a large roundabout). */
    static final double MAX_SPAN_METRES = 260;
    /** A following manoeuvre within this distance of the next one is kept on screen as well. */
    static final double FOLLOWING_IN_VIEW_METRES = 160;
    /** Immersive 3D: cruising tilt, and the tilt it keeps at a junction (never the flat plan view). */
    static final double IMMERSIVE_TILT = 58, IMMERSIVE_TURN_TILT = 50;
    static Frame calculateIndexed(RouteRenderGeometry geometry,GeoMath.Point gps,double routeProgressMetres,double nextJunctionOffsetMetres,float speedMetresPerSecond,int screenHeightPx,int headerHeightPx,int panelHeightPx,boolean junctionDetail,double roadLimitMps,int autoZoom,Ahead ahead){
        if(geometry==null||geometry.full().size()<2)return new Frame(gps,16.5,0,0);
        return calculatePrepared(geometry.length,geometry::at,gps,routeProgressMetres,nextJunctionOffsetMetres,speedMetresPerSecond,screenHeightPx,headerHeightPx,panelHeightPx,junctionDetail,roadLimitMps,autoZoom,ahead==null?Ahead.NONE:ahead);
    }
    static Frame calculate(List<GeoMath.Point> path,GeoMath.Point gps,double routeProgressMetres,double nextJunctionOffsetMetres,float speedMetresPerSecond,int screenHeightPx,int headerHeightPx,int panelHeightPx,boolean junctionDetail,double roadLimitMps,int autoZoom,Ahead ahead){
        if(path==null||path.size()<2)return new Frame(gps,16.5,0,0);
        return calculatePrepared(GeoMath.length(path),d->GeoMath.pointAtDistance(path,d),gps,routeProgressMetres,nextJunctionOffsetMetres,speedMetresPerSecond,screenHeightPx,headerHeightPx,panelHeightPx,junctionDetail,roadLimitMps,autoZoom,ahead==null?Ahead.NONE:ahead);
    }
    private static Frame calculatePrepared(double routeLength,java.util.function.DoubleFunction<GeoMath.Point> at,GeoMath.Point gps,double routeProgressMetres,double nextJunctionOffsetMetres,float speedMetresPerSecond,int screenHeightPx,int headerHeightPx,int panelHeightPx,boolean junctionDetail,double roadLimitMps,int autoZoom){
        return calculatePrepared(routeLength,at,gps,routeProgressMetres,nextJunctionOffsetMetres,speedMetresPerSecond,screenHeightPx,headerHeightPx,panelHeightPx,junctionDetail,roadLimitMps,autoZoom,Ahead.NONE);
    }
    private static Frame calculatePrepared(double routeLength,java.util.function.DoubleFunction<GeoMath.Point> at,GeoMath.Point gps,double routeProgressMetres,double nextJunctionOffsetMetres,float speedMetresPerSecond,int screenHeightPx,int headerHeightPx,int panelHeightPx,boolean junctionDetail,double roadLimitMps,int autoZoom,Ahead ahead){
        double progress = clamp(routeProgressMetres, 0, routeLength);
        double junctionAhead = Math.max(0, nextJunctionOffsetMetres - progress);
        double speed = Math.max(0, speedMetresPerSecond);
        double viewHeight = Math.max(220, screenHeightPx - headerHeightPx - panelHeightPx);

        // Like mainstream navigation apps, the cruising view is set by speed:
        // about 130 m of road ahead at walking pace, growing with speed (about
        // 235 m at 30 mph, 385 m at 70 mph). A distant next turn never zooms
        // the map out to fit the whole approach.
        double cruise = cruiseHorizon(roadSpeed(speed, roadLimitMps));
        if (autoZoom != AUTO_ZOOM_ON) cruise = FIXED_HORIZON;
        double horizon = cruise;
        // Slightly widen only to bring a turn that is just out of view onto the screen.
        if(autoZoom!=AUTO_ZOOM_OFF&&junctionAhead>cruise&&junctionAhead<=CLOSE_JUNCTION_METRES) horizon=junctionAhead+AFTER_TURN_METRES;
        if (autoZoom != AUTO_ZOOM_OFF && junctionAhead <= cruise) {
            // Approaching the manoeuvre: zoom in so the turn and about 100 m beyond it
            // fill the view, keeping more at higher speed.
            // A roundabout is shown whole: the stretch through it to the exit, plus some road after.
            // Tighter than before (owner report: "100 yd · turn left" still showed half a kilometre of streets):
            // like the mainstream apps, the junction fills the view and only a short exit is kept.
            double after = Math.max(Math.max(APPROACH_AFTER_METRES, speed * 3.0), ahead.spanMetres + 45);
            double most = ahead.spanMetres > 0 ? Math.max(cruise, Math.min(junctionAhead + after, 360)) : cruise;
            horizon = clamp(junctionAhead + after, APPROACH_MIN_HORIZON, most);
        }
        // A manoeuvre straight after the next one stays in view too, so the driver always sees what is coming.
        double followingAhead = ahead.followingOffsetMetres - progress;
        if (autoZoom != AUTO_ZOOM_OFF && ahead.spanMetres==0 && Double.isFinite(followingAhead) && junctionAhead <= cruise
                && followingAhead > junctionAhead && followingAhead - junctionAhead <= FOLLOWING_IN_VIEW_METRES)
            horizon = Math.max(horizon, Math.min(followingAhead + 40, 360));
        boolean detailApproach = junctionDetail && junctionAhead <= 420 && !ahead.immersive;
        if (detailApproach) {
            // Junction detail: a little closer still, never cropping the turn
            // itself plus a short exit (longer at speed).
            // Scaled to the tighter approach view, so the detail setting still shows visibly closer.
            double tight = Math.max(70, junctionAhead + Math.max(APPROACH_AFTER_METRES * 0.7, speed * 2.5));
            horizon = Math.min(horizon, Math.max(tight, horizon * 0.82));
        }

        // Stronger forward perspective on long approaches; ease toward a
        // clearer overhead junction diagram as the manoeuvre gets close.
        // Moderate tilt: a steep perspective shows mostly empty horizon when zoomed out.
        double tilt = clamp(BASE_TILT + Math.min(MAX_TILT - BASE_TILT, speed * 0.30), BASE_TILT, MAX_TILT);
        // Ease to almost overhead over the last 150 m so the junction reads like a plan.
        tilt = nearTurnTilt(tilt, junctionAhead);
        if (ahead.immersive) tilt = immersiveTilt(junctionAhead);
        if (detailApproach) {
            // More overhead than the default 3D view, especially for exits.
            double blend = 1 - junctionAhead / 420.0;
            tilt = Math.min(tilt, Math.max(NEAR_TURN_TILT - 4, tilt - 12 * blend));   // can only flatten further
            // Junction close-up: within the last 120 m a roundabout, fork or exit flattens further, but keeps some 3D.
            if (junctionAhead < 120) tilt = Math.min(tilt, CLOSE_UP_TILT + (NEAR_TURN_TILT - 4 - CLOSE_UP_TILT) * (junctionAhead / 120.0));
        }

        // Pitch foreshortens the near/far road. Reserve extra world-space
        // height so tilting does not crop the approaching junction.
        double effectiveHorizon = horizon
                * (1 + 0.32 * Math.sin(Math.toRadians(tilt)));
        double metresPerPixel = effectiveHorizon / (viewHeight * 0.76);
        double latFactor = Math.max(0.1, Math.cos(Math.toRadians(gps.lat)));
        double zoom = clamp(Math.log(156543.03392 * latFactor / metresPerPixel)
                / Math.log(2), MIN_ZOOM, MAX_ZOOM);

        // Keep the car in the lower usable viewport and the turn higher up.
        // Include overlay displacement but never look so far past a nearby
        // turn that it disappears underneath the bottom navigation controls.
        // The renderer draws the camera centre at its anchor (62% down when tilted, 50% flat).
        // Place the centre so the car lands at CAR_SCREEN_FRACTION of the usable map: above the
        // bottom panel and the speed cluster (included in panelHeightPx), never under them.
        double anchorY = screenHeightPx * (tilt > 0 ? NativeMapProjection.TILTED_ANCHOR : 0.5);
        double carY = headerHeightPx + viewHeight * CAR_SCREEN_FRACTION;
        double groundPerPixel = metresPerPixel / Math.max(0.5, Math.cos(Math.toRadians(tilt)));
        double centerAlong = progress + Math.max(0, carY - anchorY) * groundPerPixel;
        centerAlong = Math.min(centerAlong,
                nextJunctionOffsetMetres + Math.max(Math.max(detailApproach ? 34 : 25, ahead.spanMetres * 0.5),
                        horizon * (detailApproach ? 0.17 : 0.13)));
        centerAlong = clamp(centerAlong, progress, routeLength);
        GeoMath.Point center = at.apply(centerAlong);

        // Heading must describe the approach road, not the exit road.
        // Do not rotate the car into a turn before it has reached it.
        double beforeTurn = Math.max(0, junctionAhead);
        GeoMath.Point a = at.apply(
                progress + Math.min(5, beforeTurn * 0.12));
        GeoMath.Point b = at.apply(
                progress + Math.min(beforeTurn, clamp(beforeTurn - 5, 0, 36)));
        if (GeoMath.distance(a, b) < 2) {
            a = at.apply(Math.max(0, progress - 25));
            b = at.apply(progress);
            if (GeoMath.distance(a, b) < 2) {
                // At departure no road exists behind the vehicle on this route.
                a = at.apply(progress);
                b = at.apply(Math.min(routeLength, progress + 12));
            }
        }
        double bearing = GeoMath.bearingDegrees(a, b);
        return new Frame(center, zoom, bearing, junctionAhead, centerAlong, tilt);
    }

    /** Junctions closer than this may widen the cruise view slightly to stay on screen. */
    static final double CLOSE_JUNCTION_METRES = 250;
    static final double MAX_TILT = 48;
    /** Where the vehicle sits, as a fraction of the usable map height from its top. */
    /** Low on the map, like Waze and Google, so most of the screen shows the road ahead (was 0.80). */
    static final double CAR_SCREEN_FRACTION = 0.86;

    /** Metres of road ahead shown while cruising at this speed (m/s). */
    static double cruiseHorizon(double speedMetresPerSecond) {
        double v = Double.isFinite(speedMetresPerSecond) ? Math.max(0, speedMetresPerSecond) : 0;
        return clamp(120 + v * 8.5, 130, 600);
    }

    /** Speed used for the cruise view: the car's speed, or most of the road's limit when that is higher. */
    static double roadSpeed(double speed, double limitMps) {
        double v = Double.isFinite(speed) ? Math.max(0, speed) : 0;
        return Double.isFinite(limitMps) && limitMps > 0 ? Math.max(v, limitMps * 0.8) : v;
    }

    /** Tilt eased smoothly (smoothstep) from the cruise tilt to {@link #NEAR_TURN_TILT} over the last 150 m. */
    static double nearTurnTilt(double cruiseTilt, double junctionAhead) {
        if (!Double.isFinite(junctionAhead) || junctionAhead >= FLATTEN_FROM_METRES) return cruiseTilt;
        double t = 1 - Math.max(0, junctionAhead) / FLATTEN_FROM_METRES;
        double k = t * t * (3 - 2 * t);
        return cruiseTilt + (Math.min(cruiseTilt, NEAR_TURN_TILT) - cruiseTilt) * k;
    }

    /**
     * Immersive 3D (TomTom-like): a steep driver's-eye view that eases only partly towards the junction,
     * so the road ahead keeps its depth while the turn stays readable. The live car is always drawn.
     */
    static double immersiveTilt(double junctionAhead) {
        if (!Double.isFinite(junctionAhead) || junctionAhead >= FLATTEN_FROM_METRES) return IMMERSIVE_TILT;
        double t = 1 - Math.max(0, junctionAhead) / FLATTEN_FROM_METRES;
        double k = t * t * (3 - 2 * t);
        return IMMERSIVE_TILT + (IMMERSIVE_TURN_TILT - IMMERSIVE_TILT) * k;
    }

    static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
