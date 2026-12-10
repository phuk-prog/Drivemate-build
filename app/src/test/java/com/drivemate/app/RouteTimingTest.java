package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class RouteTimingTest {
    @Test public void slowRoadStillAheadKeepsItsOwnTravelTime(){
        RouteTiming t=new RouteTiming(new double[]{0,10000,11000},new double[]{0,300,600});
        assertEquals(300,t.remainingSeconds(10000));
        assertEquals(150,t.remainingSeconds(10500));
        assertEquals(0,t.remainingSeconds(11000));
    }
    @Test public void summaryFallbackDoesNotInventTraffic(){
        assertEquals(60,RouteTiming.proportional(1000,120).remainingSeconds(500));
        assertFalse(TrafficTimingPolicy.fresh(false,1000,2000));
    }
    @Test public void staleAndFutureTrafficAreNotCurrent(){
        assertTrue(TrafficTimingPolicy.fresh(true,1000,481000));
        assertFalse(TrafficTimingPolicy.fresh(true,1000,481001));
        assertFalse(TrafficTimingPolicy.fresh(true,2000,1000));
        assertTrue(TrafficTimingPolicy.label(true,1000,481001).contains("outdated"));
    }
    @Test(expected=IllegalArgumentException.class) public void decreasingTimingCannotBeAccepted(){
        new RouteTiming(new double[]{0,100,200},new double[]{0,60,30});
    }
}
