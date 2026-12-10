package com.drivemate.app;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public class LaneConnectionsTest {
    private static JSONObject tags(String lanes, String links) throws Exception {
        JSONObject t = new JSONObject().put("highway", "primary").put("oneway", "yes").put("turn:lanes", lanes);
        if (links != null) t.put("drivemate:lane_to", links);
        return t;
    }

    @Test public void buildTimeLinksPickTheLaneThatReachesTheNextRoad() throws Exception {
        // Two lanes: left lane "left;through" reaches roads 10 and 20, right lane "through;right" reaches 20 and 30.
        JSONObject t = tags("left;through|through;right", "10;20|20;30");
        RouteIntelligence.LaneSection toThirty = LaneTags.section(t, Boolean.TRUE, "TURN_RIGHT", 90, 0, 200, 0, 30);
        assertNotNull(toThirty);
        assertFalse(toThirty.lanes.get(0).recommended);
        assertTrue(toThirty.lanes.get(1).recommended);
    }

    @Test public void withoutLinksOrUnknownRoadTheArrowsDecide() throws Exception {
        RouteIntelligence.LaneSection plain = LaneTags.section(tags("left|right", null), Boolean.TRUE, "TURN_LEFT", -90, 0, 200, 0, 30);
        assertTrue(plain.lanes.get(0).recommended);
        RouteIntelligence.LaneSection other = LaneTags.section(tags("left|right", "10|30"), Boolean.TRUE, "TURN_LEFT", -90, 0, 200, 0, 99);
        assertTrue(other.lanes.get(0).recommended);   // 99 not linked: arrows used
    }

    @Test public void linksIgnoredWhenTheyDoNotMatchTheLanes() throws Exception {
        assertNull(LaneTags.connections(tags("left|right", "10|20|30"), Boolean.TRUE, 2));
        assertNull(LaneTags.connections(tags("left|right", "10|20"), Boolean.FALSE, 2));   // forward links only
        assertNull(LaneTags.connections(tags("left|right", "10|20"), null, 2));
        assertEquals(2, LaneTags.connections(tags("left|right", "10|20"), Boolean.TRUE, 2).size());
    }

    @Test public void backwardLinksUsedWhenTravellingAgainstTheRoad() throws Exception {
        JSONObject t = new JSONObject().put("highway", "primary").put("turn:lanes:backward", "left|through")
                .put("drivemate:lane_to:backward", "10|20");
        assertEquals(java.util.Arrays.asList(10L), LaneTags.connections(t, Boolean.FALSE, 2).get(0));
    }
}
