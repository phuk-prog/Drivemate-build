package com.drivemate.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class GpuRoutePolicyTest {
    @Test public void routeLayersRemainDistinctAtEveryZoom(){
        for(double z:new double[]{2,8,14,16,21,Double.NaN}){
            float halo=GpuRoutePolicy.widthDp(z,0),edge=GpuRoutePolicy.widthDp(z,1),fill=GpuRoutePolicy.widthDp(z,2);
            org.junit.Assert.assertTrue(halo>edge&&edge>fill&&fill>=2&&halo<=14);
        }
    }
    @Test public void overviewRouteDoesNotBecomeBlueMass(){
        assertEquals(2f,GpuRoutePolicy.widthDp(8,2),0f);
        assertTrue(GpuRoutePolicy.widthDp(11,0)<GpuRoutePolicy.widthDp(17,0));
        assertTrue(GpuRoutePolicy.widthDp(20,2)>GpuRoutePolicy.widthDp(13,2));
    }
    @Test public void progressIsFiniteAndNonNegative() {
        assertEquals(0f, GpuRoutePolicy.progress(-1), 0f);
        assertEquals(0f, GpuRoutePolicy.progress(Double.NaN), 0f);
        assertEquals(0f, GpuRoutePolicy.progress(Double.POSITIVE_INFINITY), 0f);
        assertEquals(123.25f, GpuRoutePolicy.progress(123.25), 0f);
        assertEquals(Float.MAX_VALUE, GpuRoutePolicy.progress(Double.MAX_VALUE), 0f);
    }

    @Test public void binarySearchIncludesSegmentContainingProgress() {
        float[] ends = {10, 20, 30, 100};
        assertEquals(0, GpuRoutePolicy.firstSegment(ends, 0));
        assertEquals(0, GpuRoutePolicy.firstSegment(ends, 10));
        assertEquals(1, GpuRoutePolicy.firstSegment(ends, 10.01f));
        assertEquals(2, GpuRoutePolicy.firstSegment(ends, 30));
        assertEquals(3, GpuRoutePolicy.firstSegment(ends, 99));
        assertEquals(3, GpuRoutePolicy.firstSegment(ends, 100));
        assertEquals(4, GpuRoutePolicy.firstSegment(ends, 101));
        assertEquals(0, GpuRoutePolicy.firstSegment(new float[0], 1));
    }

    @Test public void duplicateOffsetsAndBackwardProgressAreDeterministic() {
        float[] ends = {5, 10, 10, 10, 20, 30};
        assertEquals(1, GpuRoutePolicy.firstSegment(ends, 10));
        assertEquals(4, GpuRoutePolicy.firstSegment(ends, 10.01f));
        assertEquals(5, GpuRoutePolicy.firstSegment(ends, 25));
        assertEquals(0, GpuRoutePolicy.firstSegment(ends, 2));
    }
}
