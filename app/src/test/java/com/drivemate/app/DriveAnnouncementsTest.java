package com.drivemate.app;

import static org.junit.Assert.*;
import org.junit.Test;

public class DriveAnnouncementsTest {
    private static RoadGuidanceSnapshot roads(SpeedChangeAwareness.Change c, RouteRoadsideAwareness.Event e, RouteIntelligence.TrafficSection t) {
        return new RoadGuidanceSnapshot(true, null, new RouteIntelligence.SpeedSection(0, 900, 48), c, e, null, t);
    }

    @Test public void speedChangeSaidOnceAndNotNearATurn() {
        SpeedChangeAwareness state = new SpeedChangeAwareness();
        RoadGuidanceSnapshot r = roads(new SpeedChangeAwareness.Change(900, 64), null, null);
        assertNull(DriveAnnouncements.speedChange(r, 450, 40, false, state));          // turn first
        String said = DriveAnnouncements.speedChange(r, 450, 2000, false, state);
        assertNotNull(said);
        assertTrue(said, said.startsWith("Speed limit increases to 40 in "));
        assertNull(DriveAnnouncements.speedChange(r, 460, 2000, false, state));        // only once
    }

    @Test public void roadsideWarnsForCamerasNotPlainLights() {
        RouteRoadsideAwareness state = new RouteRoadsideAwareness();
        RoadGuidanceSnapshot camera = roads(null, new RouteRoadsideAwareness.Event(1, 300, "Mapped speed camera"), null);
        assertNotNull(DriveAnnouncements.roadside(camera, 100, 1000, 10f, false, state));
        assertNull(DriveAnnouncements.roadside(camera, 110, 1000, 10f, false, state));  // once
        RoadGuidanceSnapshot lights = roads(null, new RouteRoadsideAwareness.Event(2, 300, RouteRoadsideAwareness.TRAFFIC_LIGHTS), null);
        assertNull(DriveAnnouncements.roadside(lights, 100, 1000, 10f, false, state));
        RoadGuidanceSnapshot parked = roads(null, new RouteRoadsideAwareness.Event(3, 300, "Mapped speed camera"), null);
        assertNull(DriveAnnouncements.roadside(parked, 100, 1000, 0f, false, state));   // not while stopped
    }

    @Test public void allCrossingTypesAreShownButNeverSpoken() {
        RouteRoadsideAwareness state = new RouteRoadsideAwareness();
        RoadGuidanceSnapshot puffin = roads(null, new RouteRoadsideAwareness.Event(4, 300, "Mapped puffin crossing"), null);
        assertNull(DriveAnnouncements.roadside(puffin, 100, 1000, 10f, false, state));
        RoadGuidanceSnapshot toucan = roads(null, new RouteRoadsideAwareness.Event(5, 300, "Mapped toucan crossing"), null);
        assertNull(DriveAnnouncements.roadside(toucan, 100, 1000, 10f, false, state));
        assertTrue(RouteRoadsideAwareness.warns("Mapped puffin crossing"));   // still shown in the banner
        assertTrue(RouteRoadsideAwareness.warns("Mapped toucan crossing"));
        assertFalse(RouteRoadsideAwareness.speaks("Mapped puffin crossing"));
        assertFalse(RouteRoadsideAwareness.speaks("Mapped toucan crossing"));
        assertFalse(RouteRoadsideAwareness.speaks("Mapped zebra crossing"));
        assertFalse(RouteRoadsideAwareness.speaks("Mapped pelican crossing"));
        assertFalse(RouteRoadsideAwareness.speaks("Mapped crossing"));
        assertTrue(RouteRoadsideAwareness.speaks("Mapped speed camera"));
        assertTrue(RouteRoadsideAwareness.speaks("Mapped traffic calming"));
    }

    @Test public void trafficWithinRangeAndSpeedCheckRateLimited() {
        NavigationSpeechState state = new NavigationSpeechState();
        RoadGuidanceSnapshot jam = roads(null, null, new RouteIntelligence.TrafficSection(400, 900, 120, "ROADWORKS"));
        assertNotNull(DriveAnnouncements.traffic(jam, 0, 2000, 1000, state));         // 400 m: inside 450, said
        assertNull(DriveAnnouncements.traffic(jam, 0, 2000, 2000, state));            // then quiet
        assertNull(DriveAnnouncements.traffic(jam, 0, 200, 1000, new NavigationSpeechState()));   // turn first
        assertNotNull(DriveAnnouncements.speedCheck(true, 1000, 5000, new NavigationSpeechState()));
        assertNull(DriveAnnouncements.speedCheck(true, 100, 5000, new NavigationSpeechState()));
        assertNull(DriveAnnouncements.speedCheck(false, 1000, 5000, new NavigationSpeechState()));
    }

    @Test public void freeDrivingGetsTheSameSingleHeadsUp() {
        String said = DriveAnnouncements.freeDriveChange(48, 64, 400, 7, 0, false);
        assertNotNull(said);
        assertTrue(said, said.startsWith("Speed limit increases to 40 in "));
        assertNull(DriveAnnouncements.freeDriveChange(48, 64, 400, 7, 7, false));   // already said for this point
        assertNull(DriveAnnouncements.freeDriveChange(48, 64, 700, 8, 0, false));   // further than 500 yd
    }
}
