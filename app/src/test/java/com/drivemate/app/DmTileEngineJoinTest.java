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
 * Cross-pack routing (Phase 2.3). Two synthetic region packs are cut the way tools/uk_region_packs.py cuts them:
 * original node ids, ways kept whole, edge ids restarting at 1 in every pack, and the border cell present in both.
 * A route that crosses the border must be found by the joined engine and by neither pack alone.
 * Simulation only; real packs are exercised by the map repository's pipeline tests.
 */
public class DmTileEngineJoinTest {
    static final int LAT = 51_000_000;
    // Nodes along one east-west road: 1,2 in cell 0, 3,4 in cell 1, 5 in cell 2 (longitude e6).
    static final long[] IDS = {1, 2, 3, 4, 5};
    static final int[] LON = {10_000, 30_000, 50_000, 70_000, 120_000};
    static String cell(int lon) { return Math.floorDiv(LAT, 50000) + "_" + Math.floorDiv(lon, 50000); }

    static JSONArray edge(long eid, int toIndex, long way, long mm) throws Exception {
        return new JSONArray().put(eid).put(IDS[toIndex]).put(cell(LON[toIndex])).put(way).put(mm).put(mm / 10);
    }

    /** A pack holding the given node indexes, each linked to its neighbours that are in {@code ways}. */
    static Map<String, JSONObject> tiles(int[] nodes, int[][] links, long[] wayIds) throws Exception {
        Map<String, JSONObject> out = new TreeMap<>();
        long eid = 1; // unique inside a pack, restarts at 1 in the next pack
        for (int n : nodes) {
            JSONObject t = out.get(cell(LON[n]));
            if (t == null) { t = new JSONObject().put("nodes", new JSONArray()).put("features", new JSONArray()).put("places", new JSONArray()); out.put(cell(LON[n]), t); }
            JSONArray edges = new JSONArray();
            for (int i = 0; i < links.length; i++) {
                int a = links[i][0], b = links[i][1];
                if (a == n) edges.put(edge(eid++, b, wayIds[i], 1_000_000));
                if (b == n) edges.put(edge(eid++, a, wayIds[i], 1_000_000));
            }
            t.getJSONArray("nodes").put(new JSONArray().put(IDS[n]).put(LAT).put(LON[n]).put(edges).put(new JSONArray()));
        }
        for (int i = 0; i < links.length; i++) {
            for (int n : new int[]{links[i][0], links[i][1]}) {
                JSONObject t = out.get(cell(LON[n]));
                if (t == null) continue;
                JSONArray f = t.getJSONArray("features");
                boolean have = false;
                for (int j = 0; j < f.length(); j++) if (f.getJSONArray(j).getLong(0) == wayIds[i]) have = true;
                if (!have) f.put(new JSONArray().put(wayIds[i]).put(new JSONObject().put("highway", "primary")).put(new JSONArray()).put(new JSONArray()));
            }
        }
        return out;
    }

