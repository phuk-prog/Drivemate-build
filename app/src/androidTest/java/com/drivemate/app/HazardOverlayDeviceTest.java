package com.drivemate.app;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

/** Exercise the real controller -> view -> GPU overlay snapshot on an Android device. */
@RunWith(AndroidJUnit4.class)
public class HazardOverlayDeviceTest {
    private static GeoMath.Point point(double metres,double east){
        return new GeoMath.Point(51+metres/111195,east/69977);
    }
    private static int[] row(double metres,double east){
        GeoMath.Point p=point(metres,east);
        return new int[]{(int)Math.round(p.lat*1e7),(int)Math.round(p.lon*1e7),1};
    }
    private static NativeMapView.Overlay snapshot(NativeMapView view)throws Exception{
        Method m=NativeMapView.class.getDeclaredMethod("overlay");m.setAccessible(true);
        return (NativeMapView.Overlay)m.invoke(view);
    }
    @Test public void navigationStateAndRouteControlEveryHazardSnapshot()throws Exception{
        Instrumentation ins=InstrumentationRegistry.getInstrumentation();
        Context app=ins.getTargetContext();
        MainActivity activity=(MainActivity)ins.startActivitySync(new Intent(app,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            Field f=MainActivity.class.getDeclaredField("vectorMap");f.setAccessible(true);
            NativeMapController map=(NativeMapController)f.get(activity);
            assertNotNull(map);
            ins.runOnMainSync(()->{
                try{
                    NativeMapView view=map.mapView();
                    map.setNavigationDetail(false);
                    view.setRoute(Arrays.asList(point(0,0),point(1000,0)));
                    view.setProgressOnly(100);
                    view.setRoadside(Arrays.asList(row(200,0),row(95,0),row(405,0),row(200,30)));
                    long now=System.currentTimeMillis();
                    view.setIncidents(Arrays.asList(
                        new LiveTrafficIncidents.Event("ahead","Roadworks",9,0,Collections.singletonList(point(200,0))),
                        new LiveTrafficIncidents.Event("off-route","Roadworks",9,0,Collections.singletonList(point(200,30))),
                        new LiveTrafficIncidents.Event("expired","Roadworks",9,now-1,Collections.singletonList(point(220,0)))),now);
                    assertTrue("Preview roadside",snapshot(view).roadside.isEmpty());
                    assertTrue("Preview incidents",snapshot(view).incidents.isEmpty());
                    map.setNavigationDetail(true);
                    assertEquals("Only route ahead roadside",1,snapshot(view).roadside.size());
                    assertEquals("Only current route incident",1,snapshot(view).incidents.size());
                    // Repeat without input changes: exercise cached snapshots.
                    assertEquals(1,snapshot(view).roadside.size());
                    map.setNavigationDetail(false);
                    assertTrue("Stop roadside",snapshot(view).roadside.isEmpty());
                    assertTrue("Stop incidents",snapshot(view).incidents.isEmpty());
                    map.setNavigationDetail(true);
                    assertEquals("Restart clears empty cache",1,snapshot(view).roadside.size());
                    view.setProgressOnly(250);
                    assertEquals("Future hazard enters lookahead as progress advances",1,snapshot(view).roadside.size());
                    assertTrue("Passed incident",snapshot(view).incidents.isEmpty());
                    view.setProgressOnly(450);
                    assertTrue("All roadside hazards passed",snapshot(view).roadside.isEmpty());
                    view.setRoute(Arrays.asList(point(0,100),point(1000,100)));
                    view.setProgressOnly(100);
                    assertTrue("Reroute roadside",snapshot(view).roadside.isEmpty());
                    assertTrue("Reroute incident",snapshot(view).incidents.isEmpty());
                    view.setRoute(Collections.emptyList());
                    assertTrue("Missing route roadside",snapshot(view).roadside.isEmpty());
                    assertTrue("Missing route incident",snapshot(view).incidents.isEmpty());
                    map.setNavigationDetail(false);
                }catch(Exception e){throw new AssertionError(e);}
            });
        }finally{ins.runOnMainSync(activity::finish);}
    }
}
