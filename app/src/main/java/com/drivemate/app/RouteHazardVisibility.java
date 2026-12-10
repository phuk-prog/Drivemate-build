package com.drivemate.app;

import java.util.Collections;
import java.util.List;

/** Display proximity only: does not establish road identity or affect routing. */
final class RouteHazardVisibility {
    static final double AHEAD_METRES=300, NEAR_METRES=18;
    private RouteHazardVisibility() {}

    static List<GeoMath.Point> track(boolean navigating,List<GeoMath.Point> route,double progress){
        if(!navigating||route==null||route.size()<2||!Double.isFinite(progress)||progress<0)
            return Collections.emptyList();
        for(GeoMath.Point p:route)if(!valid(p))return Collections.emptyList();
        double length=GeoMath.length(route);
        if(!Double.isFinite(length)||progress>=length)return Collections.emptyList();
        return GeoMath.slice(route,progress,Math.min(length,progress+AHEAD_METRES));
    }

    static boolean contains(List<GeoMath.Point> track,GeoMath.Point point){
        if(track==null||track.size()<2||!valid(point))return false;
        GeoMath.Progress projection=GeoMath.project(track,point);
        // Exclude points before/after the corridor, including ones close to an endpoint.
        return projection.alongMetres>0&&projection.alongMetres<projection.totalMetres
                &&projection.offRouteMetres<=NEAR_METRES;
    }

    private static boolean valid(GeoMath.Point p){
        return p!=null&&Double.isFinite(p.lat)&&Double.isFinite(p.lon)
                &&Math.abs(p.lat)<=90&&Math.abs(p.lon)<=180;
    }
}
