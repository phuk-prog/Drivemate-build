package com.drivemate.app;

/**
 * How lanes appear on the instruction card, once only. Pure Java so it can be tested.
 *
 * A verified choice of two or more lanes gets one lane row on the instruction card.
 * No duplicate lane board or repeated prompt is added to the map.
 */
final class LaneDisplayPolicy {
    private LaneDisplayPolicy() { }

    /** Lanes from which a lane row (rather than one line of text) is clearer. */
    static final int ROW_FROM_LANES = 2;

    /**
     * A lane row is only worth showing when there is a choice to make: two or more lanes travelling the same way,
     * and at least one lane that does not serve the route (one turns off or carries on while the others do not).
     * When every lane works there is nothing to tell the driver.
     */
    static boolean showLaneRow(RouteIntelligence.LaneSection lanes) {
        if (lanes == null || !lanes.trusted() || lanes.lanes.size() < ROW_FROM_LANES) return false;
        for (RouteIntelligence.Lane lane : lanes.lanes) if (!lane.recommended) return true;
        return false;
    }

    static boolean showPromptText(RouteIntelligence.LaneSection lanes, String prompt) {
        return prompt != null && !prompt.isEmpty() && !showLaneRow(lanes);
    }
}
