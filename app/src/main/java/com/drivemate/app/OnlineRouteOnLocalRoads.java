package com.drivemate.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Online routes follow the provider's own road map, which can sit 20-50 m away from the OpenStreetMap roads the
 * app draws (owner report, Hollywood Way, Stockport, 1 Dec 2026). When a local pack covers the trip and its route
 * uses the same roads, the route is drawn and followed on the local roads (line, turns, lanes, speed limits) and
 * keeps the online timing and live traffic. When the two disagree (for example the online route avoids a jam),
 * the online route is kept as it is. Pure Java apart from route construction, so the decision can be tested.
 */
final class OnlineRouteOnLocalRoads {
    private OnlineRouteOnLocalRoads() { }

    /** A sample of one route counts as on the other within this distance (two map sources of the same road). */
    static final double SAME_ROAD_METRES = 60;
    /** Share of samples, in both directions, that must match for the routes to be the same roads. */
    static final double SAME_ROUTE_SHARE = 0.85;
    /** Spacing of the samples compared. */
    static final double SAMPLE_METRES = 25;

    /** Share of path a's length that lies within SAME_ROAD_METRES of path b. */
    static double shareOn(List<GeoMath.Point> a, RouteProjectionIndex b) {
        if (a == null || a.size() < 2 || b == null) return 0;
        double length = GeoMath.length(a);
        if (!(length > 0)) return 0;
        int samples = 0, on = 0;
        for (double d = 0; d <= length; d += SAMPLE_METRES) {
            GeoMath.Progress p = b.project(GeoMath.pointAtDistance(a, d));
            samples++;
            if (p != null && p.offRouteMetres <= SAME_ROAD_METRES) on++;
        }
        return samples == 0 ? 0 : on / (double) samples;
    }

    static boolean sameRoads(TomTomApi.Route online, TomTomApi.Route local) {
        return online != null && local != null
                && shareOn(online.points, local.projectionIndex) >= SAME_ROUTE_SHARE
                && shareOn(local.points, online.projectionIndex) >= SAME_ROUTE_SHARE;
    }

    /** Online traffic sections moved onto the local route's distances (by projecting their ends). */
    static List<RouteIntelligence.TrafficSection> traffic(TomTomApi.Route online, TomTomApi.Route local) {
        List<RouteIntelligence.TrafficSection> out = new ArrayList<>();
        if (online.trafficSections == null) return out;
        for (RouteIntelligence.TrafficSection t : online.trafficSections) {
            GeoMath.Progress a = local.projectionIndex.project(GeoMath.pointAtDistance(online.points, t.start));
            GeoMath.Progress b = local.projectionIndex.project(GeoMath.pointAtDistance(online.points, t.end));
            if (a == null || b == null || a.offRouteMetres > SAME_ROAD_METRES || b.offRouteMetres > SAME_ROAD_METRES) continue;
            double s = Math.min(a.alongMetres, b.alongMetres), e = Math.max(a.alongMetres, b.alongMetres);
            if (e > s) out.add(new RouteIntelligence.TrafficSection(s, e, t.delaySeconds, t.category));
        }
        return out;
    }

    /** The route to use: the local roads with online timing and traffic, or the online route unchanged. */
    static TomTomApi.Route choose(TomTomApi.Route online, TomTomApi.Route local) {
        if (online == null) return local;
        if (!sameRoads(online, local)) return online;
        TomTomApi.Route merged = new TomTomApi.Route(local.points, local.instructions, local.lengthMetres,
                online.timeSeconds, online.trafficDelaySeconds, local.laneSections, local.speedSections,
                traffic(online, local), local.provider);
        merged.nativeScene = local.nativeScene;
        merged.geometrySourceSha = local.geometrySourceSha;
        merged.liveTraffic = online.live();
        merged.trafficFetchedAtMs=online.trafficFetchedAtMs;
        return merged;
    }
}
