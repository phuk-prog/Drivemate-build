package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * The tile cache is limited by estimated bytes, not by tile count. On the emulator one route over the 11-tile
 * Stockport pack held 6 to 10 fully parsed tiles (100 to 190 MB of a 192 MB heap) because the count limit (24)
 * was never reached, and 8 to 12 more stayed softly held afterwards. Here a road crosses 12 synthetic cells whose
 * ways sections are large; the whole route is scanned (tags, turns, junctions, intelligence) and the bytes held
 * firmly must stay within the budget plus the one tile being read, with the same answers as an unlimited cache.
 */
public class DmTileEngineBudgetTest {
    static final int CELLS = 12, LAT = 51_000_000, FILLER_WAYS = 500;
    static String cell(int c) { return Math.floorDiv(LAT, 50000) + "_" + c; }
    static int lon(int c) { return c * 50000 + 25000; }

    static JSONArray edge(long eid, int to, long way) throws Exception {
        return new JSONArray().put(eid).put(to + 1L).put(cell(to)).put(way).put(1_000_000L).put(100_000L);
    }

    /** Cell c holds junction c+1 and a long ways section: the road ways plus filler ways with many vertices. */
    static DmTileEngineJoinTest.Pack pack() throws Exception {
        Map<String, JSONObject> tiles = new TreeMap<>();
        long eid = 1;
        for (int c = 0; c < CELLS; c++) {
            JSONArray edges = new JSONArray();
            if (c > 0) edges.put(edge(eid++, c - 1, 100 + c - 1));
            if (c < CELLS - 1) edges.put(edge(eid++, c + 1, 100 + c));
            JSONArray nodes = new JSONArray().put(new JSONArray().put(c + 1L).put(LAT).put(lon(c)).put(edges).put(new JSONArray()));
            JSONArray features = new JSONArray();
            for (long way : new long[]{100 + c - 1, 100 + c}) {
                if (way < 100 || way > 100 + CELLS - 2) continue;
                features.put(new JSONArray().put(way).put(new JSONObject().put("highway", "primary").put("name", "Road " + way))
                        .put(new JSONArray().put(new JSONArray().put(LAT).put(lon(c)))).put(new JSONArray()));
            }
            for (int w = 0; w < FILLER_WAYS; w++) {
                JSONArray coords = new JSONArray();
                for (int v = 0; v < 30; v++) coords.put(new JSONArray().put(LAT + w * 10 + v).put(lon(c) + v * 7));
                features.put(new JSONArray().put(1_000_000L + c * 1000L + w).put(new JSONObject().put("highway", "residential").put("name", "Filler " + w))
                        .put(coords).put(new JSONArray()));
            }
            JSONArray roadside = new JSONArray();
            for (int r = 0; r < 450; r++) {
                roadside.put(new JSONArray().put(5_000_000L + c * 10_000L + r).put(LAT + r).put(lon(c) + r % 100)
                        .put(new JSONObject().put(r < 3 ? "highway" : "amenity", r < 3 ? "speed_camera" : "bench").put("note", "roadside record " + r)));
            }
            tiles.put(cell(c), new JSONObject().put("nodes", nodes).put("features", features).put("places", new JSONArray()).put("roadside_nodes", roadside));
        }
        return new DmTileEngineJoinTest.Pack(tiles, false);
    }

    static GeoMath.Point at(int c) { return new GeoMath.Point(LAT / 1e6, lon(c) / 1e6); }

    static final class Scan {
        DmTileEngine.Route route; String tags; String choices; int details; long peak, afterFirm, afterSoft; String cameras, shown, way;
    }

    static Scan scan(DmTileEngine e) throws Exception {
        Scan s = new Scan();
        s.route = e.route(at(0), at(CELLS - 1));
        Map<Long, JSONObject> tags = e.routeTags(s.route);
        s.tags = new TreeMap<>(tags).toString();
        s.choices = Arrays.toString(e.legalChoices(s.route));
        s.details = e.junctionDetails(s.route).length;
        e.routeIntelligence(s.route);
        // Display scans that read whole sections of every tile.
        s.cameras = new TreeSet<Long>(){{ for (JSONArray r : e.speedCameras(new double[]{-1, 50, 1, 52})) add(r.getLong(0)); }}.toString();
        s.way = e.wayTags(100L, e.keys()).toString();
        List<Long> shown = new ArrayList<>();
        for (JSONArray r : e.boundedFeatures(e.keys(), new double[]{-1, 50, 1, 52}, Collections.<Long>emptySet(), false, 100000, 10_000_000)) shown.add(r.getLong(0));
        s.shown = shown.toString();
        // A second pass over the same tiles, after parts were dropped, must read the same rows.
        assertEquals(s.tags, new TreeMap<>(e.routeTags(s.route)).toString());
        s.peak = e.takePeakBytes();
        s.afterFirm = e.cachedBytes();
        s.afterSoft = e.keptBytes();
        return s;
    }

