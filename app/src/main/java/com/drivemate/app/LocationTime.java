package com.drivemate.app;
import android.location.Location;
import android.os.SystemClock;

/** Live location timing is in elapsed-realtime units; calendar/traffic dates stay wall-clock based. */
final class LocationTime {
    private static final long LEGACY_OFFSET=System.currentTimeMillis()-SystemClock.elapsedRealtime();
    private LocationTime(){}
    static long sampleMillis(Location fix){return FixTiming.sampleMillis(fix.getTime(),fix.getElapsedRealtimeNanos(),LEGACY_OFFSET);}
    static long ageMillis(Location fix){return fix==null?Long.MAX_VALUE:FixTiming.age(fix.getTime(),fix.getElapsedRealtimeNanos(),System.currentTimeMillis(),SystemClock.elapsedRealtimeNanos());}
    static long ageMillis(Location fix,long elapsedNow,long wallNow){
        return fix==null?Long.MAX_VALUE:FixTiming.ageAtMillis(fix.getTime(),fix.getElapsedRealtimeNanos(),wallNow,elapsedNow);
    }
    static boolean fresh(Location fix,long maxAge){return fix!=null&&maxAge>=0&&ageMillis(fix)<=maxAge;}
    static boolean freshForRouting(Location fix){
        return fresh(fix,LocationThresholds.MAX_NAVIGATION_FIX_AGE_MS)&&LocationDeliveryPolicy.coordinates(fix.getLatitude(),fix.getLongitude())
                &&fix.hasAccuracy()&&Float.isFinite(fix.getAccuracy())&&fix.getAccuracy()>=0&&fix.getAccuracy()<=LocationThresholds.MAX_NAVIGATION_ACCURACY_METRES;
    }
}
