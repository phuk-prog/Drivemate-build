package com.drivemate.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class RerouteStartAheadTest {
    private final GeoMath.Point p = new GeoMath.Point(53.41, -2.16);

    @Test public void movesAheadByAboutTheCalculationTime() {
        GeoMath.Point a = RerouteStart.ahead(p, 90, 12);            // 27 mph, heading east
        assertEquals(30, GeoMath.distance(p, a), 1.5);
        assertTrue(a.lon > p.lon);
    }

    @Test public void cappedAtFiftyMetres() {
        assertEquals(50, GeoMath.distance(p, RerouteStart.ahead(p, 0, 31)), 1.5);
    }

    @Test public void unchangedWhenSlowOrDirectionUnknown() {
        assertSame(p, RerouteStart.ahead(p, 90, 3));
        assertSame(p, RerouteStart.ahead(p, Double.NaN, 15));
    }
}
