package com.drivemate.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;

/**
 * Builds a lane display from OpenStreetMap lane tags ({@code turn:lanes} and
 * {@code lanes}) when the map data carries them. Nothing is shown unless the
 * tags parse cleanly, the lane count matches, and at least one lane (and not
 * every lane) serves the manoeuvre. Pure Java apart from org.json.
 */
public final class LaneTags {
    private LaneTags() { }

    /** OSM turn values mapped to the symbols RouteIntelligence.Lane understands. */
    static String direction(String osm) {
        switch (osm.trim()) {
            case "left": return "LEFT";
            case "sharp_left": return "SHARP_LEFT";
            case "slight_left": return "SLIGHT_LEFT";
            case "through": case "": case "none": return "STRAIGHT";
            case "slight_right": return "SLIGHT_RIGHT";
            case "right": return "RIGHT";
            case "sharp_right": return "SHARP_RIGHT";
            case "reverse": return "U_TURN";
            default: return null;   // merge_to_left, reversible, etc.: not drawn
        }
    }

    /** The turn:lanes value that applies to travel along the way, or "". */
    static String value(JSONObject tags) { return value(tags, Boolean.TRUE); }

    static boolean oneway(JSONObject tags) {
        if (tags == null) return false;
        String o = tags.optString("oneway", "");
        return "yes".equals(o) || "1".equals(o) || "true".equals(o) || "-1".equals(o)
                || "roundabout".equals(tags.optString("junction")) || "motorway".equals(tags.optString("highway"));
    }

    /**
     * The turn:lanes value for the direction the route travels along the way.
     * @param forward true along the way's drawing direction, false against it, null when unknown
     */
    static String value(JSONObject tags, Boolean forward) {
        if (tags == null) return "";
        if (oneway(tags)) {
            Boolean direction=forward!=null?forward:!"-1".equals(tags.optString("oneway"));
            String directed=tags.optString(direction?"turn:lanes:forward":"turn:lanes:backward", "").trim();
            return directed.isEmpty()?tags.optString("turn:lanes", "").trim():directed;
        }
        if (forward == null) return "";               // two-way road, direction unknown: never guess
        String own = tags.optString(forward ? "turn:lanes:forward" : "turn:lanes:backward", "").trim();
        // Older tagging: plain turn:lanes on a two-way way describes its forward direction only.
        if (own.isEmpty() && forward) own = tags.optString("turn:lanes", "").trim();
        return own;
    }

    /** Lane count for the travel direction, or 0 when not mapped (no count check then). */
    static int count(JSONObject tags, Boolean forward) {
        if (tags == null) return 0;
        if (oneway(tags)) {
            Boolean direction=forward!=null?forward:!"-1".equals(tags.optString("oneway"));
            String key=direction?"lanes:forward":"lanes:backward";
            return tags.has(key)?tags.optInt(key,0):tags.optInt("lanes",0);
        }
        if (forward == null) return 0;
        String key = forward ? "lanes:forward" : "lanes:backward";
        if (tags.has(key)) return tags.optInt(key, 0);
        // Plain turn:lanes with a plain lanes count: compare against it (mismatch hides the section).
        return forward && !tags.has("turn:lanes:forward") ? tags.optInt("lanes", 0) : 0;
    }

    /** Parse "left|through;right|right" to per-lane direction lists, or null if anything is unrecognised. */
    public static List<List<String>> parse(String turnLanes, int laneCount) {
        if (turnLanes == null || turnLanes.isEmpty()) return null;
        String[] lanes = turnLanes.split("\\|", -1);
        if (lanes.length < 2 || lanes.length > 8) return null;
        if (laneCount > 0 && laneCount != lanes.length) return null;
        List<List<String>> out = new ArrayList<>();
        for (String lane : lanes) {
            List<String> dirs = new ArrayList<>();
            for (String part : lane.split(";", -1)) {
                String d = direction(part);
                if (d == null) return null;
                if (!dirs.contains(d)) dirs.add(d);
            }
            if (dirs.isEmpty() || dirs.size() > 5) return null;
            out.add(dirs);
        }
        return out;
    }

