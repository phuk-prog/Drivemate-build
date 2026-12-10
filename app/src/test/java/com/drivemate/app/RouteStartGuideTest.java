package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class RouteStartGuideTest {
    @Test public void compassPoints() {
        assertEquals("north", RouteStartGuide.compass(0));
        assertEquals("north-east", RouteStartGuide.compass(44));
        assertEquals("east", RouteStartGuide.compass(91));
        assertEquals("north", RouteStartGuide.compass(359));
        assertEquals("south-west", RouteStartGuide.compass(-135));
        assertEquals("", RouteStartGuide.compass(Double.NaN));
    }

    @Test public void saysWhichWayAndHowFarToTheStart() {
        GeoMath.Point car = new GeoMath.Point(53.4100, -2.1600);
        GeoMath.Point start = new GeoMath.Point(53.4110, -2.1585);   // about 150 m north-east
        String line = RouteStartGuide.line(car, start, "Hollywood Way", false);
        assertTrue(line, line.startsWith("Head north-east to Hollywood Way · "));
        assertEquals("Start on Hollywood Way", RouteStartGuide.line(car, car, "Hollywood Way", false));
        assertTrue(RouteStartGuide.line(car, start, "", false).startsWith("Head north-east to the route · "));
    }

    @Test public void startRoadIsTheFirstNamedRoad() {
        List<TomTomApi.Instruction> ins = Arrays.asList(
                new TomTomApi.Instruction(0, "Depart", "DEPART", "", 0, 0, "", ""),
                new TomTomApi.Instruction(80, "Turn left", "TURN_LEFT", "", 0, -90, "Hollywood Way", ""));
        assertEquals("Hollywood Way", RouteStartGuide.startRoad(ins));
        assertEquals("", RouteStartGuide.startRoad(null));
    }

    @Test public void framesCarStartAndFirstStretch() {
        GeoMath.Point car = new GeoMath.Point(53.4100, -2.1600);
        List<GeoMath.Point> route = Arrays.asList(new GeoMath.Point(53.4110, -2.1585), new GeoMath.Point(53.4115, -2.1580),
                new GeoMath.Point(53.4130, -2.1570), new GeoMath.Point(53.4200, -2.1500));
        List<GeoMath.Point> f = RouteStartGuide.frame(car, route);
        assertSame(car, f.get(0));
        assertSame(route.get(0), f.get(1));
        assertTrue(f.size() < route.size() + 1);   // stops after about 150 m of route
    }
}
