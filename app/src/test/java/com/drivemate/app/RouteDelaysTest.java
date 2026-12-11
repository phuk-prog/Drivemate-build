package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Signals, crossings and sharp turns add waiting time to the shown ETA, never change the route. */
public class RouteDelaysTest {
    static final int LAT = 51_020_000, LON = 10_000;
    static final double KMH = 48;

    /** nodes: {id, dLat, dLon} in microdegrees from (LAT, LON); ways: {way id, node ids...}; roadside: node id to tags. */
    static DmTileEngine engine(long[][] nodes, long[][] ways, Map<Long, JSONObject> roadside) throws Exception {
        String cell = Math.floorDiv(LAT, 50000) + "_" + Math.floorDiv(LON, 50000);
        Map<Long, long[]> at = new HashMap<>();
        for (long[] n : nodes) at.put(n[0], n);
        Map<Long, JSONArray> edges = new HashMap<>();
        long eid = 1;
        for (long[] n : nodes) edges.put(n[0], new JSONArray());
        for (long[] w : ways) {
            for (int i = 1; i + 1 < w.length; i++) {
                for (int dir = 0; dir < 2; dir++) {
                    long from = dir == 0 ? w[i] : w[i + 1], to = dir == 0 ? w[i + 1] : w[i];
                    double m = GeoMath.distance(point(at.get(from)), point(at.get(to)));
                    edges.get(from).put(new JSONArray().put(eid++).put(to).put(cell).put(w[0])
                            .put(Math.round(m * 1000)).put(Math.round(m / (KMH / 3.6) * 1000)));
                }
            }
        }
        JSONArray jn = new JSONArray(), feats = new JSONArray(), side = new JSONArray();
        for (long[] n : nodes) {
            jn.put(new JSONArray().put(n[0]).put(LAT + n[1]).put(LON + n[2]).put(edges.get(n[0])).put(new JSONArray()));
            if (roadside.containsKey(n[0])) {
                side.put(new JSONArray().put(n[0]).put(LAT + n[1]).put(LON + n[2]).put(roadside.get(n[0])));
            }
        }
        for (long[] w : ways) {
            feats.put(new JSONArray().put(w[0]).put(new JSONObject().put("highway", "tertiary")).put(new JSONArray()).put(new JSONArray()));
        }
        Map<String, JSONObject> tiles = new TreeMap<>();
        tiles.put(cell, new JSONObject().put("nodes", jn).put("features", feats).put("places", new JSONArray())
                .put("roadside_nodes", side));
        return new DmTileEngineJoinTest.Pack(tiles, false).engine();
    }

    static GeoMath.Point point(long[] n) { return new GeoMath.Point((LAT + n[1]) / 1e6, (LON + n[2]) / 1e6); }

