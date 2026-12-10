package com.drivemate.app;

/** Bounds provider-cache delivery; quality, matching and guidance checks remain independent. */
final class LocationDeliveryPolicy {
    private LocationDeliveryPolicy(){}
    static final class Stamp {
        final long wallMillis,elapsedNanos;
        Stamp(long wallMillis,long elapsedNanos){this.wallMillis=wallMillis;this.elapsedNanos=elapsedNanos;}
    }
    static boolean fresh(Stamp fix,long wallNow,long elapsedNow,long maxAgeMillis){
        return fix!=null&&maxAgeMillis>=0&&FixTiming.age(fix.wallMillis,fix.elapsedNanos,wallNow,elapsedNow)<=maxAgeMillis;
    }
    static boolean newer(Stamp previous,Stamp next){
        if(next==null)return false;
        if(previous==null)return true;
        if(previous.elapsedNanos>0&&next.elapsedNanos>0)return next.elapsedNanos>previous.elapsedNanos;
        return next.wallMillis>previous.wallMillis;
    }
    static boolean coordinates(double lat,double lon){return Double.isFinite(lat)&&Double.isFinite(lon)&&Math.abs(lat)<=85&&Math.abs(lon)<=180;}
}
