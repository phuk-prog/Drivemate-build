package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Connectivity regressions of the raw tile engine on small synthetic one-cell packs.
 * 1) A driver who took a wrong turn into a dead end (cul-de-sac) must be able to turn round there.
 * 2) The nearest junctions of a start or end can all sit in tiny isolated pockets (a closed compound, a car park);
 *    they must not use up the candidates and the attempt budget so that the connected road behind them is never tried.
 * A route must still never be invented: an explicit no-U-turn restriction, a real one-way and a pocket that is truly
 * cut off from the rest of the map all keep failing.
 */
public class DmTileEngineConnectivityTest {
    static final String CELL = "1020_0"; // lat 51.00-51.05, lon 0.00-0.05
    static final long WAY_MAIN = 1, WAY_SPUR = 2;

    /** A synthetic graph: nodes by id with coordinates, directed edges with their way. */
    static final class G {
        final Map<Long, int[]> at = new LinkedHashMap<>();
        final Map<Long, List<long[]>> out = new HashMap<>();   // {dst, way}
        final Map<Long, List<long[]>> rules = new HashMap<>(); // {fromWay, toWay, policy}
        long eid = 1;
        G node(long id, double lat, double lon) { at.put(id, new int[]{(int) Math.round(lat * 1e6), (int) Math.round(lon * 1e6)}); out.put(id, new ArrayList<>()); return this; }
        G oneWay(long a, long b, long way) { out.get(a).add(new long[]{b, way}); return this; }
        G twoWay(long a, long b, long way) { return oneWay(a, b, way).oneWay(b, a, way); }
        G rule(long node, long fromWay, long toWay, long policy) { rules.computeIfAbsent(node, k -> new ArrayList<>()).add(new long[]{fromWay, toWay, policy}); return this; }

        DmTileEngine engine() throws Exception {
            JSONArray nodes = new JSONArray();
            Set<Long> ways = new TreeSet<>();
            for (Map.Entry<Long, int[]> e : at.entrySet()) {
                JSONArray edges = new JSONArray();
                for (long[] o : out.get(e.getKey())) {
                    int[] from = e.getValue(), to = at.get(o[0]);
                    double metres = GeoMath.distance(new GeoMath.Point(from[0] / 1e6, from[1] / 1e6), new GeoMath.Point(to[0] / 1e6, to[1] / 1e6));
                    long mm = Math.max(1, Math.round(metres * 1000));
                    edges.put(new JSONArray().put(eid++).put(o[0]).put(CELL).put(o[1]).put(mm).put(mm / 10));
                    ways.add(o[1]);
                }
                JSONArray rs = new JSONArray();
                for (long[] r : rules.getOrDefault(e.getKey(), Collections.emptyList())) rs.put(new JSONArray().put(r[0]).put(r[1]).put(r[2]));
                nodes.put(new JSONArray().put(e.getKey()).put(e.getValue()[0]).put(e.getValue()[1]).put(edges).put(rs));
            }
            JSONArray features = new JSONArray();
            for (long w : ways) features.put(new JSONArray().put(w).put(new JSONObject().put("highway", "residential")).put(new JSONArray()).put(new JSONArray()));
            JSONObject tile = new JSONObject().put("nodes", nodes).put("features", features).put("places", new JSONArray());
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (GZIPOutputStream z = new GZIPOutputStream(b)) { z.write(tile.toString().getBytes(StandardCharsets.UTF_8)); }
            byte[] raw = b.toByteArray();
            String name = CELL + ".dmt.gz";
            JSONObject cat = new JSONObject().put(CELL, new JSONObject().put("name", name).put("bytes", raw.length).put("sha256", DmTileEngine.sha(raw)));
            byte[] manifest = new JSONObject().put("format", "drivemate-tiles-v1").put("cell_microdegrees", 50000).put("license", "ODbL-1.0")
                    .put("tile_encoding", "json").put("tiles", cat).put("global_rules", new JSONObject()).toString().getBytes(StandardCharsets.UTF_8);
            return new DmTileEngine(manifest, DmTileEngine.sha(manifest), n -> new java.io.ByteArrayInputStream(raw));
        }
        GeoMath.Point p(long id) { int[] a = at.get(id); return new GeoMath.Point(a[0] / 1e6, a[1] / 1e6); }
    }

    /** Main road C(2) - B(1) east-west; a spur runs north from B: B - D(3) - E(4), E is a dead end 700 m from the main road. */
    static G spur() {
        return new G().node(1, 51.010, 0.0250).node(2, 51.010, 0.0180).node(3, 51.017, 0.0250).node(4, 51.0175, 0.0250)
                .twoWay(2, 1, WAY_MAIN).twoWay(1, 3, WAY_SPUR).twoWay(3, 4, WAY_SPUR);
    }

    @Test public void wrongTurnIntoADeadEndCanTurnRoundThere() throws Exception {
        G g = spur();
        // The car is on the spur, heading north (away from the main road); only the dead end lies ahead.
        DmTileEngine.Route r = g.engine().route(g.p(3), g.p(2), null, 0.0, null);
        assertEquals(Arrays.asList(3L, 4L, 3L, 1L, 2L), r.nodeIds);
    }

