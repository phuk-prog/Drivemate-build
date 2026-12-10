package com.drivemate.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class StockportNavigationRegressionTest {
    private static GeoMath.Point p(double lat,double lon){return new GeoMath.Point(lat,lon);}
    @Test public void shortFirstExitCardIncludesExitRoadForEntryAndExit() throws Exception {
        List<GeoMath.Point> path=Arrays.asList(p(53.398,-2.200),p(53.398,-2.201),
                p(53.39796,-2.20102),p(53.3976,-2.20102));
        double entry=GeoMath.distance(path.get(0),path.get(1));
        double exit=entry+GeoMath.distance(path.get(1),path.get(2));
        List<TomTomApi.Instruction> steps=Arrays.asList(
                new TomTomApi.Instruction(entry,"Take first exit","ROUNDABOUT","ROUNDABOUT",1,-90,"Exit road",""),
                new TomTomApi.Instruction(exit,"Exit the roundabout","ROUNDABOUT_EXIT","ROUNDABOUT",0,0,"Exit road",""),
                new TomTomApi.Instruction(GeoMath.length(path),"Arrive","DESTINATION","REGULAR",0,0,"",""));
        TomTomApi.Route route=new TomTomApi.Route(path,steps,GeoMath.length(path),60,0,Collections.emptyList(),Collections.emptyList(),Collections.emptyList());
        List<GeoMath.Point> enterPath=RoundaboutPresentation.path(route,0);
        assertTrue(enterPath.size()>=4);
        assertTrue(GeoMath.distance(enterPath.get(enterPath.size()-1),path.get(2))>=30);
        assertEquals(enterPath.size(),RoundaboutPresentation.path(route,1).size());
        assertArrayEquals(RoundaboutPresentation.trace(enterPath),RoundaboutPresentation.trace(RoundaboutPresentation.path(route,1)),.001f);
        assertNotNull(RoundaboutPresentation.trace(enterPath));
        assertEquals(-1,RoundaboutPresentation.entry(steps,2));
    }
    @Test public void aSameRoadBendMayBearButAnotherRoadMustTurn() throws Exception {
        List<GeoMath.Point> points=Arrays.asList(p(53,-2),p(53.001,-2),p(53.002,-1.9985));
        java.util.Map<Long,JSONObject> tags=new java.util.HashMap<>();
        tags.put(1L,new JSONObject().put("name","Approach").put("highway","residential"));
        tags.put(2L,new JSONObject().put("name","Approach").put("highway","residential"));
        assertEquals("BEAR_RIGHT",NativeManeuvers.steps(points,Arrays.asList(1L,2L),tags,new int[]{0,2,0}).get(0).maneuver);
        tags.get(2L).put("name","Other road");
        assertEquals("TURN_RIGHT",NativeManeuvers.steps(points,Arrays.asList(1L,2L),tags,new int[]{0,2,0}).get(0).maneuver);
    }
    @Test public void mappedTwoLaneApproachSurvivesAShortWaySplit() throws Exception {
        List<GeoMath.Point> points=Arrays.asList(p(53,-2),p(53.001,-2),p(53.0012,-2),p(53.0012,-1.999));
        java.util.Map<Long,JSONObject> tags=new java.util.HashMap<>();
        tags.put(1L,new JSONObject().put("name","Approach").put("highway","residential").put("oneway","yes").put("lanes",2).put("turn:lanes","through|right"));
        tags.put(2L,new JSONObject().put("name","Approach").put("highway","residential").put("oneway","yes").put("lanes",2));
        tags.put(3L,new JSONObject().put("name","Exit").put("highway","residential"));
        List<Long> ways=Arrays.asList(1L,2L,3L);
        List<TomTomApi.Instruction> steps=NativeManeuvers.steps(points,ways,tags,new int[]{0,1,2,0});
        List<RouteIntelligence.LaneSection> lanes=NativeManeuvers.lanes(points,ways,tags,steps);
        assertEquals(1,lanes.size());
        assertTrue(LaneDisplayPolicy.showLaneRow(lanes.get(0)));
        assertFalse(lanes.get(0).lanes.get(0).recommended);
        assertTrue(lanes.get(0).lanes.get(1).recommended);
        tags.get(2L).put("lanes",3);
        assertTrue(NativeManeuvers.lanes(points,ways,tags,steps).isEmpty());
    }
    @Test public void noisyTouchesDoNotPauseMapButDeliberateDragsDo(){
        assertFalse(MapFollowPolicy.deliberateDrag(0,8));
        assertFalse(MapFollowPolicy.deliberateDrag(7.9,8));
        assertFalse(MapFollowPolicy.deliberateDrag(8,8));
        assertTrue(MapFollowPolicy.deliberateDrag(12,8));
        assertFalse(MapFollowPolicy.deliberateDrag(Double.NaN,8));
    }
    @Test public void remainingTurnsSuppressArrivalHint(){
        List<TomTomApi.Instruction> steps=Arrays.asList(
                new TomTomApi.Instruction(100,"Turn left","TURN_LEFT","REGULAR",0,-90,"Road",""),
                new TomTomApi.Instruction(160,"Arrive","DESTINATION","REGULAR",0,0,"",""));
        assertTrue(ArrivalPolicy.turnsRemain(steps,0,70));
        assertFalse(ArrivalPolicy.turnsRemain(steps,1,120));
        assertTrue(ArrivalPolicy.turnsRemain(steps,0,Double.NaN));
    }
    @Test public void cancelledSearchDoesNotStartNetworkFallback() throws Exception {
        AtomicBoolean online=new AtomicBoolean();
        try {
            NativeFirst.choose(()->{throw new java.io.InterruptedIOException("cancelled");},()->{online.set(true);return "result";});
            fail("Cancellation must propagate");
        }catch(java.io.InterruptedIOException expected){assertFalse(online.get());}
    }
    @Test public void cancelledTileSearchReadsNoTiles(){
        java.util.concurrent.atomic.AtomicInteger reads=new java.util.concurrent.atomic.AtomicInteger();
        Thread.currentThread().interrupt();
        try {
            assertTrue(PackSearch.search((z,x,y)->{reads.incrementAndGet();return null;},"place",p(53,-2),new int[]{2,5,9}).isEmpty());
            assertEquals(0,reads.get());
        }finally{Thread.interrupted();}
    }
    @Test public void legacyImmediateExitTextNoLongerAddsUnverifiedLaneAdvice(){
        TomTomApi.Instruction step=new TomTomApi.Instruction(100,"At the roundabout, keep left and take the 1st exit straight away onto Road","ROUNDABOUT","ROUNDABOUT",1,-90,"Road","");
        assertEquals("Take 1st exit",IntelligentGuidance.action(step,"↻",1));
        assertEquals("At the roundabout, take the 1st exit onto Road",IntelligentGuidance.direction(step,"↻",1));
    }
}
