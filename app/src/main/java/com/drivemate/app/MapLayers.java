package com.drivemate.app;

import java.util.List;

/**
 * Pure rules for what the native map shows, so every zoom level looks the same.
 * The base layer (UK vector tiles) is always drawn; Drivemate's exact road data
 * is an overlay on top, never a replacement.
 */
final class MapLayers {
    private MapLayers() { }

    /**
     * On (2.3.11): at street zoom the roads around the view are drawn from the installed routing pack (the same
     * data routes use) and the tile roads there are hidden by the renderer, so roads are drawn once and a route
     * always lies on them, anywhere a UK region pack is installed (owner request, 1 Dec 2026). It was off while
     * the overlay could only be drawn on top of the tile roads, which doubled them.
     */
    static final boolean BROWSE_OVERLAY = true;
    /** Shortest gap between base map loads; later requests wait, they are never dropped. */
    static final long BASE_MIN_INTERVAL_MS = 350;
    /** When a view has more detail than the budget, load up to this many levels coarser instead of leaving holes. */
    static final int MAX_DETAIL_STEPS_DOWN = 2;
    /** While a finger drags the map, ask for tiles this often so new areas fill in before release. */
    static final long DRAG_LOAD_INTERVAL_MS = 400;
    /** Street zoom where the exact local road overlay would be loaded in free browsing. */
    static final double OVERLAY_MIN_ZOOM = 15;
    /** The overlay box is reloaded once the centre has moved this far. */
    static final double OVERLAY_RELOAD_METRES = 150;
    /** A street name is not repeated within this many pixels. */
    static final float LABEL_REPEAT_PX = 280;
    /** Speed-limit signs on the route closer together than this collapse into one. */
    static final double LIMIT_MARKER_GAP_METRES = 60;
    /** An entrance this close to the destination pin is drawn offset, not underneath it. */
    static final double MARKER_OVERLAP_METRES = 25;

    /** Tiles fetched for one view, and the most geometry one view may hold. */
    static final int MAX_VIEW_TILES = 49, MAX_VIEW_VERTICES = 900_000, MAX_VIEW_SHAPES = 80_000;
    /** Highest zoom stored in the vector tiles; beyond it tiles are drawn enlarged (overzoom). */
    static final int TOP_TILE_ZOOM = 14;

    /**
     * Tile zoom to fetch. The map's zoom counts 256-pixel tiles in physical pixels, so on a phone with
     * density 2.6 a "zoom 15" view covers what a zoom 13.6 view covers on a 1x screen; fetching zoom-15
     * tiles there would mean hundreds of tiles, and the old 16-tile cap then fell back to sparse zoom 12.
     */
    static int sourceZoom(double zoom, double density) {
        double z = Double.isFinite(zoom) ? zoom : 14;
        double dens = Double.isFinite(density) && density > 1 ? density : 1;
        int src = (int) Math.floor(z - Math.log(dens) / Math.log(2) + 0.6);
        return Math.max(2, Math.min(TOP_TILE_ZOOM, src));
    }

    /** How far the centre may move before the base tiles are requested again. */
    static double baseReloadMetres(double zoom) {
        double z = Double.isFinite(zoom) ? zoom : 16;
        return Math.max(100, 4000 / Math.pow(2, Math.max(0, z - 13)));
    }

    /** Label density by zoom: places always, main roads from 14, local streets from 16. */
    /** Place names by size: cities always, towns from zoom 8, villages from 10, hamlets from 12, so a zoomed-out
     *  map names Kendal and Lancaster rather than Drigg and Old Close (owner report, 29 Nov 2026). */
    static boolean placeVisible(int rank, double zoom) {
        return rank <= 0 || rank == 1 && zoom >= 9 || rank == 2 && zoom >= 12 || rank >= 3 && zoom >= 15;
    }
    static boolean labelVisible(int kind, double zoom) {
        if (kind == NativeMapScene.LABEL) return true;
        // Density-corrected zoom (visualZoom): local street names from 15, like Google (owner screenshots, 30 Nov 2026).
        if (kind == NativeMapScene.MOTORWAY || kind == NativeMapScene.MAIN) return zoom >= 13;
        if (kind == NativeMapScene.LOCAL) return zoom >= 15;
        return false;
    }

    /** True when the same name already has a label within {@link #LABEL_REPEAT_PX}. */
    static boolean repeatsNearby(float x, float y, List<float[]> sameName) {
        if (sameName == null) return false;
        for (float[] q : sameName) if (Math.hypot(q[0] - x, q[1] - y) < LABEL_REPEAT_PX) return true;
        return false;
    }