    @Test public void deadEndTurnIsNotAllowedWhereARestrictionForbidsIt() throws Exception {
        G g = spur().rule(4, WAY_SPUR, WAY_SPUR, 3); // explicit no_u_turn at the end of the spur
        try { g.engine().route(g.p(3), g.p(2), null, 0.0, null); fail("an explicit no_u_turn must still be honoured"); }
        catch (DmTileEngine.CoverageException expected) { }
    }

    @Test public void deadEndRuleOnlyAppliesToRealDeadEnds() {
        List<long[]> none = Collections.emptyList();
        assertFalse(LocalRoutingPilot.allowed(7, 7, WAY_MAIN, none));          // a U-turn is not an ordinary turn
        assertFalse(LocalRoutingPilot.allowed(7, 7, WAY_MAIN, none, false));
        assertTrue(LocalRoutingPilot.allowed(7, 7, WAY_MAIN, none, true));     // ... except where there is no other way out
        assertFalse(LocalRoutingPilot.allowed(7, 7, WAY_MAIN, Collections.singletonList(new long[]{WAY_MAIN, 3}), true));
        assertFalse(LocalRoutingPilot.allowed(7, 8, WAY_MAIN, Collections.singletonList(new long[]{WAY_MAIN, 1}), true));
    }

    /** A closed compound of {@code n} junctions in a chain going north from (lat, lon), 4 m apart, no way out. */
    static G pocket(G g, long firstId, int n, double lat, double lon) {
        for (int k = 0; k < n; k++) {
            g.node(firstId + k, lat + k * 0.00004, lon);
            if (k > 0) g.twoWay(firstId + k - 1, firstId + k, 9);
        }
        return g;
    }

    /** Main road M1(1) - M2(2) - M3(3) running east at lat 51.021, M1 about 110 m north of the pocket. */
    static G mainRoad() {
        return new G().node(1, 51.0210, 0.0200).node(2, 51.0210, 0.0230).node(3, 51.0210, 0.0260)
                .twoWay(1, 2, WAY_MAIN).twoWay(2, 3, WAY_MAIN);
    }

    @Test public void startInsideALargePocketStillFindsTheRoadBehindIt() throws Exception {
        // 14 isolated junctions sit closer to the start than any real road: more than START_CANDIDATES used to be.
        G g = pocket(mainRoad(), 100, 14, 51.0200, 0.0200);
        DmTileEngine.Route r = g.engine().route(new GeoMath.Point(51.0200, 0.0200), g.p(3));
        assertEquals(Arrays.asList(1L, 2L, 3L), r.nodeIds);
    }

    @Test public void endInsideALargePocketStillFindsTheRoadBehindIt() throws Exception {
        // The destination lies beside a closed compound of 10 junctions that nothing can drive into.
        G g = pocket(mainRoad(), 100, 10, 51.02098, 0.0264);
        DmTileEngine.Route r = g.engine().route(g.p(1), new GeoMath.Point(51.02100, 0.0264));
        assertEquals(Arrays.asList(1L, 2L, 3L), r.nodeIds);
    }

    @Test public void pocketsDoNotUseUpTheAttemptsOnBothEnds() throws Exception {
        G g = pocket(pocket(mainRoad(), 100, 14, 51.0200, 0.0200), 200, 10, 51.02098, 0.0264);
        DmTileEngine.Route r = g.engine().route(new GeoMath.Point(51.0200, 0.0200), new GeoMath.Point(51.02100, 0.0264));
        assertEquals(Arrays.asList(1L, 2L, 3L), r.nodeIds);
    }

    @Test public void aStartWithNothingConnectedNearbyStillFails() throws Exception {
        // Only a pocket within the snap radius: no route may be invented.
        G g = pocket(new G().node(1, 51.0300, 0.0400).node(2, 51.0300, 0.0430).twoWay(1, 2, WAY_MAIN), 100, 14, 51.0200, 0.0200);
        try { g.engine().route(new GeoMath.Point(51.0200, 0.0200), g.p(2)); fail("a pocket is not connected to the destination"); }
        catch (DmTileEngine.CoverageException expected) { }
    }

    @Test public void aOneWayRoadIsStillNotDrivenAgainstItsDirection() throws Exception {
        // 1 -> 2 -> 3 is one way; going from 3 back to 1 is impossible, and a pocket near the end must not change that.
        G g = pocket(new G().node(1, 51.0210, 0.0200).node(2, 51.0210, 0.0230).node(3, 51.0210, 0.0260)
                .oneWay(1, 2, WAY_MAIN).oneWay(2, 3, WAY_MAIN), 100, 8, 51.02098, 0.0202);
        assertEquals(Arrays.asList(1L, 2L, 3L), g.engine().route(g.p(1), g.p(3)).nodeIds);
        try { g.engine().route(g.p(3), g.p(1)); fail("one way must hold"); }
        catch (DmTileEngine.CoverageException expected) { }
    }
}
