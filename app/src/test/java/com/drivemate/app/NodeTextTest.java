package com.drivemate.app;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.junit.Test;

/** The direct node reader must give exactly what org.json gives, and decline anything it does not recognise. */
public class NodeTextTest {
    static final String KEY = "1020_-1";

    static List<DmTileEngine.Node> fast(String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        return NodeText.parse(b, 0, b.length, KEY);
    }

    static void assertMatches(String text) throws Exception {
        List<DmTileEngine.Node> f = fast(text);
        assertNotNull(text, f);
        JSONArray j = new JSONArray(text);
        assertEquals(j.length(), f.size());
        for (int i = 0; i < j.length(); i++) {
            DmTileEngine.Node a = new DmTileEngine.Node(j.getJSONArray(i), KEY), b = f.get(i);
            a.parse(); b.parse();
            assertEquals(a.id, b.id);
            assertEquals(a.point.lat, b.point.lat, 0); assertEquals(a.point.lon, b.point.lon, 0);
            assertArrayEquals(a.eId, b.eId); assertArrayEquals(a.eDst, b.eDst); assertArrayEquals(a.eWay, b.eWay);
            assertArrayEquals(a.eCell, b.eCell); assertArrayEquals(a.eLen, b.eLen, 0); assertArrayEquals(a.eSec, b.eSec, 0);
            assertTrue(Arrays.deepEquals(a.nRules, b.nRules));
        }
    }

    @Test public void matchesOrgJsonOnCompiledShape() throws Exception {
        assertMatches("[[1,51000000,-50000,[[10,2,\"1020_-1\",900,12345,6789],[11,3,\"1020_-2\",901,500,40]],[[900,901,1],[5,6,2]]],"
            + "[2,51010000,-49000,[],[]],[3,51020000,-48000,[[12,1,\"1020_-1\",900,1,1]],[]]]");
    }

    @Test public void toleratesWhitespaceAndManyEdges() throws Exception {
        StringBuilder e = new StringBuilder();
        for (int i = 0; i < 40; i++) e.append(i == 0 ? "" : " , ").append("[").append(i + 1).append(", 7 ,\"1020_-").append(i % 3).append("\", 5, 10 , 20 ]");
        assertMatches(" [ [ 9 , 51000000 , -50000 , [ " + e + " ] , [ ] ] ] ");
    }

    @Test public void emptyArray() throws Exception {
        assertEquals(0, fast("[]").size());
    }

    @Test public void declinesWhatItDoesNotRecognise() {
        assertNull(fast("[[1,51000000.5,-50000,[],[]]]"));                       // decimal coordinate
        assertNull(fast("[[1,51000000,-50000,[[10,2,\"1020_\\u002d1\",9,1,1]],[]]]")); // escaped text
        assertNull(fast("[[1,51000000,-50000,[[10,2,\"1020_-1\",9,1e3,1]],[]]]"));   // exponent
        assertNull(fast("[[1,51000000,-50000,[[10,2,\"1020_-1\",9,1,1]],[]]"));      // truncated
        assertNull(fast("[[1,51000000,-50000,[],[]]] trailing"));
        assertNull(fast("{\"a\":1}"));
        assertNull(fast("[[1,99999999999,-50000,[],[]]]"));                       // coordinate outside int range
    }

    @Test public void sameCellTextIsSharedNotRepeated() throws Exception {
        List<DmTileEngine.Node> f = fast("[[1,51000000,-50000,[[1,2,\"1020_-1\",9,1,1],[2,3,\"1020_-1\",9,1,1]],[]]]");
        assertNotNull(f);
        f.get(0).parse();
        assertSame(f.get(0).eCell[0], f.get(0).eCell[1]);
    }
}
