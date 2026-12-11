package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.*;
import org.json.JSONObject;
import org.junit.Test;

/** A start or finish inside a pocket cars cannot leave snaps to the nearest road a car can use. */
public class RouteCandidatesTest {
    /** Pocket: nodes 1..15, 2 m apart, one way (10), no link to the rest. Main road: nodes 101-103, 210 m east. */
    static final long[][] NODES = pocketAndMain();
    static final long[][] WAYS = {{10, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}, {11, 101, 102, 103}};

    static long[][] pocketAndMain() {
        List<long[]> n = new ArrayList<>();
        for (int i = 1; i <= 15; i++) n.add(new long[]{i, 0, (i - 1) * 30L});
        n.add(new long[]{101, 0, 3000});
        n.add(new long[]{102, 0, 6000});
        n.add(new long[]{103, 0, 9000});
        return n.toArray(new long[0][]);
    }

    static GeoMath.Point at(long id) {
        for (long[] n : NODES) if (n[0] == id) return RouteDelaysTest.point(n);
        throw new IllegalArgumentException();
    }

    @Test public void startInsideAClosedPocketUsesTheNearestRoadACarCanLeaveBy() throws Exception {
        DmTileEngine.Route r = RouteDelaysTest.engine(NODES, WAYS, new HashMap<>()).route(at(1), at(103));
        assertEquals(101L, (long) r.nodeIds.get(0));
        assertEquals(103L, (long) r.nodeIds.get(r.nodeIds.size() - 1));
        assertTrue(r.metres > 400 && r.metres < 450);
    }

    @Test public void finishInsideAClosedPocketUsesTheNearestRoadACarCanReach() throws Exception {
        // from the far end of the main road to a finish inside the pocket: ends at the main road junction nearest the finish
        DmTileEngine.Route r = RouteDelaysTest.engine(NODES, WAYS, new HashMap<>()).route(at(103), at(1));
        assertEquals(103L, (long) r.nodeIds.get(0));
        assertEquals(101L, (long) r.nodeIds.get(r.nodeIds.size() - 1));
        assertTrue(r.metres > 400 && r.metres < 450);
    }

    @Test public void routeWithinThePocketStillWorks() throws Exception {
        DmTileEngine.Route r = RouteDelaysTest.engine(NODES, WAYS, new HashMap<>()).route(at(1), at(15));
        assertEquals(1L, (long) r.nodeIds.get(0));
        assertEquals(15L, (long) r.nodeIds.get(r.nodeIds.size() - 1));
    }

    @Test(timeout = 5000) public void noRouteStillFailsFast() throws Exception {
        // the pocket (nodes 1-15) and the main road (101-103, 1.4 km away) have no junction within 350 m of each other
        long[][] nodes = NODES.clone();
        for (int i = 15; i < nodes.length; i++) nodes[i] = new long[]{nodes[i][0], 0, 20000 + (nodes[i][2] - 3000)};
        try {
            RouteDelaysTest.engine(nodes, WAYS, new HashMap<>()).route(RouteDelaysTest.point(nodes[0]), RouteDelaysTest.point(nodes[17]));
            fail("no road connects the two");
        } catch (DmTileEngine.CoverageException expected) {
            assertTrue(expected.getMessage().contains("No connected route"));
        }
    }
}