    private static boolean exitManeuver(String m) {
        return m != null && (m.startsWith("MOTORWAY_EXIT") || m.equals("TAKE_EXIT") || m.startsWith("RAMP"));
    }

    private static boolean sideOnly(List<String> dirs, boolean right) {
        for (String d : dirs) if (!(right ? d.endsWith("RIGHT") : d.endsWith("LEFT"))) return false;
        return !dirs.isEmpty();
    }

    /**
     * Like {@link #parse}, but a turn-off is not counted as a lane. The turn:lanes value of a road that peels off an
     * exit often lists the exit as one more entry ("through|through|through|slight_right") while the road has one
     * lane fewer ("lanes" = 3): that entry is the branch leaving, not a lane. It is dropped and its direction given to the
     * outer lane that really leads to it, so a three-lane road shows three lanes. Where the lane count includes it
     * (a designated exit lane, lanes = 4) or no count is mapped, nothing is dropped.
     */
    static List<List<String>> parseForManeuver(String turnLanes, int laneCount, String maneuverCode) {
        List<List<String>> exact = parse(turnLanes, laneCount);
        if (exact != null || laneCount < 2 || !exitManeuver(maneuverCode)) return exact;
        List<List<String>> all = parse(turnLanes, 0);
        if (all == null || all.size() != laneCount + 1) return null;
        boolean right = !maneuverCode.endsWith("LEFT");
        int edge = right ? all.size() - 1 : 0;
        if (!sideOnly(all.get(edge), right)) return null;
        List<List<String>> out = new ArrayList<>(all);
        out.remove(edge);
        List<String> outer = new ArrayList<>(out.get(right ? out.size() - 1 : 0));
        for (String d : all.get(edge)) if (!outer.contains(d)) outer.add(d);
        out.set(right ? out.size() - 1 : 0, outer);
        return out;
    }

    /** Which lane directions serve this maneuver. */
    static List<String> serving(String maneuverCode, double turnDegrees) {
        String m = maneuverCode == null ? "" : maneuverCode;
        if (m.startsWith("MERGE") || m.startsWith("ENTER_MOTORWAY")) return null;   // joining: no choice of lane
        if (m.equals("ROUNDABOUT")) return roundaboutServing(turnDegrees);
        if (m.startsWith("ROUNDABOUT")) return null;
        if (m.equals("STRAIGHT")
                || m.equals("CONTINUE") && Double.isFinite(turnDegrees) && Math.abs(turnDegrees) < TurnBands.BEAR_FROM)
            return Arrays.asList("STRAIGHT");
        if (m.startsWith("UTURN")) return Arrays.asList("U_TURN");
        if (m.contains("SHARP_LEFT")) return Arrays.asList("SHARP_LEFT", "LEFT");
        if (m.contains("SHARP_RIGHT")) return Arrays.asList("SHARP_RIGHT", "RIGHT");
        if (m.startsWith("MOTORWAY_EXIT") || m.equals("TAKE_EXIT")) {
            boolean right = m.endsWith("RIGHT");
            return right ? Arrays.asList("SLIGHT_RIGHT", "RIGHT") : Arrays.asList("SLIGHT_LEFT", "LEFT");
        }
        if (m.contains("BEAR_LEFT") || m.contains("KEEP_LEFT")) return Arrays.asList("SLIGHT_LEFT", "STRAIGHT", "LEFT");
        if (m.contains("BEAR_RIGHT") || m.contains("KEEP_RIGHT")) return Arrays.asList("SLIGHT_RIGHT", "STRAIGHT", "RIGHT");
        if (m.contains("LEFT")) return Arrays.asList("LEFT", "SLIGHT_LEFT");
        if (m.contains("RIGHT")) return Arrays.asList("RIGHT", "SLIGHT_RIGHT");
        return null;   // continue round a bend, destination: no lane advice
    }