    @Test public void firmlyHeldBytesStayWithinTheBudgetAndAnswersAreUnchanged() throws Exception {
        DmTileEngineJoinTest.Pack pack = pack();
        DmTileEngine open = pack.engine();
        open.setBudgets(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);   // no byte limit
        Scan unlimited = scan(open);
        // One fully parsed tile, for the allowance of "the tile being read".
        DmTileEngine probe = pack.engine();
        probe.setBudgets(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        probe.takePeakBytes();
        probe.features(Collections.singleton(cell(5)));
        probe.speedCameras(new double[]{0.26, 50.9, 0.29, 51.1});
        long oneTile = probe.takePeakBytes();
        assertTrue("tiles should be big enough to matter: " + oneTile, oneTile > 1_000_000);

        long active = 3 * oneTile, hard = 6 * oneTile, soft = 2 * oneTile;
        DmTileEngine bounded = pack.engine();
        bounded.setBudgets(active, hard, soft);
        Scan limited = scan(bounded);

        assertTrue("an unlimited cache holds the whole route: " + unlimited.peak, unlimited.peak > 6 * oneTile);
        assertTrue("held " + limited.peak + " bytes at once, budget " + active + " plus one tile " + oneTile,
                limited.peak <= active + oneTile);
        assertEquals("nothing is held firmly between calls", 0, limited.afterFirm);
        assertTrue("softly kept " + limited.afterSoft + " > " + soft, limited.afterSoft <= soft);
        // Same route, same tags, same turn choices.
        assertEquals(unlimited.route.nodeIds, limited.route.nodeIds);
        assertEquals(unlimited.route.ways, limited.route.ways);
        assertEquals(unlimited.route.metres, limited.route.metres, 0);
        assertEquals(unlimited.route.seconds, limited.route.seconds, 0);
        assertEquals(unlimited.tags, limited.tags);
        assertEquals(unlimited.choices, limited.choices);
        assertEquals(unlimited.details, limited.details);
        assertEquals(unlimited.cameras, limited.cameras);
        assertEquals(unlimited.shown, limited.shown);
        assertEquals(unlimited.way, limited.way);
    }

    /** Reading only some rows straight from the text must give exactly the rows a full parse gives for them. */
    @Test public void selectedRowsAreTheRowsOfAFullParse() throws Exception {
        String text = "[[1,{\"highway\":\"motorway\",\"lanes\":3},[[1,2],[3,4]],[]], [22,{\"name\":\"a ] [ \\\" b\"},[],[]],"
                + "[333,{\"highway\":\"residential\"},[[3,4]],[]],[-4,{\"x\":\"]\"},[],[]],[5,{\"highway\":\"motorway_link\"},[],[]]]";
        JSONArray full = new JSONArray(text);
        DmTileEngine.Lazy lazy = new DmTileEngine.Lazy(text, -1);
        List<JSONArray> rows = lazy.select(new HashSet<>(Arrays.asList(22L, -4L)), "motorway");
        List<Long> ids = new ArrayList<>();
        for (JSONArray r : rows) ids.add(r.getLong(0));
        assertEquals(Arrays.asList(1L, 22L, -4L, 5L), ids);
        for (JSONArray r : rows) {
            for (int i = 0; i < full.length(); i++) if (full.getJSONArray(i).getLong(0) == r.getLong(0)) assertEquals(full.getJSONArray(i).toString(), r.toString());
        }
        assertFalse("selecting must not build the whole tree", lazy.parsed());
        assertEquals(1, lazy.select(Collections.singleton(333L), null).size());
        // A full parse, dropped and parsed again, gives the same rows.
        assertEquals(full.toString(), lazy.get().toString());
        lazy.release();
        assertFalse(lazy.parsed());
        assertEquals(full.toString(), lazy.get().toString());
    }

    @Test public void defaultBudgetsSuitA192MegabyteHeap() {
        assertTrue(DmTileEngine.ACTIVE_BUDGET <= 64L << 20);
        assertTrue(DmTileEngine.HARD_BUDGET <= 96L << 20);
        assertTrue(DmTileEngine.SOFT_BUDGET <= 56L << 20);
        assertTrue(DmTileEngine.ACTIVE_BUDGET <= DmTileEngine.HARD_BUDGET);
    }
}
