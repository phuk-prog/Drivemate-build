package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class OnlineRouteOnLocalRoadsTest {
    private static List<GeoMath.Point> line(double lat0, double lon0, double lat1, double lon1, double offsetLat) {
        List<GeoMath.Point> p = new ArrayList<>();
        for (int i = 0; i <= 20; i++) p.add(new GeoMath.Point(lat0 + (lat1 - lat0) * i / 20 + offsetLat, lon0 + (lon1 - lon0) * i / 20));
        return p;
    }
    private static TomTomApi.Route route(List<GeoMath.Point> p, int seconds, int delay, String provider,
                                         List<RouteIntelligence.TrafficSection> traffic) {
        return new TomTomApi.Route(p, Collections.emptyList(), GeoMath.length(p), seconds, delay,
                Collections.emptyList(), Collections.emptyList(), traffic, provider);
    }

    @Test public void sameRoadsAFewMetresApartUseTheLocalLineWithOnlineTiming() {
        TomTomApi.Route local = route(line(53.40, -2.16, 53.42, -2.16, 0), 400, 0, "DriveMate", Collections.emptyList());
        // Online provider's map: the same road drawn about 30 m to the north.
        TomTomApi.Route online = route(line(53.40, -2.16, 53.42, -2.16, 0.00027), 520, 120, "TomTom",
                Collections.singletonList(new RouteIntelligence.TrafficSection(500, 900, 120, "JAM")));
        TomTomApi.Route chosen = OnlineRouteOnLocalRoads.choose(online, local);
        assertNotSame(online, chosen);
        assertEquals(local.points, chosen.points);
        assertEquals(520, chosen.timeSeconds);
        assertEquals(120, chosen.trafficDelaySeconds);
        assertTrue(chosen.live());
        assertEquals(1, chosen.trafficSections.size());
        assertEquals(500, chosen.trafficSections.get(0).start, 40);
    }

    @Test public void differentRoadsKeepTheOnlineRoute() {
        TomTomApi.Route local = route(line(53.40, -2.16, 53.42, -2.16, 0), 400, 0, "DriveMate", Collections.emptyList());
        TomTomApi.Route online = route(line(53.40, -2.15, 53.42, -2.15, 0), 520, 0, "TomTom", Collections.emptyList());   // ~660 m east
        assertSame(online, OnlineRouteOnLocalRoads.choose(online, local));
    }

    @Test public void noLocalRouteKeepsOnlineAndNoOnlineUsesLocal() {
        TomTomApi.Route online = route(line(53.40, -2.16, 53.42, -2.16, 0), 520, 0, "TomTom", Collections.emptyList());
        assertSame(online, OnlineRouteOnLocalRoads.choose(online, null));
        assertSame(online, OnlineRouteOnLocalRoads.choose(null, online));
    }
}
