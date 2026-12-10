package com.drivemate.app;

import static org.junit.Assert.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.Test;

public class LaneTagsTest {
    @Test public void oneWayDirectionalLanesAreNotDiscarded() throws Exception {
        JSONObject w=new JSONObject().put("oneway","yes").put("turn:lanes:forward","left|through").put("lanes:forward",2);
        RouteIntelligence.LaneSection lanes=LaneTags.section(w,Boolean.TRUE,"TURN_LEFT",-90,0,300);
        assertNotNull(lanes);assertTrue(lanes.lanes.get(0).recommended);
        w.put("lanes:forward",3);assertNull(LaneTags.section(w,Boolean.TRUE,"TURN_LEFT",-90,0,300));
    }
    @Test public void reverseOneWayUsesBackwardLaneTags() throws Exception {
        JSONObject w=new JSONObject().put("oneway","-1").put("turn:lanes:backward","through|right").put("lanes:backward",2);
        assertEquals("through|right",LaneTags.value(w,null));
        assertNotNull(LaneTags.section(w,Boolean.FALSE,"TURN_RIGHT",90,0,300));
    }

    @Test public void parsesLanesAndMultipleDirections() {
        List<List<String>> lanes = LaneTags.parse("left|through;right|right", 3);
        assertEquals(3, lanes.size());
        assertEquals(Arrays.asList("LEFT"), lanes.get(0));
        assertEquals(Arrays.asList("STRAIGHT", "RIGHT"), lanes.get(1));
    }

    @Test public void emptyValueMeansThrough() {
        List<List<String>> lanes = LaneTags.parse("left||right", 3);
        assertEquals(Arrays.asList("STRAIGHT"), lanes.get(1));
    }

    @Test public void rejectsMismatchedOrUnknown() {
        assertNull(LaneTags.parse("left|through", 3));            // lane count differs
        assertNull(LaneTags.parse("left|merge_to_left", 2));      // not drawn
        assertNull(LaneTags.parse("left", 1));                    // single lane
        assertNull(LaneTags.parse("", 2));
    }

    private static JSONObject way(String turnLanes, int lanes) throws Exception {
        return new JSONObject().put("highway", "primary").put("turn:lanes", turnLanes).put("lanes", lanes);
    }

