package com.drivemate.app;
import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** Route computation and replacement policy, independent of the presentation. */
final class SessionRouting {
    enum Kind { INSTALL, UNCERTAIN, MOVED, ALIGNMENT, OFFER_FASTER, OFFER_UNVERIFIED, NEAR_TURN, NO_SAVING }
    static final class Decision {
        final Kind kind;final int saving;final long assessedElapsed=android.os.SystemClock.elapsedRealtime();
        Decision(Kind kind,int saving){this.kind=kind;this.saving=saving;}
    }
    static TomTomApi.Route calculate(Context app,GeoMath.Point start,GeoMath.Point end,double bearing)throws Exception{
        return calculate(app,start,end,bearing,false,message->{});
    }
    static TomTomApi.Route calculate(Context app,GeoMath.Point start,GeoMath.Point end,double bearing,
                                     boolean prepareArea,LocalRoutingPack.Progress progress)throws Exception{
        SharedPreferences prefs=app.getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);
        String key=prefs.getString("incident_enhancement_key","");
        if(!NativeEnhancementPolicy.enabled(prefs.getBoolean("incident_enhancement_consent",false),key))key="";
        boolean online=false;
        try{
            ConnectivityManager cm=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if(cm!=null){Network n=cm.getActiveNetwork();NetworkCapabilities c=n==null?null:cm.getNetworkCapabilities(n);online=c!=null&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);}
        }catch(SecurityException ignored){}
        final String fallbackKey=key;final boolean connected=online;
        RoutePreferences options=new DriveSettingsRepository(app).routePreferences();
        // The optional provider is not passed avoidance options. Never use it for a restricted request.
        TomTomApi.Route result=options.choose(
                ()->new NativeRegionalRouter(app,options).preview(start,end,bearing,prepareArea,progress),
                ()->OnlineFirst.route(fallbackKey,start,end,connected));
        if(result==null)throw new java.io.IOException("No local route. Download a routing area covering the journey, or enable the optional TomTom fallback.");
        result.prepareBridge();return result;
    }
    /** A second, genuinely different route for the preview (local routes only); throws when none is distinct and fast enough. */
    static TomTomApi.Route alternative(Context app,GeoMath.Point start,GeoMath.Point end,TomTomApi.Route primary)throws Exception{
        RoutePreferences options=new DriveSettingsRepository(app).routePreferences();
        TomTomApi.Route alt=new NativeRegionalRouter(app,options).alternative(start,end,Double.NaN,primary);
        alt.prepareBridge();return alt;
    }
    static Decision assess(boolean first,boolean active,TomTomApi.Route oldRoute,TomTomApi.Route candidate,GeoMath.Point start,Location fix,boolean lostRoute,int mode,long now){
        GeoMath.Progress old=null;boolean off=false;
        if(!first&&active&&oldRoute!=null){
            old=oldRoute.projectionIndex.project(start);
            off=lostRoute||fix!=null&&fix.hasAccuracy()&&ReroutePolicy.offRoute(old.offRouteMetres,fix.getAccuracy());
        }
        GeoMath.Point current=fix==null?null:new GeoMath.Point(fix.getLatitude(),fix.getLongitude());
        RouteUpdatePolicy.Gate gate=RouteUpdatePolicy.gate(first,active,oldRoute!=null,fix!=null&&fix.hasAccuracy(),fix==null?0:fix.getAccuracy(),
                fix==null?Long.MAX_VALUE:LocationTime.ageMillis(fix),current==null?Double.MAX_VALUE:GeoMath.distance(current,start),off,old==null?0:old.offRouteMetres);
        switch(gate){
            case RETAIN_UNCERTAIN_GPS:return new Decision(Kind.UNCERTAIN,0);
            case RETAIN_GPS_MOVED:
                if(current==null)return new Decision(Kind.MOVED,0);
                GeoMath.Progress moved=candidate.projectionIndex.project(current);
                if(!RouteUpdatePolicy.carIsOnNewRoute(moved.offRouteMetres,moved.alongMetres,fix.hasAccuracy()?fix.getAccuracy():99f))return new Decision(Kind.MOVED,0);
                // A stale origin must not bypass the driver's alternative-route preference.
                if(!off&&old!=null)break;
                return new Decision(Kind.INSTALL,0);
            case RETAIN_ALIGNMENT:return new Decision(Kind.ALIGNMENT,0);
            case INSTALL:return new Decision(Kind.INSTALL,0);
            default:break;
        }
        if(old==null)return new Decision(Kind.INSTALL,0);
        boolean different=RouteIntelligence.genuinelyDifferentIndexed(oldRoute.motionIndex,old.alongMetres,candidate.motionIndex);
        int oldSeconds=(int)Math.min(Integer.MAX_VALUE,oldRoute.remainingSeconds(old.alongMetres));
        boolean fresh=oldRoute.trafficFresh(now)&&candidate.trafficFresh(now);
        int saving=fresh?RouteIntelligence.meaningfulSaving(oldSeconds,candidate.timeSeconds,different):0;
        double next=-1;
        for(double offset:oldRoute.instructionOffsets)if(offset>old.alongMetres){next=offset-old.alongMetres;break;}
        switch(RouteUpdatePolicy.compare(different,saving,fresh,mode,next)){
            case OFFER_FASTER:return new Decision(Kind.OFFER_FASTER,saving);
            case OFFER_UNVERIFIED:return new Decision(Kind.OFFER_UNVERIFIED,0);
            case RETAIN_NEAR_MANOEUVRE:return new Decision(Kind.NEAR_TURN,0);
            case RETAIN_NO_SAVING:return new Decision(Kind.NO_SAVING,0);
            default:return new Decision(Kind.INSTALL,0);
        }
    }
}