    /**
     * Approach lanes for a UK (clockwise) roundabout from the overall turn through it (positive right):
     * a left (normally the 1st exit) uses left-marked lanes, ahead uses through lanes, a right or going
     * back round uses right-marked lanes. Unknown turn: no lane advice.
     */
    static List<String> roundaboutServing(double overall) {
        if (!Double.isFinite(overall)) return null;
        if (overall <= -45) return Arrays.asList("LEFT", "SLIGHT_LEFT", "SHARP_LEFT");
        if (overall < 45) return Arrays.asList("STRAIGHT");
        if (overall < 150) return Arrays.asList("RIGHT", "SLIGHT_RIGHT", "SHARP_RIGHT");
        return Arrays.asList("U_TURN", "RIGHT", "SHARP_RIGHT");
    }

    /** The route carries straight on through a junction (no instruction there): within this many degrees. */
    static final double STRAIGHT_THROUGH_DEGREES = 25;
    static boolean straightThrough(double turnDegrees) {
        return Double.isFinite(turnDegrees) && Math.abs(turnDegrees) < STRAIGHT_THROUGH_DEGREES;
    }

    /** Side of a manoeuvre for choosing a lane ahead of it: -1 left, 1 right, 0 straight or unknown. */
    static int side(String maneuverCode, double turnDegrees) {
        String m = maneuverCode == null ? "" : maneuverCode;
        if (m.equals("DESTINATION") || m.equals("ROUNDABOUT_EXIT")) return 0;
        if (m.equals("ROUNDABOUT")) {
            if (!Double.isFinite(turnDegrees)) return 0;
            return turnDegrees <= -45 ? -1 : turnDegrees >= 45 ? 1 : 0;
        }
        if (m.equals("STRAIGHT") || m.equals("CONTINUE") || m.startsWith("MERGE")) return 0;
        if (m.endsWith("LEFT")) return -1;
        if (m.endsWith("RIGHT")) return 1;
        return 0;
    }

    /** A following manoeuvre further than this after the junction does not change the lane to pick. */
    public static final double PREFER_WITHIN_METRES = 350;

    /**
     * Marks the preferred lane(s): among two or more recommended lanes, the one nearest the side of the
     * manoeuvre that follows. All recommended lanes stay recommended (they still work).
     */
    static List<RouteIntelligence.Lane> prefer(List<RouteIntelligence.Lane> lanes, int nextSide) {
        if (nextSide == 0 || lanes == null) return lanes;
        int first = -1, last = -1, count = 0;
        for (int i = 0; i < lanes.size(); i++) if (lanes.get(i).recommended) { if (first < 0) first = i; last = i; count++; }
        if (count < 2) return lanes;
        int pick = nextSide < 0 ? first : last;
        List<RouteIntelligence.Lane> out = new ArrayList<>();
        for (int i = 0; i < lanes.size(); i++) {
            RouteIntelligence.Lane l = lanes.get(i);
            out.add(new RouteIntelligence.Lane(l.direction, l.recommended, l.directions, i == pick));
        }
        return out;
    }

    /**
     * @param sectionStart route offset where the lanes start (metres)
     * @param sectionEnd   route offset of the junction
     * @return a lane section, or null when the tags are missing, malformed or give no usable recommendation
     */
    public static RouteIntelligence.LaneSection section(JSONObject wayTags, String maneuverCode,
                                                        double turnDegrees, double sectionStart,
                                                        double sectionEnd) {
        return section(wayTags, Boolean.TRUE, maneuverCode, turnDegrees, sectionStart, sectionEnd);
    }

    public static RouteIntelligence.LaneSection section(JSONObject wayTags, Boolean forward, String maneuverCode,
                                                        double turnDegrees, double sectionStart,
                                                        double sectionEnd) {
        return section(wayTags, forward, maneuverCode, turnDegrees, sectionStart, sectionEnd, 0);
    }

