package com.drivemate.app;
import android.location.Location;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.*;
import static org.junit.Assert.*;

/** Synthetic GPS scenarios on Android. No actual phone clock or live location is changed. */
@RunWith(AndroidJUnit4.class)
public class GpsSystemScenarioTest {
    @Test public void detachedGuidanceAcceptsMonotonicFixAfterWallRollback()throws Exception{
        android.content.Context app=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        List<GeoMath.Point> points=Arrays.asList(new GeoMath.Point(53.4,-2.16),new GeoMath.Point(53.402,-2.16));
        TomTomApi.Route route=new TomTomApi.Route(points,Collections.emptyList(),GeoMath.length(points),60,0,Collections.emptyList(),Collections.emptyList(),Collections.emptyList(),"Synthetic GPS");
        NavigationSessionRuntime session=new NavigationSessionRuntime();
        java.util.concurrent.CountDownLatch first=new java.util.concurrent.CountDownLatch(1),second=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger received=new java.util.concurrent.atomic.AtomicInteger();
        session.attachScreen(new NavigationSessionRuntime.Screen(){
            public void engineResult(NavigationFixProcessor.Result result){if(!result.stale&&result.match!=null){if(received.incrementAndGet()==1)first.countDown();else second.countDown();}}
            public void engineRouting(boolean value,String message){}public void engineRoute(TomTomApi.Route value){}
            public void engineOffer(TomTomApi.Route value,GeoMath.Point start,int saving,boolean faster){}
        });
        try{
            session.route(route,new TomTomApi.Destination("Synthetic GPS","",points.get(1)));session.driving(true);
            session.startEngine(app,null,0,0,0);
            Location current=fix(System.currentTimeMillis(),SystemClock.elapsedRealtime());current.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            session.engineFix(current);assertTrue("First real engine result missing",first.await(5,java.util.concurrent.TimeUnit.SECONDS));
            SystemClock.sleep(20);
            Location rolled=fix(System.currentTimeMillis()-600000,SystemClock.elapsedRealtime());rolled.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            session.engineFix(rolled);assertTrue("Wall clock rollback blocked monotonic engine fix",second.await(5,java.util.concurrent.TimeUnit.SECONDS));
        }finally{session.end();session.dispose();}
    }
    @Test public void nanosecondMeasurementCanBeFreshWithinItsMillisecond(){
        long now=SystemClock.elapsedRealtime();Location fresh=fix(System.currentTimeMillis(),now);
        fresh.setElapsedRealtimeNanos(now*1000000L+123);
        assertEquals(0,LocationTime.ageMillis(fresh,now,System.currentTimeMillis()));
        assertEquals(Long.MAX_VALUE,LocationTime.ageMillis(fresh,now-1,System.currentTimeMillis()));
    }
    @Test public void clockRollbackDoesNotStaleAValidMonotonicMeasurement(){
        List<GeoMath.Point> points=Arrays.asList(new GeoMath.Point(53.4,-2.16),new GeoMath.Point(53.402,-2.16));
        TomTomApi.Route route=new TomTomApi.Route(points,Collections.emptyList(),GeoMath.length(points),60,0,Collections.emptyList(),Collections.emptyList(),Collections.emptyList(),"DriveMate");
        NavigationFixProcessor processor=new NavigationFixProcessor(route,new TomTomApi.Destination("Synthetic","",points.get(1)));
        long now=SystemClock.elapsedRealtime(),at=now-3000,wall=System.currentTimeMillis();
        Location first=fix(wall,at),next=fix(wall-600000,at+1000);
        assertFalse(processor.evaluate(first,at,wall,0,0,0,false).stale);
        NavigationFixProcessor.Result result=processor.evaluate(next,at+1000,wall-600000,0,0,0,false);
        assertFalse(result.stale);assertNotNull(result.match);assertNotEquals(NavigationMatch.Reason.DUPLICATE,result.match.reason);
        assertTrue(processor.evaluate(first,at+20000,wall-600000,0,0,0,false).stale);
    }
    private static Location fix(long wall,long mono){Location fix=new Location("gps");fix.setLatitude(53.4);fix.setLongitude(-2.16);fix.setAccuracy(5);fix.setSpeed(10);fix.setBearing(0);fix.setTime(wall);fix.setElapsedRealtimeNanos(mono*1000000L);return fix;}
    @Test public void parallelRoadAmbiguityDoesNotBecomeConfirmedGuidance(){
        List<GeoMath.Point> path=Arrays.asList(new GeoMath.Point(53,0),new GeoMath.Point(53.0005,0),new GeoMath.Point(53.0005,.00005),new GeoMath.Point(53,.00005));
        NavigationMatch.State result=new NavigationMatch(path).match(new GeoMath.Point(53.00025,.000025),5,0,Double.NaN,1000);
        assertFalse(result.confident);assertEquals(NavigationMatch.Reason.AMBIGUOUS,result.reason);
    }
    @Test public void recoveryNeedsThreeConsistentMeasurements(){
        NavigationMatch matcher=new NavigationMatch(Arrays.asList(new GeoMath.Point(51,0),new GeoMath.Point(51.02,0)));
        assertTrue(matcher.match(new GeoMath.Point(51.0001,0),5,10,0,1000).confident);
        assertFalse(matcher.match(new GeoMath.Point(51.002,0),5,10,0,2000).confident);
        assertFalse(matcher.match(new GeoMath.Point(51.002,0),5,10,0,10000).confident);
        assertFalse(matcher.match(new GeoMath.Point(51.0021,0),5,10,0,11000).confident);
        assertTrue(matcher.match(new GeoMath.Point(51.0022,0),5,10,0,12000).reacquired);
    }
    @Test public void tunnelBridgeIsAlwaysLabelledEstimateAndBounded(){
        List<GeoMath.Point> path=new ArrayList<>();for(int i=0;i<=50;i++)path.add(new GeoMath.Point(53+i*.0009,-2));
        RouteDeadReckoner bridge=new RouteDeadReckoner();bridge.setRoute(path);bridge.setTunnelSpans(Collections.singletonList(new double[]{150,900}));
        bridge.onFix(GeoMath.pointAtDistance(path,200),5,1000,20,0);
        RouteDeadReckoner.Estimate estimate=bridge.estimate(34000);assertNotNull(estimate);assertTrue(estimate.estimated);assertTrue(estimate.inTunnel);
        assertNull(bridge.estimate(1000+LocationThresholds.TUNNEL_BRIDGE_MAX_MS+1));
    }
}
