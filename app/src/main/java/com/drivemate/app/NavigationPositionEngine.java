package com.drivemate.app;
import android.location.Location;
import android.location.LocationManager;

/** GPS display preparation and ordered matching; matching is owned by the
 * session guidance worker, not the Activity's display position engine. */
final class NavigationPositionEngine {
    private final LocationPipeline quality=new LocationPipeline();
    private final VehicleFilter filter=new VehicleFilter();
    private NavigationMatch matcher;
    private volatile TomTomApi.Route route;
    static final class Prepared {
        final TomTomApi.Route owner;
        final GeoMath.Progress progress;
        final FixQualityPolicy.Sample sample;
        final LocationPipeline.Prepared quality;
        final VehicleFilter.Prepared smoothing;
        final double expectedSpeed;
        Prepared(TomTomApi.Route owner,GeoMath.Progress progress,FixQualityPolicy.Sample sample,LocationPipeline.Prepared quality,VehicleFilter.Prepared smoothing,double expectedSpeed){
            this.owner=owner;this.progress=progress;this.sample=sample;this.quality=quality;this.smoothing=smoothing;this.expectedSpeed=expectedSpeed;
        }
    }
    static FixQualityPolicy.Sample sample(Location fix){
        String provider=fix.getProvider();
        int source="fused".equals(provider)?FixQualityPolicy.SOURCE_FUSED:LocationManager.GPS_PROVIDER.equals(provider)?FixQualityPolicy.SOURCE_GPS:FixQualityPolicy.SOURCE_NETWORK;
        return new FixQualityPolicy.Sample(fix.getLatitude(),fix.getLongitude(),LocationTime.sampleMillis(fix),fix.hasAccuracy()?fix.getAccuracy():99f,source);
    }
    private static GeoMath.Point point(Location fix){return new GeoMath.Point(fix.getLatitude(),fix.getLongitude());}
    private static double heading(Location fix){return fix.hasBearing()&&(!fix.hasBearingAccuracy()||fix.getBearingAccuracyDegrees()<=30)?fix.getBearing():Double.NaN;}
    Prepared prepare(Location fix){
        TomTomApi.Route owner=route;
        GeoMath.Point point=point(fix);
        FixQualityPolicy.Sample sample=sample(fix);
        LocationPipeline.Prepared q=quality.prepare(sample);
        VehicleFilter.Prepared smoothing=filter.prepare(point,LocationTime.sampleMillis(fix),sample.accuracyMetres,fix.hasSpeed()?fix.getSpeed():0f);
        GeoMath.Progress progress=owner==null?null:owner.projectionIndex.project(point);
        double speed=0;
        if(owner!=null&&progress!=null&&owner.speedSections!=null)for(RouteIntelligence.SpeedSection section:owner.speedSections){
            if(progress.alongMetres>=section.start&&progress.alongMetres<=section.end){speed=section.kmh/3.6;break;}
        }
        return new Prepared(owner,progress,sample,q,smoothing,speed);
    }
    LocationPipeline.Decision accept(FixQualityPolicy.Sample sample,boolean mock,Prepared prepared){
        return quality.offerPrepared(sample,mock,prepared==null?null:prepared.quality);
    }
    GeoMath.Point smooth(Location fix,Prepared prepared){
        return filter.applyPrepared(point(fix),LocationTime.sampleMillis(fix),fix.hasAccuracy()?fix.getAccuracy():99f,fix.hasSpeed()?fix.getSpeed():0f,prepared==null?null:prepared.smoothing);
    }
    void installRoute(TomTomApi.Route route,TomTomApi.Destination destination){matcher=null;this.route=route;}
    void resetSmoothing(){filter.reset();}
    NavigationMatch.State match(TomTomApi.Route route,Location fix,float accuracy){
        if(matcher==null)matcher=route.initialMatcher==null?new NavigationMatch(route.points):route.initialMatcher.fork();
        GeoMath.Point point=point(fix);
        return matcher.match(point,accuracy,fix.hasSpeed()?fix.getSpeed():0f,heading(fix),LocationTime.sampleMillis(fix),route.projectionIndex.project(point));
    }
    int instruction(double[] offsets,double along,int previous){return matcher.instruction(offsets,along,previous);}
    LocationPipeline diagnostics(){return quality;}
}
