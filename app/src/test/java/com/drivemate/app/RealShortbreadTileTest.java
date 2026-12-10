package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.*;
import org.junit.Test;

/**
 * A real tile from the phone's UK display map (Shortbread). Until 30 Nov 2026 the decoder dropped
 * "street_labels", the only layer with road names in this schema, so the browse map had no street names.
 */
public class RealShortbreadTileTest {
    private static List<NativeMapScene.Shape> tile() throws Exception {
        try (InputStream in = RealShortbreadTileTest.class.getResourceAsStream("/shortbread-wells-14-8071-5469.mvt")) {
            assertNotNull("fixture", in);
            ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return NativeMvtDecoder.decode(b.toByteArray(), 14, 8071, 5469);
        }
    }

    @Test public void streetNamesOnewayGreenAndThinServiceLanesComeThrough() throws Exception {
        List<NativeMapScene.Shape> shapes = tile();
        Set<String> names = new TreeSet<>();
        int nameLines = 0, oneway = 0, green = 0, path = 0, local = 0, namedRoads = 0;
        for (NativeMapScene.Shape s : shapes) {
            if (s.kind == NativeMapScene.STREET_LABEL) {
                nameLines++; names.add(s.name);
                assertTrue("name line has a road class", s.roadKind >= NativeMapScene.PATH && s.roadKind <= NativeMapScene.MOTORWAY);
            }
            if (s.kind >= NativeMapScene.PATH && s.kind <= NativeMapScene.MOTORWAY && !s.name.isEmpty()) namedRoads++;
            if (s.oneway != 0) oneway++;
            if (s.green) green++;
            if (s.kind == NativeMapScene.PATH) path++;
            if (s.kind == NativeMapScene.LOCAL) local++;
        }
        assertEquals("Shortbread roads themselves carry no names", 0, namedRoads);
        assertTrue("name lines " + nameLines, nameLines > 100);
        assertTrue(names.toString(), names.containsAll(Arrays.asList("High Street", "Market Place", "Broad Street")));
        assertTrue("one-way roads " + oneway, oneway > 10);
        assertTrue("green areas " + green, green > 10);
        assertTrue("paths and service lanes outnumber streets", path > local);
    }

    @Test public void nameLinesAddNoRoadGeometry() throws Exception {
        List<NativeMapScene.Shape> all = tile(), roads = new ArrayList<>();
        for (NativeMapScene.Shape s : all) if (s.kind != NativeMapScene.STREET_LABEL) roads.add(s);
        GlTessellator.Mesh a = GlTessellator.build(all, false), b = GlTessellator.build(roads, false);
        assertEquals(b.segmentCount(), a.segmentCount());
        assertEquals(b.joints.length, a.joints.length);
        assertTrue(a.segmentCount() > 1000);
        int greenVerts = 0;
        for (int i = 2; i < a.areas.length; i += 3) if (a.areas[i] == GlTessellator.AREA_GREEN) greenVerts++;
        assertTrue("green fills tessellated", greenVerts > 0);
    }
}
