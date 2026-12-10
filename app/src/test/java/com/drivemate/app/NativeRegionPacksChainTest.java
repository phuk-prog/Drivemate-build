package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Which neighbouring region packs are searched together for a journey (Phase 2.3). Simulation only. */
public class NativeRegionPacksChainTest {
    static final String SRC = "a".repeat(64), OTHER = "b".repeat(64);

    static NativeRegionPacks.Entry pack(String id, double w, double s, double e, double n, String source) throws Exception {
        JSONObject j = new JSONObject().put("id", id).put("tag", "dmregion-test").put("asset", id + ".zip").put("sha256", "c".repeat(64))
            .put("manifestSha256", "d".repeat(64)).put("bytes", 1000).put("parentSourceSha256", source)
            .put("bounds", new JSONArray().put(w + .002).put(s + .002).put(e - .002).put(n - .002));
        return new NativeRegionPacks.Entry(j, source);
    }
    static GeoMath.Point p(double lat, double lon) { return new GeoMath.Point(lat, lon); }
    static List<String> ids(List<NativeRegionPacks.Entry> l) { List<String> o = new ArrayList<>(); for (NativeRegionPacks.Entry e : l) o.add(e.id); return o; }

    // Grid of 0.5 x 0.3 packs: a (west), b (middle), c (east) in a row; d above b; far is separate.
    List<NativeRegionPacks.Entry> grid(String src) throws Exception {
        return Arrays.asList(pack("a", -3.0, 52.0, -2.5, 52.3, SRC), pack("b", -2.5, 52.0, -2.0, 52.3, src),
            pack("c", -2.0, 52.0, -1.5, 52.3, SRC), pack("d", -2.5, 52.3, -2.0, 52.6, SRC), pack("far", 0.0, 52.0, 0.5, 52.3, SRC));
    }

    @Test public void sideBySidePacksAreAdjacentAndCornersAreNot() throws Exception {
        NativeRegionPacks.Entry a = pack("a", -3.0, 52.0, -2.5, 52.3, SRC), b = pack("b", -2.5, 52.0, -2.0, 52.3, SRC);
        NativeRegionPacks.Entry corner = pack("k", -2.5, 52.3, -2.0, 52.6, SRC), diagonal = pack("x", -2.0, 52.3, -1.5, 52.6, SRC);
        assertTrue(NativeRegionPacks.adjacent(a, b));
        assertTrue(NativeRegionPacks.adjacent(b, corner));   // stacked
        assertFalse(NativeRegionPacks.adjacent(a, corner));  // touches at one corner only
        assertFalse(NativeRegionPacks.adjacent(b, diagonal));
        assertFalse(NativeRegionPacks.adjacent(a, pack("far", 0.0, 52.0, 0.5, 52.3, SRC)));
        assertFalse(NativeRegionPacks.adjacent(a, a));
    }

    @Test public void onePackWhenItCoversBothEnds() throws Exception {
        assertEquals(Arrays.asList("b"), ids(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.4), p(52.2, -2.1), 3)));
    }

    @Test public void twoNeighbouringPacksForABorderJourney() throws Exception {
        assertEquals(Arrays.asList("a", "b"), ids(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), p(52.1, -2.2), 3)));
    }

    @Test public void threePacksInARowAndTheLimit() throws Exception {
        assertEquals(Arrays.asList("a", "b", "c"), ids(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), p(52.1, -1.6), 3)));
        assertTrue(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), p(52.1, -1.6), 2).isEmpty());
    }

    @Test public void routeAroundACornerGoesThroughTheLinkingPack() throws Exception {
        assertEquals(Arrays.asList("a", "b", "d"), ids(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), p(52.5, -2.2), 3)));
    }

    @Test public void noChainAcrossAGapOrBetweenDifferentSources() throws Exception {
        assertTrue(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), p(52.1, 0.2), 3).isEmpty());
        // Pack b built from another OSM extract must never be joined to a and c.
        assertTrue(NativeRegionPacks.chain(grid(OTHER), p(52.1, -2.9), p(52.1, -2.2), 3).isEmpty());
        assertTrue(NativeRegionPacks.chain(grid(SRC), p(52.1, -2.9), null, 3).isEmpty());
    }

    @Test public void joinedRegionCoversTheUnionOfItsPacksOnly() throws Exception {
        // Two boxes in an L shape: the empty corner is not covered even though it is inside the bounding box.
        List<double[]> boxes = Arrays.asList(new double[]{-3, 52, -2.5, 52.3}, new double[]{-2.5, 52.3, -2, 52.6});
        DmUnifiedRegion r = new DmUnifiedRegion(DmTileEngineJoinTest.east(false).engine(), SRC, boxes);
        assertTrue(r.covers(p(52.1, -2.8)));
        assertTrue(r.covers(p(52.5, -2.2)));
        assertFalse(r.covers(p(52.5, -2.8)));
        assertArrayEquals(new double[]{-3, 52, -2, 52.6}, r.regionBounds, 1e-9);
    }
}
