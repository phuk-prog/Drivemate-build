package com.drivemate.app;
import java.util.Locale;

/** A pin is a ground coordinate, never an inferred entrance or routable road. */
final class PinDropPolicy {
    private PinDropPolicy(){}
    static boolean valid(GeoMath.Point p){return p!=null&&Double.isFinite(p.lat)&&Double.isFinite(p.lon)&&Math.abs(p.lat)<=85&&Math.abs(p.lon)<=180;}
    static GeoMath.Point ground(NativeMapProjection.Camera camera,float x,float y,int width,int height){
        if(camera==null||width<=0||height<=0||!Float.isFinite(x)||!Float.isFinite(y)||x<0||y<0||x>width||y>height)return null;
        double denominator=camera.pitch+(y-camera.anchorY)*camera.tiltSin/camera.focal;
        if(!Double.isFinite(denominator)||denominator<=.05)return null;
        GeoMath.Point p=camera.unproject(x,y);
        return valid(p)?p:null;
    }
    static String coordinates(GeoMath.Point p){if(!valid(p))throw new IllegalArgumentException("Invalid pin");return String.format(Locale.UK,"%.6f, %.6f",p.lat,p.lon);}
}
