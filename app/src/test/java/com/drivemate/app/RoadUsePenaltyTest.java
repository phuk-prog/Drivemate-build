package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Service roads and bus streets are used to reach a place on them, not as shortcuts (navigation ladder rung 1:
 * DriveMate was the only engine cutting through a 30 mph car-park road and a bus street).
 *
 * Synthetic square, one tile: start node 1 and end node 2 are 420 m apart on way 10; the alternative goes
 * 1-3-4-2 (754 m, 57 s, plus 12 s of right turns when turn penalties are on) on tertiary ways 11-13. Every way is
 * timed at 48 km/h (30 mph).
 */
public class RoadUsePenaltyTest {
    static final int LAT = 51_000_000, LON = 10_000;
    static final long[][] NODES = {{1, LAT, LON}, {2, LAT, LON + 6000}, {3, LAT + 1500, LON}, {4, LAT + 1500, LON + 6000}};
    static final double KMH = 48;

    static String cell() { return Math.floorDiv(LAT, 50000) + "_" + Math.floorDiv(LON, 50000); }

    static GeoMath.Point point(long id) {
        for (long[] n : NODES) if (n[0] == id) return new GeoMath.Point(n[1] / 1e6, n[2] / 1e6);
        throw new IllegalArgumentException();
    }

    /** ways: {way id, node a, node b}; tags per way id. */
    static DmTileEngine engine(long[][] ways, Map<Long, JSONObject> tags) throws Exception {
        JSONArray nodes = new JSONArray(), features = new JSONArray();
        long eid = 1;
        for (long[] n : NODES) {
            JSONArray edges = new JSONArray();
            for (long[] w : ways) {
                for (int dir = 0; dir < 2; dir++) {
                    long from = dir == 0 ? w[1] : w[2], to = dir == 0 ? w[2] : w[1];
                    if (from != n[0]) continue;
                    double m = GeoMath.distance(point(from), point(to));
                    edges.put(new JSONArray().put(eid++).put(to).put(cell()).put(w[0])
                            .put(Math.round(m * 1000)).put(Math.round(m / (KMH / 3.6) * 1000)));
                }
            }
            nodes.put(new JSONArray().put(n[0]).put(n[1]).put(n[2]).put(edges).put(new JSONArray()));
        }
        for (long[] w : ways) {
            features.put(new JSONArray().put(w[0]).put(tags.get(w[0])).put(new JSONArray()).put(new JSONArray()));
        }
        Map<String, JSONObject> tiles = new TreeMap<>();
        tiles.put(cell(), new JSONObject().put("nodes", nodes).put("features", features).put("places", new JSONArray()));
        return new DmTileEngineJoinTest.Pack(tiles, false).engine();
    }

    static JSONObject tags(String... kv) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
        return o;
    }

    static final long[][] SQUARE = {{10, 1, 2}, {11, 1, 3}, {12, 3, 4}, {13, 4, 2}};

    static Map<Long, JSONObject> square(JSONObject direct) throws Exception {
        Map<Long, JSONObject> t = new HashMap<>();
        t.put(10L, direct);
        for (long w = 11; w <= 13; w++) t.put(w, tags("highway", "tertiary", "maxspeed", "30 mph"));
        return t;
    }

    @Test public void ordinaryStreetShortcutIsTaken() throws Exception {
        DmTileEngine.Route r = engine(SQUARE, square(tags("highway", "tertiary", "maxspeed", "30 mph")))
                .route(point(1), point(2));
        assertEquals(Collections.singletonList(10L), r.ways);
    }

    @Test public void serviceRoadIsNotAShortcutEvenWith30mphSign() throws Exception {
        DmTileEngine.Route r = engine(SQUARE, square(tags("highway", "service", "maxspeed", "30 mph")))
                .route(point(1), point(2));
        assertEquals(Arrays.asList(11L, 12L, 13L), r.ways);
    }

    @Test public void busStreetIsNotAShortcut() throws Exception {
        DmTileEngine.Route r = engine(SQUARE, square(tags("highway", "unclassified", "bus", "designated")))
                .route(point(1), point(2));
        assertEquals(Arrays.asList(11L, 12L, 13L), r.ways);
    }

    @Test public void sideStreetIsNotARatRunBetweenMainRoads() throws Exception {
        // 420 m of residential at 1.3 x 32 s (41 s) (1.0 x 32 s in this variant) still beats the main-road detour, so a side street is still
        // taken...
        DmTileEngine.Route r = engine(SQUARE, square(tags("highway", "residential", "maxspeed", "30 mph")))
                .route(point(1), point(2));
        assertEquals(Collections.singletonList(10L), r.ways);
        // ...but a living street searched at 10 km/h (151 s) is not.
        r = engine(SQUARE, square(tags("highway", "living_street", "maxspeed", "20 mph"))).route(point(1), point(2));
        assertEquals(Arrays.asList(11L, 12L, 13L), r.ways);
    }

    @Test public void busStreetOpenToCarsIsAnOrdinaryStreet() throws Exception {
        DmTileEngine.Route r = engine(SQUARE, square(tags("highway", "tertiary", "bus", "designated", "motor_vehicle", "yes")))
                .route(point(1), point(2));
        assertEquals(Collections.singletonList(10L), r.ways);
    }

    @Test public void onlyRoadIsStillUsedAndRealTimeIsUnchanged() throws Exception {
        Map<Long, JSONObject> t = new HashMap<>();
        t.put(10L, tags("highway", "service", "maxspeed", "30 mph"));
        DmTileEngine.Route r = engine(new long[][]{{10, 1, 2}}, t).route(point(1), point(2));
        assertEquals(Collections.singletonList(10L), r.ways);
        double metres = GeoMath.distance(point(1), point(2));
        assertEquals(metres / (KMH / 3.6), r.seconds, 0.01); // shown time is the real one, not the search penalty
    }

    @Test public void profiles() {
        assertSame(RoadUsePenalty.NONE, RoadUsePenalty.profile(null));
        assertSame(RoadUsePenalty.NONE, RoadUsePenalty.profile("tertiary", "", "", "", "", "", ""));
        assertEquals(RoadUsePenalty.MINOR_FACTOR, RoadUsePenalty.profile("residential", "", "", "", "", "", "")[1], 0);
        assertEquals(3.6 / 15, RoadUsePenalty.profile("service", "", "", "", "", "", "")[0], 1e-9);
        assertEquals(10.0, RoadUsePenalty.profile("primary", "", "designated", "", "", "", "")[1], 0);
        assertEquals(13.0, RoadUsePenalty.profile("unclassified", "designated", "", "", "", "", "")[1], 1e-9);
        assertFalse(RoadUsePenalty.busStreet("designated", "", "permissive", "", "", ""));
        // 100 m at 48 km/h (7.5 s) on a service road is searched as 100 m at 15 km/h (24 s).
        assertEquals(24.0, RoadUsePenalty.apply(RoadUsePenalty.profile("service", "", "", "", "", "", ""), 7.5, 100), 1e-9);
    }
}
