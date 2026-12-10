package com.drivemate.app;

import org.json.JSONObject;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/**
 * Preferred-lane guidance, keep-lane prompts, motorway merge/continue/exit wording, roundabout lanes,
 * whole-roundabout framing and the immersive 3D camera (owner request, 1 Dec 2026).
 */
public class PreferredLaneGuidanceTest {
    /** A point x metres east and y metres north of 53N 2W. */
    private static GeoMath.Point m(double x, double y) {
        return new GeoMath.Point(53 + y / 111000.0, -2 + x / (111000.0 * Math.cos(Math.toRadians(53))));
    }
    private static JSONObject oneway(String name, String turnLanes) throws Exception {
        JSONObject t = new JSONObject().put("highway", "primary").put("name", name).put("oneway", "yes");
        if (turnLanes != null) t.put("turn:lanes", turnLanes).put("lanes", turnLanes.split("\\|", -1).length);
        return t;
    }
    private static JSONObject motorway(String ref) throws Exception { return new JSONObject().put("highway", "motorway").put("ref", ref).put("oneway", "yes"); }
    private static JSONObject slip() throws Exception { return new JSONObject().put("highway", "motorway_link").put("oneway", "yes"); }
    private static boolean[] rec(RouteIntelligence.LaneSection s) { boolean[] b = new boolean[s.lanes.size()]; for (int i = 0; i < b.length; i++) b[i] = s.lanes.get(i).recommended; return b; }
    private static boolean[] pref(RouteIntelligence.LaneSection s) { boolean[] b = new boolean[s.lanes.size()]; for (int i = 0; i < b.length; i++) b[i] = s.lanes.get(i).preferred; return b; }

    // ---- preferred lane ----

    @Test public void twoRightLanesThenLeftPrefersTheLeftOfThem() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(oneway("A", "left|right|right"), Boolean.TRUE, "TURN_RIGHT", 90, 0, 300, -1);
        assertArrayEquals(new boolean[]{false, true, true}, rec(s));
        assertArrayEquals(new boolean[]{false, true, false}, pref(s));   // the other right lane stays valid
        assertTrue(s.trusted());
        assertEquals("Use the middle lane", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void twoRightLanesThenRightPrefersTheOuterOne() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(oneway("A", "left|right|right"), Boolean.TRUE, "TURN_RIGHT", 90, 0, 300, 1);
        assertArrayEquals(new boolean[]{false, false, true}, pref(s));
        assertEquals("Use the right lane", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void noCloseFollowingTurnLeavesAllServingLanesEqual() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(oneway("A", "left|right|right"), Boolean.TRUE, "TURN_RIGHT", 90, 0, 300, 0);
        assertArrayEquals(new boolean[]{false, false, false}, pref(s));
        assertEquals(0, s.preferSide);
        assertEquals("Use either of the two right lanes", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void singleServingLaneIsNeverMarkedPreferred() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(oneway("A", "left|through|right"), Boolean.TRUE, "TURN_RIGHT", 90, 0, 300, -1);
        assertArrayEquals(new boolean[]{false, false, false}, pref(s));
        assertEquals("Use the right lane", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void fiveLanePreferredNamedFromTheNearerSide() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(oneway("A", "left|through|right|right|right"), Boolean.TRUE, "TURN_RIGHT", 90, 0, 300, -1);
        assertArrayEquals(new boolean[]{false, false, true, false, false}, pref(s));
        assertEquals("Use the third lane from the left", IntelligentGuidance.lanePhrase(s));
    }

    @Test public void lanesAreNamedPlainly() {
        assertEquals("the left lane", IntelligentGuidance.laneName(0, 4));
        assertEquals("the right lane", IntelligentGuidance.laneName(3, 4));
        assertEquals("the second lane from the left", IntelligentGuidance.laneName(1, 4));
        assertEquals("the second lane from the right", IntelligentGuidance.laneName(2, 4));
    }

    @Test public void preferredLaneComesFromTheRouteSteps() throws Exception {
        // Right at B into a road where the next turn, 100 m on, is a left.
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 200), m(100, 200), m(100, 320));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, oneway("High Street", "left|right|right"));
        tags.put(2L, oneway("Mill Lane", null));
        tags.put(3L, oneway("Park Road", null));
        List<Long> ways = Arrays.asList(1L, 2L, 3L);
        List<TomTomApi.Instruction> steps = NativeManeuvers.steps(pts, ways, tags, new int[]{0, 2, 2, 0});
        assertEquals("TURN_RIGHT", steps.get(0).maneuver);
        assertEquals("TURN_LEFT", steps.get(1).maneuver);
        List<RouteIntelligence.LaneSection> lanes = NativeManeuvers.lanes(pts, ways, tags, steps);
        assertEquals(1, lanes.size());
        assertArrayEquals(new boolean[]{false, true, false}, pref(lanes.get(0)));
        assertEquals(-1, lanes.get(0).preferSide);
    }

