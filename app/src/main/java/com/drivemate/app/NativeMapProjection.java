package com.drivemate.app;

/** DriveMate original Web Mercator camera. Coordinates are normalized world units. */
final class NativeMapProjection {
    static final double MAX_LAT=85.05112878;
    /** Screen height fraction where a tilted camera's centre is drawn (NavigationCamera relies on it). */
    static final float TILTED_ANCHOR=.62f;
    private NativeMapProjection(){}
    static double x(double lon){return (lon+180)/360;}
    static double y(double lat){
        double r=Math.toRadians(Math.max(-MAX_LAT,Math.min(MAX_LAT,lat)));
        return .5-Math.log(Math.tan(Math.PI/4+r/2))/(2*Math.PI);
    }
    static double lon(double x){return x*360-180;}
    static double lat(double y){return Math.toDegrees(Math.atan(Math.sinh(Math.PI*(1-2*y))));}
    /**
     * Most tilt allowed at a zoom, rising with zoom like Google's vector map: 30° at zoom 10 or less, 45° at 14,
     * 55° from 15. Tilting a wide view shows a huge area towards the horizon; close in, tilt shows the road ahead.
     */
    static double maxTilt(double zoom){
        if(!(zoom>10))return 30;
        if(zoom<14)return 30+3.75*(zoom-10);
        if(zoom<15)return 45+10*(zoom-14);
        return 55;
    }
    static final class Fit {
        final double x,y,zoom;
        Fit(double x,double y,double zoom){this.x=x;this.y=y;this.zoom=zoom;}
    }
    static Fit fit(double w,double e,double n,double s,int width,int height,int top,int bottom,int side){
        top=Math.max(0,Math.min(top,height/2));bottom=Math.max(0,Math.min(bottom,height/2));
        if(top+bottom>height*.78){double k=height*.78/(top+bottom);top=(int)(top*k);bottom=(int)(bottom*k);}
        double scale=Math.min(Math.max(80,width-2*side)/Math.max(1e-9,e-w),Math.max(80,height-top-bottom)/Math.max(1e-9,s-n))*.90;
        double z=Math.max(2,Math.min(17.5,Math.log(scale/256)/Math.log(2)));
        double actual=256*Math.pow(2,z);
        return new Fit((w+e)/2,(n+s)/2-(top-bottom)/(2.0*actual),z);
    }
    static final class Camera {
        final double cx,cy,scale,cos,sin,pitch,tiltSin,focal;final float anchorX,anchorY;
        Camera(double lat,double lon,double zoom,double bearing,double tilt,int width,int height){
            cx=x(lon);cy=y(lat);scale=256*Math.pow(2,Math.max(2,Math.min(21,zoom)));
            double a=Math.toRadians(bearing);cos=Math.cos(a);sin=Math.sin(a);
            double radians=Math.toRadians(Math.max(0,Math.min(maxTilt(zoom),tilt)));
            pitch=Math.cos(radians);tiltSin=Math.sin(radians);
            focal=Math.max(1,Math.max(width,height)*1.25);
            anchorX=width*.5f;anchorY=height*(tilt>0?TILTED_ANCHOR:.5f);
        }
        double depth(double x,double y){return 1-((-(x-cx)*scale*sin+(y-cy)*scale*cos)*tiltSin/focal);}
        boolean segment(double x0,double y0,double x1,double y1,float[] a,float[] b){
            double d0=depth(x0,y0),d1=depth(x1,y1),near=.051;
            if(d0<near&&d1<near)return false;
            if(d0<near){double f=(near-d0)/(d1-d0);x0+=(x1-x0)*f;y0+=(y1-y0)*f;}
            else if(d1<near){double f=(near-d1)/(d0-d1);x1+=(x0-x1)*f;y1+=(y0-y1)*f;}
            screen(x0,y0,a);screen(x1,y1,b);return Float.isFinite(a[0])&&Float.isFinite(a[1])&&Float.isFinite(b[0])&&Float.isFinite(b[1]);
        }
        void screen(double x,double y,float[] out){
            double dx=(x-cx)*scale,dy=(y-cy)*scale;
            double lateral=dx*cos+dy*sin,forward=-dx*sin+dy*cos;
            // Pinhole camera on a tilted ground plane. Behind-camera points
            // are outside the visible domain, not reflected into the map.
            double depth=1-forward*tiltSin/focal;
            if(depth<.05){out[0]=Float.NaN;out[1]=Float.NaN;return;}
            out[0]=(float)(anchorX+lateral/depth);
            out[1]=(float)(anchorY+forward*pitch/depth);
        }
        GeoMath.Point unproject(float sx,float sy){
            double sy0=sy-anchorY,den=pitch+sy0*tiltSin/focal;
            if(den<=.05)return new GeoMath.Point(lat(cy),lon(cx));
            double forward=sy0/den,depth=1-forward*tiltSin/focal;
            double a=(sx-anchorX)*depth/scale,b=forward/scale;
            return new GeoMath.Point(lat(cy+a*sin+b*cos),lon(cx+a*cos-b*sin));
        }
    }
}
