package com.drivemate.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TiltByZoomTest {
    @Test public void maximumTiltRisesWithZoomLikeGoogle() {
        assertEquals(30, NativeMapProjection.maxTilt(8), 1e-9);
        assertEquals(30, NativeMapProjection.maxTilt(10), 1e-9);
        assertEquals(37.5, NativeMapProjection.maxTilt(12), 1e-9);
        assertEquals(45, NativeMapProjection.maxTilt(14), 1e-9);
        assertEquals(55, NativeMapProjection.maxTilt(15), 1e-9);
        assertEquals(55, NativeMapProjection.maxTilt(19), 1e-9);
        assertEquals(30, NativeMapProjection.maxTilt(Double.NaN), 1e-9);
    }

    @Test public void cameraAppliesTheLimit() {
        NativeMapProjection.Camera wide = new NativeMapProjection.Camera(53.4, -2.16, 11, 0, 55, 1080, 2000);
        NativeMapProjection.Camera close = new NativeMapProjection.Camera(53.4, -2.16, 17, 0, 55, 1080, 2000);
        assertEquals(Math.sin(Math.toRadians(33.75)), wide.tiltSin, 1e-9);
        assertEquals(Math.sin(Math.toRadians(55)), close.tiltSin, 1e-9);
        assertTrue(close.tiltSin > wide.tiltSin);
    }
}
