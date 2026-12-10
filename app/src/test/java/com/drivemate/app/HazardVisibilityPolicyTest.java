package com.drivemate.app;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class HazardVisibilityPolicyTest {
    private static GeoMath.Point p(double n,double e){return new GeoMath.Point(51+n/111195,e/69977);}
    private final List<GeoMath.Point> route=Arrays.asList(p(0,0),p(1000,0));
    @Test public void browsingPreviewAndInvalidRoutesHideHazards(){
        assertTrue(RouteHazardVisibility.track(false,route,0).isEmpty());
        assertTrue(RouteHazardVisibility.track(true,null,0).isEmpty());
        assertTrue(RouteHazardVisibility.track(true,Collections.emptyList(),0).isEmpty());
        assertTrue(RouteHazardVisibility.track(true,Arrays.asList(p(0,0),p(0,0)),0).isEmpty());
        for(double progress:new double[]{Double.NaN,Double.POSITIVE_INFINITY,-1,1001,GeoMath.length(route)})
            assertTrue(RouteHazardVisibility.track(true,route,progress).isEmpty());
    }
    @Test public void onlyRemainingRouteAheadIsVisible(){
        List<GeoMath.Point> track=RouteHazardVisibility.track(true,route,100);
        assertTrue(RouteHazardVisibility.contains(track,p(200,0)));
        assertFalse(RouteHazardVisibility.contains(track,p(95,0)));
        assertFalse(RouteHazardVisibility.contains(track,p(405,0)));
        assertFalse(RouteHazardVisibility.contains(track,p(200,30)));
        assertFalse(RouteHazardVisibility.contains(track,new GeoMath.Point(Double.NaN,0)));
        assertFalse(RouteHazardVisibility.contains(track,new GeoMath.Point(91,0)));
    }
    @Test public void bendsKeepOriginalVertices(){
        List<GeoMath.Point> track=RouteHazardVisibility.track(true,Arrays.asList(p(0,0),p(100,0),p(100,100),p(0,100)),0);
        assertTrue(RouteHazardVisibility.contains(track,p(100,50)));
        assertFalse(RouteHazardVisibility.contains(track,p(50,50)));
    }
}
