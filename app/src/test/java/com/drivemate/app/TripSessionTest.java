package com.drivemate.app;

import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class TripSessionTest {
    @After public void clear() { TripSession.clear(); }

    @Test public void keptTripIsTakenOnce() {
        TomTomApi.Destination d = new TomTomApi.Destination("Home", "1 Road", new GeoMath.Point(53.4, -2.15));
        TomTomApi.Route r = new TomTomApi.Route(java.util.Arrays.asList(new GeoMath.Point(53.4, -2.15), new GeoMath.Point(53.41, -2.15)), java.util.Collections.emptyList(), 1100, 120, 0, java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList());
        TripSession.keep(d, r, 1000);
        assertTrue(TripSession.pending());
        TripSession.Saved s = TripSession.take(2000);
        assertSame(r, s.route);
        assertSame(d, s.destination);
        assertNull(TripSession.take(2000));
    }

    @Test public void oldTripIsNotResumed() {
        TomTomApi.Destination d = new TomTomApi.Destination("Home", "1 Road", new GeoMath.Point(53.4, -2.15));
        TomTomApi.Route r = new TomTomApi.Route(java.util.Arrays.asList(new GeoMath.Point(53.4, -2.15), new GeoMath.Point(53.41, -2.15)), java.util.Collections.emptyList(), 1100, 120, 0, java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList());
        TripSession.keep(d, r, 0);
        assertNull(TripSession.take(TripSession.MAX_AGE_MS + 1));
    }

    @Test public void nothingKeptWithoutARoute() {
        TripSession.keep(null, null, 0);
        assertFalse(TripSession.pending());
    }
}
