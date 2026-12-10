package com.drivemate.app;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class SmoothFollowCameraTest {
    private final List<GeoMath.Point> east = Arrays.asList(
            new GeoMath.Point(53,-2.0),new GeoMath.Point(53,-1.985));
    private final RouteMotionIndex index = new RouteMotionIndex(east);

    private NavigationCamera.Frame target(double along, double zoom, double bearing, double ahead) {
        return new NavigationCamera.Frame(index.pointAt(along + 100), zoom, bearing, ahead);
    }

    @Test public void displaysIntermediatePositionsBetweenOneSecondGpsFixes() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,2,5,14,500,
                target(100,16,90,500),false,1000);
        SmoothFollowCamera.Frame first = motion.frame(1000);
        SmoothFollowCamera.Frame middle = motion.frame(1500);
        SmoothFollowCamera.Frame later = motion.frame(1900);
        assertTrue(middle.vehicle.lon > first.vehicle.lon);
        assertTrue(later.vehicle.lon > middle.vehicle.lon);
        assertTrue(later.predicted);
        assertTrue(middle.center.lon >= first.center.lon);
    }

    @Test public void moderateGpsAccuracyCanMoveSmoothlyWithoutSnappingRoadCenter() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        GeoMath.Point road = index.pointAt(100);
        // An urban fix displaced about 18 metres north of the route.
        GeoMath.Point coarse = new GeoMath.Point(road.lat + 0.00016, road.lon);
        motion.onGps(coarse,100,18,50,12,380,
                target(100,16,90,380),false,1000);
        SmoothFollowCamera.Frame begin = motion.frame(1000);
        SmoothFollowCamera.Frame halfway = motion.frame(1550);
        assertTrue(halfway.vehicle.lon > begin.vehicle.lon);
        assertEquals(coarse.lat, halfway.vehicle.lat, 0.00001);
    }

    @Test public void doesNotPredictCarPastUnconfirmedNextJunction() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,25,12,
                target(100,18,90,12),false,1000);
        motion.frame(1000);
        SmoothFollowCamera.Frame frame = motion.frame(1900);
        GeoMath.Point turnSafeLimit = index.pointAt(108.1);
        assertTrue(frame.vehicle.lon < turnSafeLimit.lon);
    }

    @Test public void avoidsRunawayDeadReckoningOnGpsDropout() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,1,5,25,500,
                target(100,16,90,500),false,1000);
        motion.frame(1000);
        // Past PREDICT_SECONDS (2.5 s) without a fix the car stops moving on its own.
        SmoothFollowCamera.Frame last = motion.frame(3600);
        SmoothFollowCamera.Frame muchLater = motion.frame(8000);
        assertFalse(last.predicted);
        assertEquals(last.vehicle.lon,muchLater.vehicle.lon,0.0000001);
    }

    @Test public void neverJumpsToAHighErrorGpsFix() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,6,300,
                target(100,16,90,300),false,1000);
        motion.frame(1000);
        GeoMath.Point far = new GeoMath.Point(53.01,-2.08);
        motion.onGps(far,800,120,100,20,300,
                target(700,19,270,300),false,2000);
        SmoothFollowCamera.Frame frame = motion.frame(2100);
        assertTrue(GeoMath.distance(frame.vehicle, far)>200);
        assertTrue(frame.zoom < 17);
        assertFalse(frame.predicted);
    }

    @Test public void smoothsZoomAndSuppressesSmallZoomHunting() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,8,500,
                target(100,16,90,500),false,1000);
        motion.frame(1000);
        motion.onGps(index.pointAt(110),110,0,5,8,490,
                target(110,16.10,90,490),false,2000);
        SmoothFollowCamera.Frame held = motion.frame(2100);
        assertEquals(16.0, held.zoom, 0.015);
        motion.onGps(index.pointAt(130),130,0,5,8,150,
                target(130,18,90,150),false,3000);
        double last = held.zoom;
        for (long now=3100;now<=4000;now+=100){
            SmoothFollowCamera.Frame step=motion.frame(now);
            assertTrue(step.zoom>=last-0.001);
            // The first frame follows a simulated long scheduler gap, so
            // its elapsed time is intentionally capped to 200ms. Later
            // frames are 100ms apart: the 1.1 zoom/s limit for a close junction applies.
            assertTrue(step.zoom-last <= (now == 3100 ? 0.221 : 0.111));
            last=step.zoom;
        }
        assertTrue(last>16 && last<18);
    }

    @Test public void approachingAJunctionZoomsInAsOneContinuousGlideWhileTheCarKeepsMoving() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,14,380,target(100,16,90,380),false,1000);
        motion.frame(1000);
        double lastZoom = 16, lastLon = index.pointAt(100).lon, biggestStep = 0;
        long now = 1000;
        for (int fix = 1; fix <= 8; fix++) {
            double along = 100 + fix * 14;
            double zoom = 16 + fix * 0.18;                     // a little closer at every fix
            now = 1000 + fix * 1000L;
            motion.onGps(index.pointAt(along),along,0,5,14,380 - fix * 14,
                    target(along,zoom,90,380 - fix * 14),false,now);
            for (long t = now; t < now + 1000; t += 50) {
                SmoothFollowCamera.Frame f = motion.frame(t);
                assertTrue("zoom only goes in", f.zoom >= lastZoom - 0.001);
                assertTrue("car never stops", f.vehicle.lon >= lastLon);
                biggestStep = Math.max(biggestStep, f.zoom - lastZoom);
                lastZoom = f.zoom; lastLon = f.vehicle.lon;
            }
        }
        assertTrue("zoomed in well past the start", lastZoom > 16.8);
        assertTrue("no jump in any 50 ms frame", biggestStep < 0.06);
    }

    @Test public void postTurnHoldsCloseZoomBeforeZoomingOut() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,8,45,
                target(100,18,90,45),false,1000);
        motion.frame(1000);
        motion.onGps(index.pointAt(130),130,0,5,8,850,
                target(130,15,90,850),false,2000);
        SmoothFollowCamera.Frame soon=motion.frame(2100);
        assertEquals(18.0,soon.zoom,0.005);
        motion.onGps(index.pointAt(160),160,0,5,8,820,
                target(160,15,90,820),false,4400);
        SmoothFollowCamera.Frame later=motion.frame(4500);
        assertTrue(later.zoom<18.0);
    }

    @Test public void bearingTakesShortestPathAroundNorth() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,5,10,300,
                target(100,16,350,300),false,1000);
        motion.frame(1000);
        motion.onGps(index.pointAt(120),120,0,5,10,280,
                target(120,16,10,280),false,2000);
        SmoothFollowCamera.Frame after=motion.frame(2100);
        assertTrue(after.bearing>345 || after.bearing<15);
    }

    @Test public void stationaryPreciseFixDrawsCarOnRouteNotBesideIt() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        GeoMath.Point road = index.pointAt(100);
        // Stopped at lights, a precise fix about 10 m beside the route line.
        GeoMath.Point beside = new GeoMath.Point(road.lat + 0.00009, road.lon);
        motion.onGps(beside, 100, 10, 5, 0, 300,
                target(100, 16, 90, 300), false, 1000);
        motion.frame(1000);
        motion.onGps(beside, 100, 10, 5, 0, 300,
                target(100, 16, 90, 300), false, 2000);
        SmoothFollowCamera.Frame frame = motion.frame(2100);
        assertEquals(road.lat, frame.vehicle.lat, 0.00001);
    }

    @Test public void stationaryImpreciseFixIsNotSnappedToRoute() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        GeoMath.Point road = index.pointAt(100);
        GeoMath.Point beside = new GeoMath.Point(road.lat + 0.00009, road.lon);
        // 40 m accuracy is too uncertain to claim the car is on the route.
        motion.onGps(beside, 100, 10, 40, 0, 300,
                target(100, 16, 90, 300), false, 1000);
        SmoothFollowCamera.Frame frame = motion.frame(1100);
        assertEquals(beside.lat, frame.vehicle.lat, 0.00001);
    }

    @Test public void stationaryGpsDoesNotSpinCamera() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,0,6,0,200,
                target(100,16,90,200),false,1000);
        motion.frame(1000);
        motion.onGps(index.pointAt(102),102,0,6,0,195,
                target(102,16,270,195),false,2000);
        assertEquals(90,motion.frame(2100).bearing,0.001);
    }

    @Test public void tiltingSlowsSmoothlyAsJunctionGetsCloser() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        NavigationCamera.Frame far = new NavigationCamera.Frame(
                index.pointAt(200), 16, 90, 500, 200, 48);
        motion.onGps(index.pointAt(100), 100, 0, 5, 8, 500,
                far, false, 1000);
        assertEquals(48, motion.frame(1000).tilt, 0.001);
        NavigationCamera.Frame near = new NavigationCamera.Frame(
                index.pointAt(210), 18, 90, 70, 210, 28);
        motion.onGps(index.pointAt(110), 110, 0, 5, 8, 70,
                near, false, 2000);
        SmoothFollowCamera.Frame partial = motion.frame(2100);
        assertTrue(partial.tilt < 48 && partial.tilt > 28);
        assertTrue(partial.tilt >= 43.99); // 20 deg/s capped to a 200 ms frame
        assertTrue(motion.frame(2200).tilt < partial.tilt);
    }

    @Test public void northUpCameraDoesNotEraseTrueVehicleHeading() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100), 100, 0, 5, 8, 500,
                target(100, 16, 90, 500), true, 1000);
        SmoothFollowCamera.Frame frame = motion.frame(1000);
        assertEquals(0, frame.bearing, 0.001);
        assertEquals(90, frame.travelBearing, 1);
        assertEquals(90, CameraHeadingPolicy.screenDegrees(
                frame.travelBearing, frame.bearing), 1);
    }

    @Test public void lateFixDoesNotStopTheCar() {
        // Fixes usually come about once a second but can be 1.6 s apart: the car keeps moving.
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,1,5,14,800,target(100,16,90,800),false,1000);
        double last = -1;
        for (long now = 1000; now <= 2600; now += 33) {
            SmoothFollowCamera.Frame f = motion.frame(now);
            if (now >= 1100) assertTrue("still moving at " + now, f.along > last);
            last = f.along;
        }
        // Moved roughly at its speed (14 m/s for 1.6 s), not stalled and not running away.
        assertTrue(last > 115 && last < 128);
    }

    @Test public void fixBehindThePredictionSlowsTheCarWithoutPullingItBack() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,1,5,14,800,target(100,16,90,800),false,1000);
        double along = 0;
        for (long now = 1000; now <= 2000; now += 33) along = motion.frame(now).along;
        // The next fix says the car is a few metres behind where it was shown.
        motion.onGps(index.pointAt(along - 4),along - 4,1,5,14,800,target(along - 4,16,90,800),false,2000);
        double previous = along;
        for (long now = 2033; now <= 2600; now += 33) {
            double now_ = motion.frame(now).along;
            assertTrue(now_ >= previous);
            previous = now_;
        }
        assertTrue(previous > along);
    }

    @Test public void frameReportsTheShownCarsRouteDistance() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        motion.onGps(index.pointAt(100),100,1,5,0,800,target(100,16,90,800),false,1000);
        SmoothFollowCamera.Frame f = motion.frame(1000);
        assertEquals(100, f.along, 0.5);
        assertSame(f, motion.latest());
    }

    @Test public void weakFixStartGoesStraightToEachNewView() {
        SmoothFollowCamera motion = new SmoothFollowCamera(index);
        // Start in a car park: weak fix, first view before the junction is framed.
        motion.onGps(index.pointAt(10),10,5,90,0,50,target(10,16,90,50),false,1000);
        motion.onGps(index.pointAt(10),10,5,90,0,50,target(10,18.5,90,50),false,1600);
        assertEquals(18.5, motion.frame(1600).zoom, 0.001);
        // After a precise fix the camera eases again.
        motion.onGps(index.pointAt(12),12,2,5,1,48,target(12,18.5,90,48),false,2600);
        motion.onGps(index.pointAt(14),14,2,5,1,46,target(14,16.5,90,46),false,5000);
        assertTrue(motion.frame(5000).zoom > 16.6);
    }
}
