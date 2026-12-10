package com.drivemate.app;

import static org.junit.Assert.*;
import java.util.Arrays;
import org.junit.Test;

public class PublicNavigationTest {
    @Test public void rememberedPlaceCanOpenTheMapButCannotStartNavigation() {
        long now = 1_000_000_000L;
        long aged = now - MapStartupPolicy.MAX_NAVIGATION_FIX_MS - 1;
        assertTrue(MapStartupPolicy.initial(51.21, -2.65, aged, now).remembered);
        assertFalse(MapStartupPolicy.freshForRouting(51.21, -2.65, aged, now, 8f));
        assertFalse(MapStartupPolicy.freshForRouting(51.21, -2.65, now + 1, now, 8f));
        assertTrue(MapStartupPolicy.freshForRouting(51.21, -2.65, now - 100, now, 8f));
    }

    @Test public void insufficientAccuracyCannotStartNavigation() {
        assertFalse(MapStartupPolicy.freshForRouting(51.21, -2.65, 1000, 1100,
                MapStartupPolicy.MAX_NAVIGATION_ACCURACY_METRES + 1));
        assertFalse(MapStartupPolicy.freshForRouting(51.21, -2.65, 1000, 1100, Float.NaN));
    }

    @Test public void shortestProjectionCanFallBetweenRouteVertices() {
        GeoMath.Point start = new GeoMath.Point(51.21, -2.65);
        GeoMath.Point end = new GeoMath.Point(51.22, -2.65);
        GeoMath.Progress progress = GeoMath.project(Arrays.asList(start, end),
                new GeoMath.Point(51.215, -2.65));
        assertEquals(0, progress.offRouteMetres, 0.01);
        assertEquals(progress.totalMetres / 2, progress.alongMetres, 0.01);
    }

    @Test public void turnCardsUseConsistentUkAndMetricUnits() {
        assertEquals("now", NavigationUnits.turnDistance(14, false));
        assertEquals("½ mi", NavigationUnits.turnDistance(804.672, false));
        assertEquals("1.2 km", NavigationUnits.turnDistance(1200, true));
        assertEquals("1 kilometre", NavigationUnits.spokenDistance(1000, true));
    }
}