    @Test public void distantFollowingTurnDoesNotPickALane() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 200), m(600, 200), m(600, 320));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, oneway("High Street", "left|right|right"));
        tags.put(2L, oneway("Mill Lane", null));
        tags.put(3L, oneway("Park Road", null));
        List<Long> ways = Arrays.asList(1L, 2L, 3L);
        List<TomTomApi.Instruction> steps = NativeManeuvers.steps(pts, ways, tags, new int[]{0, 2, 2, 0});
        List<RouteIntelligence.LaneSection> lanes = NativeManeuvers.lanes(pts, ways, tags, steps);
        assertArrayEquals(new boolean[]{false, false, false}, pref(lanes.get(0)));
    }

    // ---- keep in lane / continue straight ----

    @Test public void multiLaneRoadWhereALaneTurnsOffSaysContinueStraightWithLanes() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 150), m(0, 300));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, oneway("Ring Road", "through|through|right"));
        tags.put(2L, oneway("Ring Road", null));
        List<Long> ways = Arrays.asList(1L, 2L);
        List<TomTomApi.Instruction> steps = NativeManeuvers.steps(pts, ways, tags, new int[]{0, 2, 0});
        assertEquals("STRAIGHT", steps.get(0).maneuver);
        assertEquals("Continue straight", steps.get(0).message);
        List<RouteIntelligence.LaneSection> lanes = NativeManeuvers.lanes(pts, ways, tags, steps);
        assertArrayEquals(new boolean[]{true, true, false}, rec(lanes.get(0)));
        assertEquals("Use either of the two left lanes", IntelligentGuidance.lanePhrase(lanes.get(0)));
    }

    @Test public void allLanesStraightGivesNoExtraPrompt() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 150), m(0, 300));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, oneway("Ring Road", "through|through"));
        tags.put(2L, oneway("Ring Road", null));
        List<TomTomApi.Instruction> steps = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 2, 0});
        assertEquals(1, steps.size());   // destination only
        assertNull(LaneTags.section(tags.get(1L), Boolean.TRUE, "STRAIGHT", 0, 0, 150, 0));
    }

    @Test public void noRealChoiceGivesNoKeepLanePrompt() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 150), m(0, 300));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, oneway("Ring Road", "through|through|right"));
        tags.put(2L, oneway("Ring Road", null));
        assertEquals(1, NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}).size());
    }

    // ---- motorways ----

    @Test public void slipRoadMergesOntoTheMotorwayByNumber() throws Exception {
        // A left-hand slip heading north-east straightens onto the motorway heading north.
        List<GeoMath.Point> pts = Arrays.asList(m(-80, 0), m(0, 250), m(0, 600));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, slip()); tags.put(2L, motorway("M60").put("name", "Manchester Outer Ring Road"));
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}).get(0);
        assertEquals("MERGE_RIGHT", step.maneuver);   // traffic is on the right
        assertEquals("Merge onto M60", step.message);
        assertEquals(JunctionIntelligence.Kind.MERGE, JunctionIntelligence.classify(step.maneuver, step.junctionType));
        assertNull(LaneTags.serving(step.maneuver, step.turnAngleDegrees));   // no lane advice when joining
    }

    @Test public void slipRoadThatBecomesItsOwnLaneContinuesStraight() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(-80, 0), m(0, 250), m(0, 600));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, slip()); tags.put(2L, motorway("M60").put("lanes", 4));
        // Three-lane carriageway comes in, four lanes leave: the slip road's lane carries on.
        JunctionDetail[] gain = {null, new JunctionDetail(0, false, false, false, false, false, 3), null};
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}, gain).get(0);
        assertEquals("STRAIGHT", step.maneuver);
        assertEquals("Continue straight onto M60", step.message);
        // Same number of lanes before and after: a real merge.
        JunctionDetail[] merge = {null, new JunctionDetail(0, false, false, false, false, false, 4), null};
        assertEquals("Merge onto M60", NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}, merge).get(0).message);
        // Main carriageway lanes unknown: merge (the safer prompt).
        assertEquals("Merge onto M60", NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}, null).get(0).message);
    }

    @Test public void roadThatBecomesTheMotorwayContinuesStraight() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 300), m(0, 600));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, new JSONObject().put("highway", "trunk").put("ref", "A57").put("oneway", "yes"));
        tags.put(2L, motorway("A57(M)"));
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 1, 0}).get(0);
        assertEquals("STRAIGHT", step.maneuver);
        assertEquals("Continue straight onto A57(M)", step.message);
    }

    @Test public void leavingTheMotorwaySaysTakeTheExitTowardsSigns() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 400), m(-70, 590));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, motorway("M60")); tags.put(2L, slip().put("destination", "Stockport;Manchester Airport;Cheshire"));
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 2, 0}).get(0);
        assertEquals("MOTORWAY_EXIT_LEFT", step.maneuver);
        assertEquals("Take the exit towards Stockport, Manchester Airport", step.message);
        assertEquals("↖", JunctionIntelligence.glyph(step, JunctionIntelligence.classify(step.maneuver, step.junctionType)));
    }

    @Test public void secondExitOnTheLeftIsCounted() throws Exception {
        // A slip leaves on the left at 300 m; ours is the next one at 600 m.
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 300), m(0, 600), m(-70, 790));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, motorway("M60")); tags.put(2L, slip());
        JunctionDetail[] details = {null, new JunctionDetail(1, false, true, false, true, false), JunctionDetail.NONE, null};
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 1L, 2L), tags, new int[]{0, 2, 2, 0}, details).get(0);
        assertEquals("MOTORWAY_EXIT_LEFT", step.maneuver);
        assertEquals("Take the 2nd exit on the left", step.message);
    }

    @Test public void exitCountIgnoresSlipsBeforeThePreviousInstruction() throws Exception {
        assertEquals(1, NativeManeuvers.exitOrdinal(null, new double[]{0, 300, 600}, Arrays.asList(1L, 1L), new HashMap<>(), null, 2, true, 0));
    }

    @Test public void alreadyInADedicatedExitLaneJustContinues() throws Exception {
        List<GeoMath.Point> pts = Arrays.asList(m(0, 0), m(0, 400), m(-70, 590));
        Map<Long, JSONObject> tags = new HashMap<>();
        tags.put(1L, motorway("M60").put("turn:lanes", "slight_left|slight_left").put("lanes", 2));
        tags.put(2L, slip());
        TomTomApi.Instruction step = NativeManeuvers.steps(pts, Arrays.asList(1L, 2L), tags, new int[]{0, 2, 0}).get(0);
        assertEquals("STRAIGHT", step.maneuver);
        assertEquals("Continue", step.message);
    }

    @Test public void exitLanesAreLitForAMotorwayExit() throws Exception {
        RouteIntelligence.LaneSection s = LaneTags.section(motorway("M60").put("turn:lanes", "slight_left|slight_left;through|through|through").put("lanes", 4),
                Boolean.TRUE, "MOTORWAY_EXIT_LEFT", -20, 0, 300, 0);
        assertArrayEquals(new boolean[]{true, true, false, false}, rec(s));
        assertEquals("Use either of the two left lanes", IntelligentGuidance.lanePhrase(s));
    }

    // ---- roundabouts ----

    @Test public void roundaboutApproachLanesFollowTheOverallTurn() throws Exception {
        JSONObject approach = oneway("A", "left|through|right");
        assertArrayEquals(new boolean[]{true, false, false}, rec(LaneTags.section(approach, Boolean.TRUE, "ROUNDABOUT", -90, 0, 100, 0)));
        assertArrayEquals(new boolean[]{false, true, false}, rec(LaneTags.section(approach, Boolean.TRUE, "ROUNDABOUT", 5, 0, 100, 0)));
        assertArrayEquals(new boolean[]{false, false, true}, rec(LaneTags.section(approach, Boolean.TRUE, "ROUNDABOUT", 95, 0, 100, 0)));
        assertNull(LaneTags.section(approach, Boolean.TRUE, "ROUNDABOUT", Double.NaN, 0, 100, 0));
        assertNull(LaneTags.section(approach, Boolean.TRUE, "ROUNDABOUT_EXIT", 0, 0, 100, 0));
    }

    @Test public void roundaboutLanesComeFromTheRoute() throws Exception {
        // Approach from the south, round a 30 m ring clockwise, leave to the east: a right turn overall.
        List<GeoMath.Point> pts = new ArrayList<>();
        pts.add(m(0, -150));
        double r = 30;
        // Enter at the south of the ring (0,-30) and go clockwise (west, north, east): UK direction.
        for (int a = 0; a <= 270; a += 30) {
            double rad = Math.toRadians(a);
            pts.add(m(-r * Math.sin(rad), -r * Math.cos(rad)));
        }
        pts.add(m(150, 0));
        Map<Long, JSONObject> tags = new HashMap<>();
        List<Long> ways = new ArrayList<>();
        tags.put(1L, oneway("London Road", "left|left;through|right"));
        tags.put(2L, new JSONObject().put("highway", "primary").put("junction", "roundabout"));
        tags.put(3L, oneway("Station Road", null));
        ways.add(1L);
        for (int i = 0; i < 9; i++) ways.add(2L);
        ways.add(3L);
        JunctionDetail[] details = new JunctionDetail[pts.size()];
        for (int i = 2; i < 10; i++) details[i] = JunctionDetail.NONE;
        details[4] = new JunctionDetail(1, false, false, false);
        details[7] = new JunctionDetail(1, false, false, false);
        int[] choices = new int[pts.size()];
        Arrays.fill(choices, 2);
        List<TomTomApi.Instruction> steps = NativeManeuvers.steps(pts, ways, tags, choices, details);
        assertEquals("ROUNDABOUT", steps.get(0).maneuver);
        List<RouteIntelligence.LaneSection> lanes = NativeManeuvers.lanes(pts, ways, tags, steps);
        assertEquals(1, lanes.size());
        assertArrayEquals(new boolean[]{false, false, true}, rec(lanes.get(0)));

        // The framing box covers the whole ring, including the untravelled south-east quarter.
        double entry = steps.get(0).routeOffsetMetres, exit = steps.get(1).routeOffsetMetres;
        List<GeoMath.Point> box = JunctionFraming.roundaboutContext(d -> GeoMath.pointAtDistance(pts, d), GeoMath.length(pts), entry, exit);
        assertEquals(4, box.size());
        GeoMath.Point se = m(r * 0.7, -r * 0.7);
        double south = 90, north = -90, west = 180, east = -180;
        for (GeoMath.Point p : box) { south = Math.min(south, p.lat); north = Math.max(north, p.lat); west = Math.min(west, p.lon); east = Math.max(east, p.lon); }
        assertTrue(se.lat > south && se.lat < north && se.lon > west && se.lon < east);
        assertTrue(GeoMath.distance(new GeoMath.Point(south, west), new GeoMath.Point(north, east)) < 400);   // not a town-wide view
    }

    @Test public void circleThroughThreePointsFindsTheRing() {
        double[] c = JunctionFraming.circle(m(0, -30), m(-30, 0), m(0, 30));
        assertNotNull(c);
        assertEquals(30, c[2], 0.5);
        assertNull(JunctionFraming.circle(m(0, 0), m(0, 50), m(0, 100)));    // a straight line
        assertNull(JunctionFraming.circle(m(0, -400), m(-400, 0), m(0, 400)));   // too big to be a roundabout
    }

    // ---- camera ----

    private final List<GeoMath.Point> north = Arrays.asList(new GeoMath.Point(53.0, -2.0), new GeoMath.Point(53.02, -2.0));

    @Test public void roundaboutSpanWidensTheViewToShowTheWholeRoundabout() {
        GeoMath.Point car = new GeoMath.Point(53.001, -2.0);
        NavigationCamera.Frame plain = NavigationCamera.calculate(north, car, 100, 180, 8, 1400, 180, 260, false, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, NavigationCamera.Ahead.NONE);
        NavigationCamera.Frame whole = NavigationCamera.calculate(north, car, 100, 180, 8, 1400, 180, 260, false, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, new NavigationCamera.Ahead(150, Double.NaN, false));
        assertTrue(whole.zoom < plain.zoom);
        assertTrue(whole.zoom > NavigationCamera.MIN_ZOOM);
    }

    @Test public void closelyFollowingTurnStaysInView() {
        GeoMath.Point car = new GeoMath.Point(53.001, -2.0);
        NavigationCamera.Frame plain = NavigationCamera.calculate(north, car, 100, 160, 8, 1400, 180, 260, false, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, NavigationCamera.Ahead.NONE);
        NavigationCamera.Frame both = NavigationCamera.calculate(north, car, 100, 160, 8, 1400, 180, 260, false, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, new NavigationCamera.Ahead(0, 280, false));
        assertTrue(both.zoom < plain.zoom);
        NavigationCamera.Frame far = NavigationCamera.calculate(north, car, 100, 160, 8, 1400, 180, 260, false, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, new NavigationCamera.Ahead(0, 900, false));
        assertEquals(plain.zoom, far.zoom, 1e-9);
    }

    @Test public void immersiveKeepsTheDriversEyeTiltThroughTheJunction() {
        GeoMath.Point car = new GeoMath.Point(53.001, -2.0);
        NavigationCamera.Frame normal = NavigationCamera.calculate(north, car, 100, 130, 8, 1400, 180, 260, true, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, NavigationCamera.Ahead.NONE);
        NavigationCamera.Frame immersive = NavigationCamera.calculate(north, car, 100, 130, 8, 1400, 180, 260, true, Double.NaN, NavigationCamera.AUTO_ZOOM_ON, new NavigationCamera.Ahead(0, Double.NaN, true));
        assertTrue(immersive.tiltDegrees >= NavigationCamera.IMMERSIVE_TURN_TILT - 1e-9);
        assertTrue(immersive.tiltDegrees > normal.tiltDegrees + 10);
        assertEquals(NavigationCamera.IMMERSIVE_TILT, NavigationCamera.immersiveTilt(1000), 1e-9);
        assertEquals(NavigationCamera.IMMERSIVE_TURN_TILT, NavigationCamera.immersiveTilt(0), 1e-9);
        assertEquals(normal.roadBearingDegrees, immersive.roadBearingDegrees, 1e-9);
        assertTrue(DrivingDisplayPolicy.tilt(40, DrivingDisplayPolicy.CAMERA_IMMERSIVE_3D) > 0);
        assertFalse(DrivingDisplayPolicy.northUp(DrivingDisplayPolicy.CAMERA_IMMERSIVE_3D));
    }

    @Test public void closeUpZoomsInOnlyWhileTheCarStillFits() {
        GeoMath.Point junction = m(0, 60), car = m(0, 0);
        List<GeoMath.Point> box = Arrays.asList(m(-30, 25), m(30, 25), m(-30, 160), m(30, 160));
        double requested = 17.0;
        double closer = JunctionFraming.closerZoom(requested, junction, car, box, 0, 30, 1080, 2200, 300, 500, 40);
        assertTrue(closer > requested);
        assertTrue(closer <= requested + JunctionFraming.CLOSER_MAX + 1e-9);
        // A car far behind the box: no extra zoom (it would push the car off the screen).
        double far = JunctionFraming.closerZoom(requested, junction, m(0, -2000), box, 0, 30, 1080, 2200, 300, 500, 40);
        assertEquals(JunctionFraming.fitZoom(requested, junction, m(0, -2000), box, 0, 30, 1080, 2200, 300, 500, 40), far, 1e-9);
    }
}