    /**
     * @param nextSide side of the manoeuvre that follows closely after this one (-1 left, 1 right, 0 none);
     *                 picks the preferred lane among several that serve this manoeuvre
     */
    public static RouteIntelligence.LaneSection section(JSONObject wayTags, Boolean forward, String maneuverCode,
                                                        double turnDegrees, double sectionStart,
                                                        double sectionEnd, int nextSide) {
        return section(wayTags, forward, maneuverCode, turnDegrees, sectionStart, sectionEnd, nextSide, 0);
    }

    /** Lane to exit-road links worked out at map-build time (drivemate:lane_to, or drivemate:lane_to:backward
     *  when travelling against the road's drawing order; "id;id|id|..."), or null. */
    static List<List<Long>> connections(JSONObject wayTags, Boolean forward, int lanes) {
        if (wayTags == null || forward == null) return null;
        String v = wayTags.optString(forward ? "drivemate:lane_to" : "drivemate:lane_to:backward", "");
        if (v.isEmpty()) return null;
        String[] parts = v.split("\\|", -1);
        if (parts.length != lanes) return null;
        List<List<Long>> out = new ArrayList<>();
        for (String part : parts) {
            List<Long> ids = new ArrayList<>();
            for (String id : part.split(";")) {
                if (id.trim().isEmpty()) continue;
                try { ids.add(Long.parseLong(id.trim())); } catch (NumberFormatException e) { return null; }
            }
            out.add(ids);
        }
        return out;
    }

    /**
     * @param nextWay the road the route takes after the junction (0 if unknown): when the map says which lanes
     *                lead to it (drivemate:lane_to), exactly those lanes are recommended
     */
    public static RouteIntelligence.LaneSection section(JSONObject wayTags, Boolean forward, String maneuverCode,
                                                        double turnDegrees, double sectionStart,
                                                        double sectionEnd, int nextSide, long nextWay) {
        String value = value(wayTags, forward);
        if (value.isEmpty()) return null;
        List<List<String>> parsed = parseForManeuver(value, count(wayTags, forward), maneuverCode);
        if (parsed == null) return null;
        List<String> serving = serving(maneuverCode, turnDegrees);
        if (serving == null) return null;
        String m = maneuverCode == null ? "" : maneuverCode;
        if (m.contains("BEAR_") || m.contains("KEEP_")) {
            // A bear only uses a straight-on lane when no lane is marked for that side.
            boolean right = m.endsWith("RIGHT");
            boolean sideLane = false;
            for (List<String> dirs : parsed)
                for (String d : dirs) if (right ? d.endsWith("RIGHT") : d.endsWith("LEFT")) sideLane = true;
            if (sideLane) { serving = new ArrayList<>(serving); serving.remove("STRAIGHT"); }
        }
        List<RouteIntelligence.Lane> lanes = new ArrayList<>();
        int recommended = 0;
        List<List<Long>> links = nextWay == 0 ? null : connections(wayTags, forward, parsed.size());
        boolean linked = false;
        if (links != null) for (List<Long> l : links) linked |= l.contains(nextWay);
        for (int i = 0; i < parsed.size(); i++) {
            List<String> dirs = parsed.get(i);
            boolean rec = false;
            String chosen = dirs.get(0);
            for (String d : dirs) if (serving.contains(d)) { rec = true; chosen = d; break; }
            // Build-time links are exact: a lane is recommended only if it reaches the route's next road.
            if (linked) rec = links.get(i).contains(nextWay);
            if (rec) recommended++;
            lanes.add(new RouteIntelligence.Lane(chosen, rec, dirs));
        }
        // Every lane serving the turn is shown too (all lit), so the driver knows any lane works.
        if (recommended == 0) return null;
        // Going straight on where every lane goes straight on needs no lane advice.
        if (serving.size() == 1 && "STRAIGHT".equals(serving.get(0)) && recommended == lanes.size()) return null;
        lanes = prefer(lanes, nextSide);
        boolean anyPreferred = false;
        for (RouteIntelligence.Lane l : lanes) anyPreferred |= l.preferred;
        RouteIntelligence.LaneSection section = new RouteIntelligence.LaneSection(sectionStart, sectionEnd, lanes, anyPreferred ? nextSide : 0);
        return section.trusted() ? section : null;
    }
}