    @Test public void recommendsLanesForLeftTurn() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("left|through|through;right", 3), "TURN_LEFT", -90, 0, 300);
        assertNotNull(s);
        assertTrue(s.trusted());
        assertTrue(s.lanes.get(0).recommended);
        assertFalse(s.lanes.get(1).recommended);
        assertFalse(s.lanes.get(2).recommended);
    }

    @Test public void recommendsRightmostForRightTurn() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("through|through|through;right", 3), "TURN_RIGHT", 90, 0, 300);
        assertNotNull(s);
        assertTrue(s.lanes.get(2).recommended);
        assertEquals("Use the right lane", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void usesForwardTagWhenPresent() throws Exception {
        JSONObject w = new JSONObject().put("turn:lanes:forward", "left|through").put("lanes:forward", 2)
                .put("turn:lanes:backward", "through|right");
        assertNotNull(LaneTags.section(w, "TURN_LEFT", -90, 0, 300));
    }

    @Test public void everyLaneServingTheTurnIsShownAllLit() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("right|right", 2), "TURN_RIGHT", 90, 0, 300);
        assertNotNull(s);
        assertTrue(s.lanes.get(0).recommended && s.lanes.get(1).recommended);
        // Voice stays quiet: "use any lane" is not worth saying.
        assertEquals("", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void backwardTravelUsesBackwardTags() throws Exception {
        JSONObject w = new JSONObject().put("highway", "primary").put("lanes", 4)
                .put("turn:lanes:forward", "left|through").put("turn:lanes:backward", "through|right");
        RouteIntelligence.LaneSection back = LaneTags.section(w, Boolean.FALSE, "TURN_RIGHT", 90, 0, 300);
        assertNotNull(back);
        assertTrue(back.lanes.get(1).recommended);
        assertFalse(back.lanes.get(0).recommended);
        // Direction unknown on a two-way road: never guess.
        assertNull(LaneTags.section(w, null, "TURN_RIGHT", 90, 0, 300));
    }

    @Test public void forwardTagsWithoutForwardCountAreNotRejectedByTheTotal() throws Exception {
        JSONObject w = new JSONObject().put("highway", "primary").put("lanes", 4)
                .put("turn:lanes:forward", "left|through");
        assertNotNull(LaneTags.section(w, Boolean.TRUE, "TURN_LEFT", -90, 0, 300));
    }

    @Test public void onewayUsesPlainTagsEitherWay() throws Exception {
        JSONObject w = way("left|through", 2).put("oneway", "yes");
        assertNotNull(LaneTags.section(w, null, "TURN_LEFT", -90, 0, 300));
    }

    @Test public void bearRightPrefersMarkedRightLaneOverStraight() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("through|through|right", 3).put("oneway", "yes"),
                "BEAR_RIGHT", 40, 0, 300);
        assertNotNull(s);
        assertFalse(s.lanes.get(0).recommended);
        assertFalse(s.lanes.get(1).recommended);
        assertTrue(s.lanes.get(2).recommended);
    }

    @Test public void noSectionWhenNoLaneServesTheTurn() throws Exception {
        assertNull(LaneTags.section(way("through|through", 2), "TURN_LEFT", -90, 0, 300));
    }

    @Test public void noSectionForRoundaboutsOrMissingTags() throws Exception {
        // A roundabout needs the overall turn through it (from the route); unknown means no lane advice.
        assertNull(LaneTags.section(way("left|through", 2), "ROUNDABOUT", Double.NaN, 0, 300));
        assertNull(LaneTags.section(way("left|through", 2), "ROUNDABOUT_EXIT", 0, 0, 300));
        assertNull(LaneTags.section(new JSONObject().put("highway", "primary"), "TURN_LEFT", -90, 0, 300));
        assertNull(LaneTags.section(null, "TURN_LEFT", -90, 0, 300));
    }

    @Test public void bearAndKeepUseSlightAndStraightLanes() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("slight_left|through|right", 3), "BEAR_LEFT", -40, 0, 300);
        assertNotNull(s);
        assertTrue(s.lanes.get(0).recommended);
        assertFalse(s.lanes.get(2).recommended);
    }

    @Test public void aTurnOffThatIsNotALaneIsNotCountedAsOne() throws Exception {
        // Three lanes; the tags list the slip road as a fourth entry. Show three lanes, the outer one leading off.
        RouteIntelligence.LaneSection s = LaneTags.section(way("through|through|through|slight_right", 3), "MOTORWAY_EXIT_RIGHT", 20, 0, 600);
        assertNotNull(s);
        assertEquals(3, s.lanes.size());
        assertFalse(s.lanes.get(0).recommended);
        assertFalse(s.lanes.get(1).recommended);
        assertTrue(s.lanes.get(2).recommended);
        assertTrue(s.lanes.get(2).directions.contains("SLIGHT_RIGHT"));
    }

    @Test public void aDesignatedExitLaneStaysALane() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("through|through|through|slight_right", 4), "MOTORWAY_EXIT_RIGHT", 20, 0, 600);
        assertNotNull(s);
        assertEquals(4, s.lanes.size());
        assertTrue(s.lanes.get(3).recommended);
    }

    @Test public void leftExitsDropTheLeftEdgeEntry() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(way("slight_left|through|through", 2), "MOTORWAY_EXIT_LEFT", -20, 0, 600);
        assertNotNull(s);
        assertEquals(2, s.lanes.size());
        assertTrue(s.lanes.get(0).recommended);
        assertFalse(s.lanes.get(1).recommended);
    }

    @Test public void otherMismatchesAreStillRejected() throws Exception {
        assertNull(LaneTags.section(way("through|through|through|slight_right", 3), "TURN_RIGHT", 90, 0, 600));
    }
}
