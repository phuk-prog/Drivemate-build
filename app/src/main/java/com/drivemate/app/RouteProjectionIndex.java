package com.drivemate.app;
import java.util.List;

/** Immutable coefficients for the same nearest-segment projection as GeoMath.project.
 * No approximate snap, no change of tie order or GPS confirmation rules. */
final class RouteProjectionIndex {
    private static final double METRES_PER_DEGREE=Math.PI*6371000.0/180;
    private final GeoMath.Point[] points;
    private final double[] cosine,dx,dy,length,offset;
    RouteProjectionIndex(List<GeoMath.Point> path){
        points=path.toArray(new GeoMath.Point[0]);
        int n=Math.max(0,points.length-1);
        cosine=new double[n];dx=new double[n];dy=new double[n];length=new double[n];offset=new double[n+1];
        for(int i=0;i<n;i++){
            GeoMath.Point a=points[i],b=points[i+1];
            cosine[i]=Math.cos(Math.toRadians((a.lat+b.lat)*.5));
            dx[i]=(b.lon-a.lon)*cosine[i]*METRES_PER_DEGREE;
            dy[i]=(b.lat-a.lat)*METRES_PER_DEGREE;
            length[i]=GeoMath.distance(a,b);offset[i+1]=offset[i]+length[i];
        }
    }
    GeoMath.Progress project(GeoMath.Point gps){
        if(points.length==0)return new GeoMath.Progress(0,Double.POSITIVE_INFINITY,0);
        if(points.length==1)return new GeoMath.Progress(0,GeoMath.distance(points[0],gps),0);
        double best=Double.POSITIVE_INFINITY,along=0;
        for(int i=0;i<length.length;i++){
            GeoMath.Point a=points[i];
            double gx=(gps.lon-a.lon)*cosine[i]*METRES_PER_DEGREE,gy=(gps.lat-a.lat)*METRES_PER_DEGREE;
            double square=dx[i]*dx[i]+dy[i]*dy[i];
            double t=square<.001?0:Math.max(0,Math.min(1,(gx*dx[i]+gy*dy[i])/square));
            double off=Math.hypot(gx-t*dx[i],gy-t*dy[i]);
            if(off<best){best=off;along=offset[i]+t*length[i];}
        }
        return new GeoMath.Progress(along,best,offset[length.length]);
    }
}