    static JSONObject tags(String... kv) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
        return o;
    }

    /** One straight way 1-2-3-4-5, 70 m apart (east). */
    static final long[][] LINE = {{1, 0, 0}, {2, 0, 1000}, {3, 0, 2000}, {4, 0, 3000}, {5, 0, 4000}};
    static final long[][] LINE_WAYS = {{10, 1, 2, 3, 4, 5}};

    static DmTileEngine.Route route(long[][] nodes, long[][] ways, Map<Long, JSONObject> side, long from, long to) throws Exception {
        long[] a = null, b = null;
        for (long[] n : nodes) { if (n[0] == from) a = n; if (n[0] == to) b = n; }
        return engine(nodes, ways, side).route(point(a), point(b));
    }

    @Test public void plainRoadAddsNothing() throws Exception {
        DmTileEngine.Route r = route(LINE, LINE_WAYS, new HashMap<>(), 1, 5);
        assertEquals(r.metres / (KMH / 3.6), r.seconds, 0.01);
    }

    @Test public void signalAddsItsDelayToShownTimeOnly() throws Exception {
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(3L, tags("highway", "traffic_signals"));
        DmTileEngine.Route r = route(LINE, LINE_WAYS, side, 1, 5);
        assertEquals(r.metres / (KMH / 3.6) + RouteDelays.SIGNAL_SECONDS, r.seconds, 0.01);
        // elapsed times stay cumulative and end at the total
        assertEquals(r.seconds, r.elapsedSeconds.get(r.elapsedSeconds.size() - 1), 1e-9);
        for (int i = 1; i < r.elapsedSeconds.size(); i++) assertTrue(r.elapsedSeconds.get(i) >= r.elapsedSeconds.get(i - 1));
    }

    @Test public void nodesOfOneJunctionCountOnce() throws Exception {
        long[][] nodes = {{1, 0, 0}, {2, 0, 1000}, {3, 0, 1100}, {4, 0, 1200}, {5, 0, 3000}}; // 2-3-4 within 30 m
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(2L, tags("highway", "traffic_signals"));
        side.put(3L, tags("highway", "crossing", "crossing", "traffic_signals"));
        side.put(4L, tags("highway", "traffic_signals"));
        DmTileEngine.Route r = route(nodes, new long[][]{{10, 1, 2, 3, 4, 5}}, side, 1, 5);
        double base = r.metres / (KMH / 3.6);
        // signal, its crossing and the second signal head are one junction: the signal delay is charged once
        assertEquals(base + RouteDelays.SIGNAL_SECONDS, r.seconds, 0.01);
    }

    @Test public void crossingBeforeItsSignalIsUpgradedNotDoubled() throws Exception {
        long[][] nodes = {{1, 0, 0}, {2, 0, 1000}, {3, 0, 1100}, {4, 0, 3000}};
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(2L, tags("highway", "crossing", "crossing", "traffic_signals"));
        side.put(3L, tags("highway", "traffic_signals"));
        DmTileEngine.Route r = route(nodes, new long[][]{{10, 1, 2, 3, 4}}, side, 1, 4);
        assertEquals(r.metres / (KMH / 3.6) + RouteDelays.SIGNAL_SECONDS, r.seconds, 0.01);
    }

    @Test public void zebraAddsItsOwnDelay() throws Exception {
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(3L, tags("highway", "crossing", "crossing", "zebra"));
        DmTileEngine.Route r = route(LINE, LINE_WAYS, side, 1, 5);
        assertEquals(r.metres / (KMH / 3.6) + RouteDelays.ZEBRA_SECONDS, r.seconds, 0.01);
    }

    @Test public void startAndEndNodesCostNothing() throws Exception {
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(1L, tags("highway", "traffic_signals"));
        side.put(5L, tags("highway", "traffic_signals"));
        DmTileEngine.Route r = route(LINE, LINE_WAYS, side, 1, 5);
        assertEquals(r.metres / (KMH / 3.6), r.seconds, 0.01);
    }

    @Test public void rightTurnCostsMoreThanLeft() throws Exception {
        // east along way 10 to node 3, then south (right) or north (left) along way 11
        long[][] nodes = {{1, 0, 0}, {2, 0, 1000}, {3, 0, 2000}, {4, -1500, 2000}, {5, 1500, 2000}};
        long[][] ways = {{10, 1, 2, 3}, {11, 3, 4}, {12, 3, 5}};
        DmTileEngine.Route right = route(nodes, ways, new HashMap<>(), 1, 4);
        DmTileEngine.Route left = route(nodes, ways, new HashMap<>(), 1, 5);
        assertEquals(right.metres / (KMH / 3.6) + RouteDelays.RIGHT_TURN_SECONDS, right.seconds, 0.01);
        assertEquals(left.metres / (KMH / 3.6) + RouteDelays.LEFT_TURN_SECONDS, left.seconds, 0.01);
    }

    @Test public void aSignalDoesNotSendTheRouteOnALongDetour() throws Exception {
        // direct way 10 (1-2) has a signal (5 s); the detour 1-3-4-2 is about 25 s longer, so the search keeps the direct road
        long[][] nodes = {{1, 0, 0}, {2, 0, 6000}, {3, 1500, 0}, {4, 1500, 6000}, {5, 0, 3000}};
        long[][] ways = {{10, 1, 5, 2}, {11, 1, 3}, {12, 3, 4}, {13, 4, 2}};
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(5L, tags("highway", "traffic_signals"));
        DmTileEngine.Route r = route(nodes, ways, side, 1, 2);
        assertEquals(Arrays.asList(10L, 10L), r.ways);
    }

    @Test public void theSearchPrefersTheRoadWithoutSignalsWhenItCostsLessThanTheDelay() throws Exception {
        // the parallel road is only ~2 s longer than the direct one, which has a signal worth 5 s
        long[][] nodes = {{1, 0, 0}, {2, 0, 6000}, {3, 100, 0}, {4, 100, 6000}, {5, 0, 3000}};
        long[][] ways = {{10, 1, 5, 2}, {11, 1, 3}, {12, 3, 4}, {13, 4, 2}};
        Map<Long, JSONObject> side = new HashMap<>();
        side.put(5L, tags("highway", "traffic_signals"));
        assertEquals(Arrays.asList(11L, 12L, 13L), route(nodes, ways, side, 1, 2).ways);
        // without the signal the direct road wins, as it is shorter
        assertEquals(Arrays.asList(10L, 10L), route(nodes, ways, new HashMap<>(), 1, 2).ways);
    }

    @Test public void kinds() throws Exception {
        assertEquals(RouteDelays.SIGNAL, RouteDelays.kind(tags("highway", "traffic_signals")));
        assertEquals(RouteDelays.CROSSING_SIGNAL, RouteDelays.kind(tags("highway", "crossing", "crossing", "traffic_signals")));
        assertEquals(RouteDelays.ZEBRA, RouteDelays.kind(tags("highway", "crossing", "crossing", "zebra")));
        assertEquals(RouteDelays.NONE, RouteDelays.kind(tags("highway", "crossing")));
        assertEquals(RouteDelays.NONE, RouteDelays.kind(tags("traffic_calming", "hump")));
        assertEquals(RouteDelays.NONE, RouteDelays.kind(null));
        assertEquals(0, RouteDelays.turnSeconds(45), 0);
        assertEquals(RouteDelays.RIGHT_TURN_SECONDS, RouteDelays.turnSeconds(90), 0);
        assertEquals(RouteDelays.LEFT_TURN_SECONDS, RouteDelays.turnSeconds(-90), 0);
    }
}
