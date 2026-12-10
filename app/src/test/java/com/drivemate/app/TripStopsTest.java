package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

/** Multi-stop trips are a queue of single legs (Phase 3.3). */
public class TripStopsTest {
    static TomTomApi.Destination d(String name, double lat, double lon) { return new TomTomApi.Destination(name, "", new GeoMath.Point(lat, lon)); }

    @Test public void stopsComeOutInTheOrderAdded() {
        TripStops t = new TripStops();
        TomTomApi.Destination cur = d("Now", 52.0, -1.0);
        assertEquals(TripStops.Add.ADDED, t.add(cur, d("A", 52.1, -1.0)));
        assertEquals(TripStops.Add.ADDED, t.add(cur, d("B", 52.2, -1.0)));
        assertEquals(2, t.size());
        assertEquals("A", t.peek().title);
        assertEquals("A", t.pop().title);
        assertEquals("B", t.pop().title);
        assertNull(t.pop());
        assertFalse(t.hasNext());
    }

    @Test public void theSamePlaceIsNotAddedTwice() {
        TripStops t = new TripStops();
        TomTomApi.Destination cur = d("Now", 52.0, -1.0);
        assertEquals(TripStops.Add.DUPLICATE, t.add(cur, d("Same as now", 52.00005, -1.0)));
        assertEquals(TripStops.Add.ADDED, t.add(cur, d("A", 52.1, -1.0)));
        assertEquals(TripStops.Add.DUPLICATE, t.add(cur, d("A again", 52.10005, -1.0)));
        assertEquals(TripStops.Add.DUPLICATE, t.add(cur, null));
        assertEquals(1, t.size());
    }

    @Test public void queueIsBounded() {
        TripStops t = new TripStops();
        TomTomApi.Destination cur = d("Now", 52.0, -1.0);
        for (int i = 1; i <= TripStops.MAX_LATER; i++) assertEquals(TripStops.Add.ADDED, t.add(cur, d("S" + i, 52.0 + i * 0.1, -1.0)));
        assertEquals(TripStops.Add.FULL, t.add(cur, d("Extra", 53.0, -1.0)));
        assertEquals(TripStops.MAX_LATER, t.size());
    }

    @Test public void summaryNamesTheRemainingStops() {
        TripStops t = new TripStops();
        assertEquals("", t.summary());
        TomTomApi.Destination cur = d("Now", 52.0, -1.0);
        t.add(cur, d("Shop", 52.1, -1.0));
        assertEquals("1 more stop after this: Shop", t.summary());
        t.add(cur, d("Home", 52.2, -1.0));
        assertEquals("2 more stops after this: Shop, then Home", t.summary());
    }

    @Test public void clearDropsEverythingAndOnlyArrivalContinues() {
        TripStops t = new TripStops();
        t.add(d("Now", 52.0, -1.0), d("A", 52.1, -1.0));
        assertTrue(TripStops.offerContinue(true, t.hasNext()));
        assertFalse(TripStops.offerContinue(false, t.hasNext()));
        t.clear();
        assertFalse(TripStops.offerContinue(true, t.hasNext()));
        assertTrue(t.snapshot().isEmpty());
    }

    @Test public void snapshotIsACopy() {
        TripStops t = new TripStops();
        t.add(d("Now", 52.0, -1.0), d("A", 52.1, -1.0));
        t.snapshot().clear();
        assertEquals(1, t.size());
    }
}
