package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class LaneDisplayPolicyTest {
    private static RouteIntelligence.LaneSection lanes(int n) {
        RouteIntelligence.Lane[] l = new RouteIntelligence.Lane[n];
        for (int i = 0; i < n; i++) l[i] = new RouteIntelligence.Lane(i == 0 ? "LEFT" : "STRAIGHT", i == 0);
        return new RouteIntelligence.LaneSection(0, 100, Arrays.asList(l));
    }

    @Test public void twoVerifiedLanesHaveOneRowWithoutDuplicatePrompt() {
        assertTrue(LaneDisplayPolicy.showLaneRow(lanes(2)));
        assertFalse(LaneDisplayPolicy.showPromptText(lanes(2), "Use the left lane"));
    }

    @Test public void unverifiedLaneChoicesDoNotGetARow() {
        RouteIntelligence.LaneSection noRecommendation = new RouteIntelligence.LaneSection(0, 100, Arrays.asList(
                new RouteIntelligence.Lane("LEFT", false), new RouteIntelligence.Lane("STRAIGHT", false)));
        assertFalse(LaneDisplayPolicy.showLaneRow(noRecommendation));
        assertFalse(LaneDisplayPolicy.showLaneRow(lanes(1)));
    }

    @Test public void threeOrMoreLanesAreTheRowAlone() {
        assertTrue(LaneDisplayPolicy.showLaneRow(lanes(3)));
        assertFalse(LaneDisplayPolicy.showPromptText(lanes(3), "Use the left lane"));
    }

    @Test public void nothingWithoutLanesOrText() {
        assertFalse(LaneDisplayPolicy.showLaneRow(null));
        assertFalse(LaneDisplayPolicy.showPromptText(null, ""));
    }

    @Test public void straightOnLanesAheadAreFoundBeforeTheTurnOnly() {
        RouteIntelligence.LaneSection straight = new RouteIntelligence.LaneSection(100, 300, Arrays.asList(
                new RouteIntelligence.Lane("STRAIGHT", true, Arrays.asList("LEFT", "STRAIGHT")),
                new RouteIntelligence.Lane("RIGHT", false)));
        RouteIntelligence.LaneSection turn = new RouteIntelligence.LaneSection(900, 1100, Arrays.asList(
                new RouteIntelligence.Lane("LEFT", true), new RouteIntelligence.Lane("STRAIGHT", false)));
        assertSame(straight, RouteIntelligence.straightLanesAhead(Arrays.asList(straight, turn), 50, 300, 1100));
        assertNull(RouteIntelligence.straightLanesAhead(Arrays.asList(straight, turn), 320, 300, 1100));
        assertNull(RouteIntelligence.straightLanesAhead(Arrays.asList(turn), 50, 300, 1100));
    }

    @Test public void straightThroughIsAShallowAngle() {
        assertTrue(LaneTags.straightThrough(10));
        assertFalse(LaneTags.straightThrough(40));
        assertFalse(LaneTags.straightThrough(Double.NaN));
    }

    @Test public void aRowNeedsALaneThatDoesNotServeTheRoute() {
        RouteIntelligence.LaneSection allWork = new RouteIntelligence.LaneSection(0, 100, Arrays.asList(
                new RouteIntelligence.Lane("STRAIGHT", true), new RouteIntelligence.Lane("STRAIGHT", true)));
        assertFalse(LaneDisplayPolicy.showLaneRow(allWork));
        assertTrue(LaneDisplayPolicy.showLaneRow(lanes(2)));
    }

    @Test public void continuingStraightOnTheRightThreeLanesIsShownAndWorded() {
        RouteIntelligence.LaneSection s = new RouteIntelligence.LaneSection(100, 300, Arrays.asList(
                new RouteIntelligence.Lane("LEFT", false),
                new RouteIntelligence.Lane("STRAIGHT", true), new RouteIntelligence.Lane("STRAIGHT", true),
                new RouteIntelligence.Lane("STRAIGHT", true)));
        assertTrue(LaneDisplayPolicy.showLaneRow(s));
        assertSame(s, RouteIntelligence.straightLanesAhead(Arrays.asList(s), 50, 300, 2000));
        assertEquals("Use one of the 3 right lanes", IntelligentGuidance.lanePhrase(s));
    }
}