    static byte[] gz(String s) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(b)) { g.write(s.getBytes(StandardCharsets.UTF_8)); }
        return b.toByteArray();
    }

    static final class Pack {
        final Map<String, byte[]> files = new HashMap<>();
        final byte[] manifest;
        final String sha;
        Pack(Map<String, JSONObject> tiles, boolean crossing) throws Exception {
            JSONObject cat = new JSONObject();
            for (Map.Entry<String, JSONObject> e : tiles.entrySet()) {
                byte[] raw = gz(e.getValue().toString());
                files.put(e.getKey() + ".dmt.gz", raw);
                JSONObject m = new JSONObject().put("name", e.getKey() + ".dmt.gz").put("bytes", raw.length).put("sha256", DmTileEngine.sha(raw));
                if (crossing) {
                    JSONObject c = new JSONObject();
                    for (String other : tiles.keySet()) if (!other.equals(e.getKey())) c.put(other, 1000);
                    m.put("crossing_ms", c);
                }
                cat.put(e.getKey(), m);
            }
            manifest = new JSONObject().put("format", "drivemate-tiles-v1").put("cell_microdegrees", 50000).put("license", "ODbL-1.0")
                .put("tile_encoding", "json").put("tiles", cat).put("global_rules", new JSONObject()).toString().getBytes(StandardCharsets.UTF_8);
            sha = DmTileEngine.sha(manifest);
        }
        DmTileEngine engine() throws Exception {
            return new DmTileEngine(manifest, sha, name -> new java.io.ByteArrayInputStream(files.get(name)));
        }
    }

    // West pack: way 100 = node1-node2, way 101 = node2-node3 (node3 is across the border, kept whole).
    // East pack: way 101 again (complete ways), way 102 = node3-node4, way 103 = node4-node5.
    static Pack west(boolean crossing) throws Exception {
        return new Pack(tiles(new int[]{0, 1, 2}, new int[][]{{0, 1}, {1, 2}}, new long[]{100, 101}), crossing);
    }
    static Pack east(boolean crossing) throws Exception {
        return new Pack(tiles(new int[]{1, 2, 3, 4}, new int[][]{{1, 2}, {2, 3}, {3, 4}}, new long[]{101, 102, 103}), crossing);
    }
    static GeoMath.Point at(int index) { return new GeoMath.Point(LAT / 1e6, LON[index] / 1e6); }

    @Test public void neitherPackAloneCrossesTheBorder() throws Exception {
        try { west(false).engine().route(at(0), at(4)); fail("west pack should not reach node 5"); } catch (java.io.IOException expected) { }
        try { east(false).engine().route(at(0), at(4)); fail("east pack should not start at node 1"); } catch (java.io.IOException expected) { }
    }

    @Test public void joinedPacksRouteAcrossTheBorder() throws Exception {
        DmTileEngine joined = DmTileEngine.join(Arrays.asList(west(false).engine(), east(false).engine()));
        assertTrue(joined.isJoined());
        DmTileEngine.Route r = joined.route(at(0), at(4));
        assertEquals(Arrays.asList(1L, 2L, 3L, 4L, 5L), r.nodeIds);
        assertEquals(Arrays.asList(100L, 101L, 102L, 103L), r.ways);
        assertEquals(4000.0, r.metres, 0.5);
        // Edge ids from both packs started at 1; the search needs them unique.
        assertEquals(new HashSet<>(r.edgeIds).size(), r.edgeIds.size());
        // And the same road backwards.
        assertEquals(Arrays.asList(5L, 4L, 3L, 2L, 1L), joined.route(at(4), at(0)).nodeIds);
    }

    @Test public void borderCellIsMergedNotDuplicated() throws Exception {
        DmTileEngine joined = DmTileEngine.join(Arrays.asList(west(false).engine(), east(false).engine()));
        // Way 101 is in both packs; it must appear once in the display features of the merged border cell.
        List<JSONArray> features = joined.features(new TreeSet<>(Arrays.asList(cell(LON[2]))));
        int count = 0;
        for (JSONArray f : features) if (f.getLong(0) == 101) count++;
        assertEquals(1, count);
    }

    @Test public void joinedCatalogKeepsLowerBoundsAndCoversBothPacks() throws Exception {
        DmTileEngine joined = DmTileEngine.join(Arrays.asList(west(true).engine(), east(true).engine()));
        assertEquals(new TreeSet<>(Arrays.asList(cell(LON[0]), cell(LON[2]), cell(LON[4]))), joined.keys());
        assertEquals(Arrays.asList(1L, 2L, 3L, 4L, 5L), joined.route(at(0), at(4)).nodeIds);
    }

    @Test public void packsThatDisagreeAboutAJunctionAreRefused() throws Exception {
        Map<String, JSONObject> bad = tiles(new int[]{1, 2, 3, 4}, new int[][]{{1, 2}, {2, 3}, {3, 4}}, new long[]{101, 102, 103});
        // Move node 3 by one microdegree inside the east pack.
        JSONArray nodes = bad.get(cell(LON[2])).getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) if (nodes.getJSONArray(i).getLong(0) == IDS[2]) nodes.getJSONArray(i).put(2, LON[2] + 1);
        DmTileEngine joined = DmTileEngine.join(Arrays.asList(west(false).engine(), new Pack(bad, false).engine()));
        try { joined.route(at(0), at(4)); fail("inconsistent packs must not be joined"); }
        catch (java.io.IOException expected) { assertTrue(expected.getMessage(), expected.getMessage().contains("disagree")); }
    }

    @Test public void singlePackEnginesAreNotJoined() throws Exception {
        assertFalse(west(false).engine().isJoined());
        try { DmTileEngine.join(Arrays.asList(west(false).engine())); fail(); } catch (java.io.IOException expected) { }
    }
}
