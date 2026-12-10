package com.drivemate.app;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Tiles parse only their junction graph on load; geometry, places and roadside records parse on first use (Phase 2.4). */
public class DmTileLazyParseTest {
    static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static String slice(byte[] t, int[] r) { return new String(t, r[0], r[1] - r[0], StandardCharsets.UTF_8); }

    @Test public void splitsTopLevelValuesWithoutBuildingObjects() {
        byte[] t = b(" {\"a\" : [1,[2,3],{\"x\":\"]}\"}] ,\"b\":\"q\\\"},\" , \"c\":{\"d\":[ ]},\"e\":12}");
        Map<String, int[]> m = DmTileEngine.splitTop(t);
        assertNotNull(m);
        assertEquals("[1,[2,3],{\"x\":\"]}\"}]", slice(t, m.get("a")));
        assertEquals("\"q\\\"},\"", slice(t, m.get("b")));
        assertEquals("{\"d\":[ ]}", slice(t, m.get("c")));
        assertEquals("12", slice(t, m.get("e")));
    }

    @Test public void splitsMultibyteTextByByteRange() {
        byte[] t = b("{\"p\":[\"Café ☕ 道\"],\"n\":[]}");
        assertEquals("[\"Café ☕ 道\"]", slice(t, DmTileEngine.splitTop(t).get("p")));
    }

    @Test public void malformedOrNonObjectTextFallsBack() {
        assertNull(DmTileEngine.splitTop(b("[1,2]")));
        assertNull(DmTileEngine.splitTop(b("{\"a\":[1,2")));
        assertNull(DmTileEngine.splitTop(b("{\"a\\n\":1}")));
        assertNull(DmTileEngine.splitTop(b("{\"a\":\"unterminated}")));
    }

    static String tile(int roadside) {
        StringBuilder r = new StringBuilder("[");
        for (int i = 0; i < roadside; i++) r.append(i == 0 ? "" : ",").append("[").append(i).append(",1,2,{}]");
        r.append("]");
        // 51.0, 0.0 is cell 1020_0.
        return "{\"enforcement\":[],\"features\":[[7,{\"highway\":\"primary\"},[[51000000,0]],[1]]],"
            + "\"nodes\":[[1,51000000,0,[],[]]],\"places\":[[\"Town\",51000000,0,\"town\"]],\"roadside_nodes\":" + r + "}";
    }

    @Test public void sectionsParseOnFirstUseAndMatchAFullParse() throws Exception {
        DmTileEngine.Tile lazy = DmTileEngine.Tile.fromText(b(tile(3)), "1020_0");
        DmTileEngine.Tile full = new DmTileEngine.Tile(new JSONObject(tile(3)), "1020_0");
        assertEquals(1, lazy.nodes.size());
        assertEquals(full.features().toString(), lazy.features().toString());
        assertEquals(full.places().toString(), lazy.places().toString());
        assertEquals(full.roadsideNodes().toString(), lazy.roadsideNodes().toString());
        assertEquals("primary", lazy.roadTags(7).getString("highway"));
        assertSame(lazy.features(), lazy.features());
    }

    @Test public void roadsideBudgetIsStillEnforcedWhenTheSectionIsRead() throws Exception {
        DmTileEngine.Tile lazy = DmTileEngine.Tile.fromText(b(tile(6001)), "1020_0");
        assertEquals(1, lazy.nodes.size()); // routing is unaffected
        try { lazy.roadsideNodes(); fail("over budget"); } catch (org.json.JSONException expected) { }
    }

    @Test public void aNodeOutsideItsCellIsStillRefused() throws Exception {
        try { DmTileEngine.Tile.fromText(b(tile(0)), "1021_0"); fail("wrong cell"); } catch (java.io.IOException expected) { }
    }
}
