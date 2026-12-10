package com.drivemate.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class GpuXPolicyTest {
    @Test public void routePrefetchFollowsSpeedWithinBudget() {
        assertArrayEquals(new double[]{250,650},GpuXPolicy.lookahead(0),0);
        assertArrayEquals(new double[]{600,1500},GpuXPolicy.lookahead(30),0);
        assertArrayEquals(new double[]{1000,2400},GpuXPolicy.lookahead(500),0);
        assertArrayEquals(GpuXPolicy.lookahead(0),GpuXPolicy.lookahead(Double.NaN),0);
        assertArrayEquals(GpuXPolicy.lookahead(0),GpuXPolicy.lookahead(-5),0);
    }

    @Test public void highRefreshOnlyWhenBudgetAllows() {
        assertEquals(90,GpuXPolicy.frameCap(90,true,0,false,0));
        assertEquals(120,GpuXPolicy.frameCap(120,true,0,false,0));
        assertEquals(30,GpuXPolicy.frameCap(120,false,0,false,0));
        assertEquals(60,GpuXPolicy.frameCap(120,true,0,false,2));
        assertEquals(20,GpuXPolicy.frameCap(120,true,3,false,0));
        assertEquals(20,GpuXPolicy.frameCap(90,true,0,true,0));
        assertEquals(30,GpuXPolicy.frameCap(120,true,2,false,0));
    }

    @Test public void integralSwapDivisorsRespectCaps() {
        assertEquals(1,GpuXPolicy.swapInterval(59.94f,60));
        assertEquals(1,GpuXPolicy.swapInterval(90,90));
        assertEquals(1,GpuXPolicy.swapInterval(119.88f,120));
        assertEquals(4,GpuXPolicy.swapInterval(120,30));
        assertEquals(5,GpuXPolicy.swapInterval(90,20));
        assertEquals(2,GpuXPolicy.swapInterval(144,120));
        for(int hz:new int[]{60,90,120,144,165,240})
            for(int cap:new int[]{20,30,60,90,120})
                assertTrue(hz/(double)GpuXPolicy.swapInterval(hz,cap)<=cap);
    }

    @Test public void buildingsAppearEarlierAndBackOffWhenFramesGetSlow() {
        assertEquals(16.0,GpuXPolicy.buildingMinZoom(0),0);
        assertEquals(17.0,GpuXPolicy.buildingMinZoom(1),0);
        assertTrue(GpuXPolicy.buildingMinZoom(1)>GpuXPolicy.buildingMinZoom(0));
        // The software map draws extruded buildings from zoom 16, so the GPU map never lags behind it.
        assertTrue(GpuXPolicy.buildingMinZoom(0)<=16.0);
    }

    @Test public void sceneryQualityUsesHysteresisAndThermalProtection() {
        assertEquals(1,GpuXPolicy.quality(0,15,16.67,0));
        assertEquals(2,GpuXPolicy.quality(1,15,16.67,0));
        assertEquals(1,GpuXPolicy.quality(1,10,16.67,0));
        assertEquals(0,GpuXPolicy.quality(1,5,16.67,0));
        assertEquals(1,GpuXPolicy.quality(0,2,16.67,2));
        assertEquals(2,GpuXPolicy.quality(0,2,16.67,3));
    }
}
