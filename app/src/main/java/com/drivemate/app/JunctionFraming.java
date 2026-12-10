package com.drivemate.app;
import java.util.*;
/** Camera-only geometry. A padded context is not a claim about untraversed road topology. */
final class JunctionFraming {
    private JunctionFraming(){}
    static int reportedExit(int value){return value>=1&&value<=20?value:0;}
    static List<GeoMath.Point> context(List<GeoMath.Point> route,double offset,boolean roundabout){
        if(route==null||route.size()<2||!Double.isFinite(offset))return Collections.emptyList();
        double length=GeoMath.length(route);if(offset<0||offset>length+1)return Collections.emptyList();
        List<GeoMath.Point> slice=GeoMath.slice(route,Math.max(0,offset-(roundabout?65:35)),Math.min(length,offset+(roundabout?180:NavigationCamera.AFTER_TURN_METRES)));
        return bounds(slice,roundabout);
    }
    static List<GeoMath.Point> indexedContext(RouteRenderGeometry route,double offset,boolean roundabout){
        if(route==null||route.full().size()<2||!Double.isFinite(offset)||offset<0||offset>route.length+1)return Collections.emptyList();
        return bounds(route.slice(Math.max(0,offset-(roundabout?65:35)),Math.min(route.length,offset+(roundabout?180:NavigationCamera.AFTER_TURN_METRES))),roundabout);
    }
    private static List<GeoMath.Point> bounds(List<GeoMath.Point> slice,boolean roundabout){
        if(slice.isEmpty())return Collections.emptyList();
        double south=90,north=-90,west=180,east=-180;
        for(GeoMath.Point p:slice){south=Math.min(south,p.lat);north=Math.max(north,p.lat);west=Math.min(west,p.lon);east=Math.max(east,p.lon);}
        // Include the untraversed side of ordinary UK roundabouts and feeder roads.
        // Oversized roundabouts may need additional verified map geometry later.
        double margin=roundabout?75:30;
        double dy=margin/111000,dx=margin/(111000*Math.max(.1,Math.cos(Math.toRadians((south+north)/2))));
        return Collections.unmodifiableList(Arrays.asList(new GeoMath.Point(south-dy,west-dx),new GeoMath.Point(south-dy,east+dx),new GeoMath.Point(north+dy,west-dx),new GeoMath.Point(north+dy,east+dx)));
    }
    /**
     * The whole roundabout, not just the part the route uses: the circle through the entry, the middle of the
     * route round it and the exit, plus the approach and some road after the exit. Falls back to the plain
     * route box when the arc does not describe a believable roundabout (5-120 m radius).
     */
    static List<GeoMath.Point> roundaboutContext(java.util.function.DoubleFunction<GeoMath.Point> at,double length,double entry,double exit){
        if(at==null||!Double.isFinite(entry)||!Double.isFinite(exit)||entry<0||exit<=entry||exit>length+1)return Collections.emptyList();
        double before=Math.max(0,entry-40),after=Math.min(length,exit+50);
        List<GeoMath.Point> pts=new ArrayList<>();
        for(double x=before;x<after;x+=5)pts.add(at.apply(x));
        pts.add(at.apply(after));
        GeoMath.Point a=at.apply(entry),b=at.apply((entry+exit)/2),c=at.apply(exit);
        double[] circle=exit-entry>=15?circle(a,b,c):null;
        double south=90,north=-90,west=180,east=-180;
        for(GeoMath.Point p:pts){south=Math.min(south,p.lat);north=Math.max(north,p.lat);west=Math.min(west,p.lon);east=Math.max(east,p.lon);}
        double margin=30;
        if(circle!=null){
            double lat=circle[0],lon=circle[1],r=circle[2]+25;
            double dy=r/111000,dx=r/(111000*Math.max(.1,Math.cos(Math.toRadians(lat))));
            south=Math.min(south,lat-dy);north=Math.max(north,lat+dy);west=Math.min(west,lon-dx);east=Math.max(east,lon+dx);
            margin=10;
        }else margin=20;
        double dy=margin/111000,dx=margin/(111000*Math.max(.1,Math.cos(Math.toRadians((south+north)/2))));
        return Collections.unmodifiableList(Arrays.asList(new GeoMath.Point(south-dy,west-dx),new GeoMath.Point(south-dy,east+dx),new GeoMath.Point(north+dy,west-dx),new GeoMath.Point(north+dy,east+dx)));
    }
    static List<GeoMath.Point> roundaboutContext(RouteRenderGeometry route,double entry,double exit){
        if(route==null||route.full().size()<2)return Collections.emptyList();
        return roundaboutContext(route::at,route.length,entry,exit);
    }
    /** Circle through three points as {lat, lon, radius metres}, or null when they are nearly in line or the size is implausible. */
    static double[] circle(GeoMath.Point a,GeoMath.Point b,GeoMath.Point c){
        double k=111000*Math.max(.1,Math.cos(Math.toRadians(a.lat)));
        double bx=(b.lon-a.lon)*k,by=(b.lat-a.lat)*111000,cx=(c.lon-a.lon)*k,cy=(c.lat-a.lat)*111000;
        double den=2*(bx*cy-by*cx);
        if(Math.abs(den)<1e-6)return null;
        double ux=(cy*(bx*bx+by*by)-by*(cx*cx+cy*cy))/den,uy=(bx*(cx*cx+cy*cy)-cx*(bx*bx+by*by))/den;
        double r=Math.hypot(ux,uy);
        if(!(r>=5&&r<=120))return null;
        return new double[]{a.lat+uy/111000,a.lon+ux/k,r};
    }
    static double fitZoom(double requested,GeoMath.Point center,GeoMath.Point car,List<GeoMath.Point> context,int width,int height,int top,int bottom,int margin){
        if(center==null||car==null||context==null||context.isEmpty()||width<100||height-top-bottom<120)return requested;
        // Conservatively fit a circle around the camera target so bearing changes do not crop the context.
        // Fit the junction itself; the car is already placed low on screen by the camera, so including it
        // (as before) made a turn 300-400 m ahead zoom the map out over a whole town (Ulverston report).
        double radius=0;
        for(GeoMath.Point p:context)radius=Math.max(radius,GeoMath.distance(center,p));
        // The actual screen centre can be offset from the usable viewport centre.
        double half=Math.min(width/2.0,Math.min(height/2.0-top,height/2.0-bottom))-margin;
        if(half<35)half=Math.min(width/2.0,(height-top-bottom)/2.0)-margin;
        if(half<20||radius<1)return requested;
        double metresPerPixel=radius*1.25/half;
        double zoom=Math.log(156543.03392*Math.max(.1,Math.cos(Math.toRadians(center.lat)))/metresPerPixel)/Math.log(2);
        return Math.min(requested,Math.max(NavigationCamera.MIN_ZOOM,zoom));
    }
    /**
     * Fits the junction box as the screen will actually show it: turned to the camera bearing, with the camera
     * centre at the renderer's anchor (62% down when tilted). The older circle fit allowed for any bearing and
     * zoomed out about twice as far as needed (owner report: a right turn 80 yd ahead looked far away and flat).
     */
    static double fitZoom(double requested,GeoMath.Point center,GeoMath.Point car,List<GeoMath.Point> context,double bearing,double tilt,
                          int width,int height,int top,int bottom,int margin){
        if(!Double.isFinite(bearing)||!Double.isFinite(tilt))return fitZoom(requested,center,car,context,width,height,top,bottom,margin);
        if(center==null||context==null||context.isEmpty()||width<100||height-top-bottom<120)return requested;
        double anchor=height*(tilt>0?NativeMapProjection.TILTED_ANCHOR:0.5);
        double up=anchor-top-margin,down=height-bottom-anchor-margin,side=width/2.0-margin;
        if(up<30||down<30||side<30)return fitZoom(requested,center,car,context,width,height,top,bottom,margin);
        double rad=Math.toRadians(bearing),sin=Math.sin(rad),cos=Math.cos(rad);
        double lonScale=111320*Math.max(.1,Math.cos(Math.toRadians(center.lat))),latScale=111320;
        double metresPerPixel=0;
        for(GeoMath.Point p:context){
            double east=(p.lon-center.lon)*lonScale,north=(p.lat-center.lat)*latScale;
            double forward=east*sin+north*cos,right=east*cos-north*sin;
            metresPerPixel=Math.max(metresPerPixel,Math.abs(right)/side);
            metresPerPixel=Math.max(metresPerPixel,forward>0?forward/up:-forward/down);
        }
        if(!(metresPerPixel>0))return requested;
        double zoom=Math.log(156543.03392*Math.max(.1,Math.cos(Math.toRadians(center.lat)))/metresPerPixel)/Math.log(2);
        return Math.min(requested,Math.max(NavigationCamera.MIN_ZOOM,zoom));
    }
    /** Most the junction close-up may zoom in beyond the speed-based view. */
    static final double CLOSER_MAX=1.6;
    /**
     * Close-up of a turn or roundabout: zooms in (up to {@link #CLOSER_MAX} levels) while the junction box and
     * the car together still fit, so the turn fills the screen without the car leaving it. Otherwise the
     * ordinary fit (which only ever zooms out).
     */
    static double closerZoom(double requested,GeoMath.Point center,GeoMath.Point car,List<GeoMath.Point> context,double bearing,double tilt,
                             int width,int height,int top,int bottom,int margin){
        double fitted=fitZoom(requested,center,car,context,bearing,tilt,width,height,top,bottom,margin);
        if(car==null||context==null||context.isEmpty()||!Double.isFinite(requested))return fitted;
        List<GeoMath.Point> withCar=new ArrayList<>(context);withCar.add(car);
        double both=fitZoom(requested+CLOSER_MAX,center,car,withCar,bearing,tilt,width,height,top,bottom,margin);
        return Math.min(NavigationCamera.MAX_ZOOM,Math.max(fitted,both));
    }
    static boolean nonDrivingPoi(String layerId){
        if(layerId==null)return false;String id=layerId.toLowerCase(Locale.ROOT);
        if(!id.contains("poi")&&!id.contains("shop")&&!id.contains("restaurant")&&!id.contains("business"))return false;
        for(String keep:new String[]{"fuel","petrol","gas_station","charging","parking","hospital","service_station","ferry","traffic","airport","railway","train_station"})if(id.contains(keep))return false;
        return true;
    }
}
