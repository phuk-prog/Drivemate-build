package com.drivemate.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class GlTessellatorTest {
    private static final double O = 0.5, U = 1e-5;   // somewhere in the world, 1e-5 Mercator units ≈ 400 m

    private static NativeMapScene.Shape area(int kind, int[] parts, double... local) {
        double[] xy = new double[local.length];
        for (int i = 0; i < local.length; i++) xy[i] = O + local[i] * U;
        return new NativeMapScene.Shape(1, kind, xy, "", false, false, true, 0, parts);
    }

    private static NativeMapScene.Shape line(int kind, boolean bridge, double... local) {
        double[] xy = new double[local.length];
        for (int i = 0; i < local.length; i++) xy[i] = O + local[i] * U;
        return new NativeMapScene.Shape(2, kind, xy, "Road", bridge, false, false, 0, new int[]{0});
    }

    /** Sum of triangle areas, in squared original units. */
    private static double area(GlTessellator.Mesh m) {
        double total = 0, k = 1 / (m.scale * U);
        short[] a = m.areas;
        for (int i = 0; i < a.length; i += 9) {
            double x1 = a[i] * k, y1 = a[i + 1] * k, x2 = a[i + 3] * k, y2 = a[i + 4] * k, x3 = a[i + 6] * k, y3 = a[i + 7] * k;
            total += Math.abs((x2 - x1) * (y3 - y1) - (x3 - x1) * (y2 - y1)) / 2;
        }
        return total;
    }

    @Test public void squareIsTwoTrianglesWithItsFullArea() {
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(
                area(NativeMapScene.LAND, new int[]{0}, 0, 0, 10, 0, 10, 10, 0, 10, 0, 0)), false);
        assertEquals(6, m.areaCount());
        assertEquals(100, area(m), 0.5);
    }

    @Test public void concaveShapeIsFilledExactly() {
        // L shape: 10x10 square minus the 5x5 top-right corner = 75
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(
                area(NativeMapScene.BUILDING, new int[]{0}, 0, 0, 10, 0, 10, 5, 5, 5, 5, 10, 0, 10)), false);
        assertEquals(75, area(m), 0.5);
        for (int i = 2; i < m.areas.length; i += 3) assertEquals(GlTessellator.AREA_BUILDING, m.areas[i]);
    }

    @Test public void holesStayEmptyWhateverTheRingWinding() {
        // 20x20 outer, 6x6 hole: 400 - 36 = 364; the hole ring is wound the other way (MVT convention)
        double[] ring = {0, 0, 20, 0, 20, 20, 0, 20, 0, 0, 7, 7, 7, 13, 13, 13, 13, 7, 7, 7};
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(
                area(NativeMapScene.WATER, new int[]{0, 10}, ring)), false);
        assertEquals(364, area(m), 1.0);
    }

    @Test public void twoSeparatePolygonsInOneShapeAreBothFilled() {
        double[] two = {0, 0, 4, 0, 4, 4, 0, 4, 10, 10, 13, 10, 13, 13, 10, 13};
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(
                area(NativeMapScene.LAND, new int[]{0, 8}, two)), false);
        assertEquals(16 + 9, area(m), 0.5);
    }

    @Test public void eachRoadSegmentIsOneQuadAndEveryVertexAJoint() {
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(
                line(NativeMapScene.MAIN, false, 0, 0, 10, 0, 10, 10)), false);
        assertEquals(2, m.segmentCount());
        assertEquals(8 * 6, m.lines.length);
        assertEquals(3 * 3, m.joints.length);
        assertEquals(NativeMapScene.MAIN, m.lines[5]);
        assertTrue(m.bytes() > 0);
    }

    @Test public void bridgesGoInTheirOwnMeshAndAreasAreNotRepeated() {
        java.util.List<NativeMapScene.Shape> shapes = Arrays.asList(
                line(NativeMapScene.MOTORWAY, true, 0, 0, 10, 0),
                line(NativeMapScene.LOCAL, false, 0, 5, 10, 5),
                area(NativeMapScene.LAND, new int[]{0}, 0, 0, 10, 0, 10, 10, 0, 10));
        GlTessellator.Mesh ground = GlTessellator.build(shapes, false), bridges = GlTessellator.build(shapes, true);
        assertEquals(1, ground.segmentCount());
        assertEquals(1, bridges.segmentCount());
        assertEquals(0, bridges.areaCount());
        assertEquals(6, ground.areaCount());
    }

    @Test public void tunnelsUseTheirOwnSlot() {
        NativeMapScene.Shape t = new NativeMapScene.Shape(3, NativeMapScene.LOCAL, new double[]{O, O, O + U, O}, "", false, true, false, 0, new int[]{0});
        assertEquals(NativeMapScene.LOCAL + GlTessellator.LINE_TUNNEL, GlTessellator.lineSlot(t));
    }

    @Test public void coordinatesFitInShorts() {
        GlTessellator.Mesh m = GlTessellator.build(Arrays.asList(
                line(NativeMapScene.MAIN, false, 0, 0, 100000, 100000),
                area(NativeMapScene.LAND, new int[]{0}, 0, 0, 1, 0, 1, 1)), false);
        for (short v : m.lines) assertTrue(Math.abs(v) <= 30001);
    }

    @Test public void roadsFirstPassHasRoadsButNoFills() {
        java.util.List<NativeMapScene.Shape> tile = Arrays.asList(
                area(NativeMapScene.LAND, new int[]{0}, 0, 0, 10, 0, 10, 10, 0, 10, 0, 0),
                line(NativeMapScene.MAIN, false, 0, 5, 10, 5));
        GlTessellator.Mesh quick = GlTessellator.build(tile, false, false), full = GlTessellator.build(tile, false, true);
        assertEquals(0, quick.areas.length);
        assertTrue(quick.lineIndex.length > 0);
        assertTrue(!quick.complete && full.complete);
        assertEquals(full.lineIndex.length, quick.lineIndex.length);
    }

    @Test public void largeJaggedAreaKeepsItsAreaAndIsQuick() {
        // A 4,000-point star-shaped outline (many inward-turning corners, like a long woodland edge).
        int n = 4000; double[] pts = new double[2 * n + 2];
        double expected = 0;
        for (int i = 0; i <= n; i++) {
            double t = 2 * Math.PI * (i % n) / n, r = (i % 2 == 0) ? 100 : 92;
            pts[2 * i] = r * Math.cos(t); pts[2 * i + 1] = r * Math.sin(t);
        }
        for (int i = 0; i < n; i++) expected += pts[2 * i] * pts[2 * i + 3] - pts[2 * i + 2] * pts[2 * i + 1];
        expected = Math.abs(expected) / 2;
        long t0 = System.nanoTime();
        GlTessellator.Mesh m = GlTessellator.build(Collections.singletonList(area(NativeMapScene.LAND, new int[]{0}, pts)), false);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(expected, area(m), expected * 0.01);
        assertTrue("took " + ms + " ms", ms < 2000);
    }

    @Test public void recordsWhereMainRoadsAndBuildingsStartForDistantDetail() {
        java.util.List<NativeMapScene.Shape> tile = Arrays.asList(
                line(NativeMapScene.MAIN, false, 0, 1, 10, 1),
                line(NativeMapScene.LOCAL, false, 0, 5, 10, 5),
                area(NativeMapScene.BUILDING, new int[]{0}, 2, 2, 4, 2, 4, 4, 2, 4, 2, 2),
                area(NativeMapScene.LAND, new int[]{0}, 0, 0, 10, 0, 10, 10, 0, 10, 0, 0));
        GlTessellator.Mesh m = GlTessellator.build(tile, false);
        // Local road first, main road after it; land first, building after it.
        assertTrue(m.mainIndexStart > 0 && m.mainIndexStart < m.lineIndex.length);
        assertTrue(m.mainJointStart > 0 && m.mainJointStart < m.joints.length / 3);
        assertEquals(6, m.buildingAreaStart);
    }
    @Test public void parksGetTheGreenSlotAndNameLinesDrawNothing() {
        double[] sq = {0, 0, 1e-4, 0, 1e-4, 1e-4, 0, 1e-4, 0, 0};
        NativeMapScene.Shape park = new NativeMapScene.Shape(1, NativeMapScene.LAND, sq, "", false, false, true);
        park.green = true;
        NativeMapScene.Shape housing = new NativeMapScene.Shape(2, NativeMapScene.LAND, sq.clone(), "", false, false, true);
        assertEquals(GlTessellator.AREA_GREEN, GlTessellator.areaSlot(park));
        assertEquals(GlTessellator.AREA_LAND, GlTessellator.areaSlot(housing));
        NativeMapScene.Shape label = new NativeMapScene.Shape(3, NativeMapScene.STREET_LABEL, new double[]{0, 0, 1e-4, 1e-4}, "Emlyn Grove", false, false, false);
        label.roadKind = NativeMapScene.LOCAL;
        GlTessellator.Mesh m = GlTessellator.build(java.util.Arrays.asList(park, housing, label), false);
        assertEquals(0, m.segmentCount());
        assertEquals(0, m.joints.length);
        // Plain land first, then green, so parks are never hidden under housing polygons.
        assertEquals(GlTessellator.AREA_LAND, m.areas[2]);
        assertEquals(GlTessellator.AREA_GREEN, m.areas[m.areas.length - 1]);
    }

    /**
     * CPU re-creation of GlBaseView.LINE_VS / LINE_FS edge maths for one segment as the tessellator emits it
     * (a+, a-, b+, b- seen from each end; triangles 0-1-2, 0-2-3). The old shader used the raw side flag for the
     * edge distance, which disagrees between ends, so coverage fell to zero along the diagonal: a see-through
     * seam down every road. The canonical ordering keeps the centre fully covered.
     */
    @Test public void roadQuadHasNoSeamDownItsDiagonal() throws Exception {
        float hw = 6;
        double[][] ends = {{0, 0}, {100, 30}};
        for (boolean fixed : new boolean[]{false, true}) {
            double[][] pos = new double[4][]; double[] edge = new double[4];
            int[][] spec = {{0, 1, 1}, {0, 1, -1}, {1, 0, 1}, {1, 0, -1}};
            for (int k = 0; k < 4; k++) {
                double[] self = ends[spec[k][0]], other = ends[spec[k][1]]; int side = spec[k][2];
                double dx = self[0] - other[0], dy = self[1] - other[1], len = Math.hypot(dx, dy); dx /= len; dy /= len;
                double nx = -dy, ny = dx;
                pos[k] = new double[]{self[0] + nx * side * (hw + 1) + dx, self[1] + ny * side * (hw + 1) + dy};
                boolean first = self[0] < other[0] || (self[0] == other[0] && self[1] < other[1]);
                edge[k] = fixed ? (first ? -side : side) : side;
            }
            // Midpoint of the shared diagonal (vertices 0 and 2) lies on the road's centre line.
            double v = (edge[0] + edge[2]) / 2;
            double alpha = Math.max(0, Math.min(1, hw + .5 - Math.abs(v) * (hw + 1)));
            if (fixed) assertEquals("centre covered", 1, alpha, 1e-9); else assertEquals("old seam", 0, alpha, 1e-9);
            double mx = (pos[0][0] + pos[2][0]) / 2, my = (pos[0][1] + pos[2][1]) / 2;
            assertEquals(0, Math.abs((mx - 50) * 30 - (my - 15) * 100) / Math.hypot(100, 30), 1.5);
        }
        String code = GlShaders.LINE_VS;   // shader sources live in GlShaders
        assertTrue("shader uses canonical end order", code.contains("v_edge=first?-sk.x:sk.x"));
        assertFalse("square end extension (spikes at bends) is gone", code.contains("sa+=(n*sk.x+d)*(hw+1.0)"));
    }
}
