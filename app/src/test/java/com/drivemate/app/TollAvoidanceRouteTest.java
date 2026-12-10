package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Avoiding tolls changes the route search itself, not just a label (Phase 3.2). Synthetic tile, simulation only. */
public class TollAvoidanceRouteTest {
    static final int LAT = 51_000_000;
    // 1 --(way 200, toll)-- 2 directly; 1 -- 3 -- 2 by the free ways 201 and 202, which are slower.
    static JSONArray edge(long eid, long dst, long way, long mm, long ms) throws Exception {
        return new JSONArray().put(eid).put(dst).put("1020_0").put(way).put(mm).put(ms);
    }
    static JSONArray node(long id, int lat, int lon, JSONArray... edges) throws Exception {
        JSONArray e = new JSONArray();
        for (JSONArray x : edges) e.put(x);
        return new JSONArray().put(id).put(lat).put(lon).put(e).put(new JSONArray());
    }
    static JSONArray way(long id, String toll) throws Exception {
        JSONObject tags = new JSONObject().put("highway", "primary");
        if (toll != null) tags.put("toll", toll);
        return new JSONArray().put(id).put(tags).put(new JSONArray()).put(new JSONArray());
    }
    static DmTileEngine engine() throws Exception {
        JSONArray nodes = new JSONArray()
            .put(node(1, LAT, 10_000, edge(1, 2, 200, 1_500_000, 100_000), edge(2, 3, 201, 1_200_000, 150_000)))
            .put(node(2, LAT, 40_000, edge(3, 1, 200, 1_500_000, 100_000), edge(4, 3, 202, 1_200_000, 150_000)))
            .put(node(3, LAT + 5_000, 25_000, edge(5, 1, 201, 1_200_000, 150_000), edge(6, 2, 202, 1_200_000, 150_000)));
        JSONObject tile = new JSONObject().put("nodes", nodes)
            .put("features", new JSONArray().put(way(200, "yes")).put(way(201, null)).put(way(202, "no")))
            .put("places", new JSONArray());
        Map<String, JSONObject> tiles = new TreeMap<>();
        tiles.put("1020_0", tile);
        return new DmTileEngineJoinTest.Pack(tiles, false).engine();
    }
    static final GeoMath.Point FROM = new GeoMath.Point(LAT / 1e6, 0.010), TO = new GeoMath.Point(LAT / 1e6, 0.040);

    @Test public void withoutPreferencesTheTollRoadIsTheFastestRoute() throws Exception {
        DmTileEngine.Route r = engine().route(FROM, TO);
        assertEquals(Arrays.asList(200L), r.ways);
    }

    @Test public void avoidingTollsTakesTheLongerFreeRoad() throws Exception {
        DmTileEngine.Route r = engine().route(FROM, TO, null, Double.NaN, null, new RoutePreferences(false, false, false, true));
        assertEquals(Arrays.asList(201L, 202L), r.ways);
        assertTrue(r.seconds > 100);
    }

    @Test public void otherAvoidancesDoNotAvoidTolls() throws Exception {
        DmTileEngine.Route r = engine().route(FROM, TO, null, Double.NaN, null, new RoutePreferences(true, true, true, false));
        assertEquals(Arrays.asList(200L), r.ways);
    }
}
