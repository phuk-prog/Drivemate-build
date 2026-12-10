package com.drivemate.app;
import static org.junit.Assert.*;
import java.util.*;
import org.json.*;
import org.junit.Test;
public class FreeDriveCamerasTest {
    // Car at 52.0, -1.0 heading north (0 deg).
    private static final GeoMath.Point AT=new GeoMath.Point(52.0,-1.0);
    private static JSONArray cam(long id,double lat,double lon,String extra)throws Exception{
        JSONObject t=new JSONObject("{\"highway\":\"speed_camera\",\"maxspeed\":\"40 mph\""+extra+"}");
        return new JSONArray().put(id).put(Math.round(lat*1e6)).put(Math.round(lon*1e6)).put(t);
    }
    // 0.002 deg latitude is about 222 m.
    @Test public void cameraAheadOnLineIsFound()throws Exception{
        FreeDriveCameras.Hit h=FreeDriveCameras.ahead(Arrays.asList(cam(1,52.002,-1.0,"")),AT,0,15);
        assertNotNull(h);assertEquals(1,h.id);assertEquals(222,h.distance,5);assertEquals("40 mph",h.maxspeed);
    }
    @Test public void behindOrBesideOrTooFarIsIgnored()throws Exception{
        assertNull(FreeDriveCameras.ahead(Arrays.asList(cam(1,51.998,-1.0,"")),AT,0,15));
        assertNull(FreeDriveCameras.ahead(Arrays.asList(cam(2,52.002,-0.99,"")),AT,0,15));
        assertNull(FreeDriveCameras.ahead(Arrays.asList(cam(3,52.02,-1.0,"")),AT,0,15));
        assertNull(FreeDriveCameras.ahead(Arrays.asList(cam(4,52.0001,-1.0,"")),AT,0,15));
    }
    @Test public void slowOrUnknownHeadingGivesNoWarning()throws Exception{
        List<JSONArray> c=Arrays.asList(cam(1,52.002,-1.0,""));
        assertNull(FreeDriveCameras.ahead(c,AT,0,1));
        assertNull(FreeDriveCameras.ahead(c,AT,Double.NaN,15));
    }
    @Test public void cameraFacingOtherWayIsIgnored()throws Exception{
        assertNull(FreeDriveCameras.ahead(Arrays.asList(cam(1,52.002,-1.0,",\"drivemate:direction\":\"S\"")),AT,0,15));
        assertNotNull(FreeDriveCameras.ahead(Arrays.asList(cam(1,52.002,-1.0,",\"drivemate:direction\":\"N\"")),AT,0,15));
    }
    @Test public void nearestWinsAndEachCameraAnnouncedOnce()throws Exception{
        FreeDriveCameras f=new FreeDriveCameras();
        FreeDriveCameras.Hit h=FreeDriveCameras.ahead(Arrays.asList(cam(2,52.004,-1.0,""),cam(1,52.002,-1.0,"")),AT,0,15);
        assertEquals(1,h.id);
        assertTrue(f.announce(h));assertFalse(f.announce(h));
        f.reset();assertTrue(f.announce(h));
    }
    @Test public void lookaheadGrowsWithSpeedWithinBounds(){
        assertEquals(250,FreeDriveCameras.lookahead(5),0);
        assertEquals(500,FreeDriveCameras.lookahead(20),0);
        assertEquals(700,FreeDriveCameras.lookahead(40),0);
    }
}