    /**
     * Should a speed-limit sign be drawn on the route at a section start?
     * Not at or just ahead of the car (the speed cluster shows the current limit), not when it
     * repeats the previous section's limit, and not within {@link #LIMIT_MARKER_GAP_METRES} of
     * the last sign drawn.
     */
    static boolean showLimitMarker(int kmh, int previousKmh, double start, double lastShownStart, double progress) {
        if (!Double.isFinite(start) || start <= progress + 30) return false;
        if (kmh == previousKmh) return false;
        return !(Double.isFinite(lastShownStart) && start - lastShownStart < LIMIT_MARKER_GAP_METRES);
    }
    /** Convert physical-pixel map zoom to a device-independent styling zoom. */
    static double visualZoom(double zoom,double density){
        double z=Double.isFinite(zoom)?zoom:16;
        double d=Double.isFinite(density)?Math.max(1,density):1;
        return z-Math.log(d)/Math.log(2);
    }
    /** Fade in over a zoom interval, not a hard visibility jump. */
    static float detail(double zoom,double start,double end){
        if(!Double.isFinite(zoom))zoom=16;
        double t=Math.max(0,Math.min(1,(zoom-start)/(end-start)));
        return (float)(t*t*(3-2*t));
    }
    /** Share (0..1) of a road class's width shown at a device-independent zoom ({@link #visualZoom}).
     *  One policy for GPU and Canvas; display-only (route geometry and the routing graph are never filtered).
     *  Paths fade in over 15-16.5, local streets over 12.5-14; main roads and motorways stay at every scale
     *  (PR #117 rule; source tiles decide regional coverage). Width-based, not alpha-based, so overlapping
     *  segments and round joints never double-blend into dark spots. */
    static float roadDetail(int kind,double zoom){
        if(kind==NativeMapScene.PATH)return detail(zoom,15,16.5);
        if(kind==NativeMapScene.LOCAL)return detail(zoom,12.5,14);
        return kind==NativeMapScene.MAIN||kind==NativeMapScene.MOTORWAY?1:0;
    }
    static float buildingDetail(double zoom){return detail(zoom,14.5,16);}
    static int labelBudget(double zoom){return zoom<9?12:zoom<12?22:zoom<14?36:zoom<16?60:90;}
    static boolean mapSpeedMarkers(double zoom){return zoom>=15;}
    static boolean mapTurnArrows(double zoom){return zoom>=15;}
    /** Screen-space clearance: an upcoming speed sign must not cover the car. */
    static boolean markerClear(float x,float y,float carX,float carY,float density){
        return !Float.isFinite(carX)||!Float.isFinite(carY)||Math.hypot(x-carX,y-carY)>=46*Math.max(1,density);
    }
    /** Road line width in dp, with minor detail removed progressively at overview zoom. */
    /**
     * How many times its thin-line width a road may be drawn when shown at real width. 2.2 at zoom 15 and below
     * (at town zooms full width covered the buildings beside main roads, owner report, Kendal), rising to no
     * practical limit by zoom 17, so close in roads are their real width and a junction looks like it does on
     * Google (owner report, Hollywood Way, 1 Dec 2026).
     */
    static float realWidthCap(double zoom){
        double z=Double.isFinite(zoom)?zoom:16;
        if(z<=15)return 2.2f;
        if(z>=17)return 8f;
        return (float)(2.2+(z-15)/2*(8-2.2));
    }
    static float roadWidth(int kind,double zoom){
        float base=kind==NativeMapScene.MOTORWAY?5.5f:kind==NativeMapScene.MAIN?4:kind==NativeMapScene.LOCAL?3.2f:1.1f;
        double z=Double.isFinite(zoom)?zoom:16;
        float k=(float)Math.max(.20,Math.min(1.5,1+(z-16)*.14));
        return Math.max(.55f,base*k)*roadDetail(kind,z);
    }
    /** Plain land use (residential, commercial...) by day/night: close to the background so only parks stand out. */
    static final int DAY_LAND = 0xffe9ece3, NIGHT_LAND = 0xff1a2d36;
    /** Parks, grass, woods, pitches: green like Google and Waze (they were the same pale colour as housing). */
    static final int DAY_GREEN = 0xffcfe5bd, NIGHT_GREEN = 0xff1f3d31;
    /** One-way arrows along local and main roads from this density-corrected zoom. */
    static final double ONEWAY_MIN_ZOOM = 16;
    /** Day road fill. With a casing the muted #114 palette is used (the casing separates road from land).
     *  Without one (overview zooms) the same hue is darkened: the cased main-road cream is within 3/255 luma
     *  of the land and vanished at town zooms on dense phones (seen in the 30 Nov benchmark thumbnails). */
    static int dayRoadFill(int kind,boolean trunk,boolean cased){
        if(trunk)return cased?0xffd3dfd3:0xffa7c7ae;
        if(kind==NativeMapScene.MOTORWAY)return cased?0xffb9c6d1:0xff9fb1c6;
        if(kind==NativeMapScene.MAIN)return cased?0xfff4e4bb:0xffe2c379;
        return cased?0xffffffff:0xffcdd3d6;
    }
    static double luma(int argb){return .299*((argb>>16)&255)+.587*((argb>>8)&255)+.114*(argb&255);}
    /** Casings only when roads are wide enough to show them; at overview zoom they turn into noise. */
    static boolean casing(int kind,double zoom){return kind==NativeMapScene.PATH?false:kind==NativeMapScene.LOCAL?zoom>=14.5:zoom>=13;}

    /** Share of the map's short side, around the centre, used to confirm roads are drawn (bounded cost). */
    static final float ROAD_PROBE_FRACTION = .3f;
    /** Speed-limit signs are not drawn this close to a turn: the turn arrow owns that spot. */
    static final double LIMIT_CLEAR_OF_TURN_METRES = 45;
    static boolean nearManeuver(double limitStart, double maneuverOffset) {
        return Double.isFinite(limitStart) && Double.isFinite(maneuverOffset) && Math.abs(limitStart - maneuverOffset) < LIMIT_CLEAR_OF_TURN_METRES;
    }
}
