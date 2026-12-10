package com.drivemate.app;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
public class MinorServiceRoadTest {
    @Test public void carParkAislesAndDrivewaysDrawThinButStreetsDoNot() throws Exception {
        assertTrue(NativeMapScene.minorService("parking_aisle"));
        assertTrue(NativeMapScene.minorService("driveway"));
        assertFalse(NativeMapScene.minorService("alley"));
        assertFalse(NativeMapScene.minorService(null));
        assertEquals(NativeMapScene.PATH, NativeMapScene.kind(new JSONObject("{\"highway\":\"service\",\"service\":\"parking_aisle\"}"), false));
        // Every service road is drawn thin (a plain service lane drew as a full street across a residential loop,
        // owner screenshots vs OpenStreetMap, 30 Nov 2026). Display only; routing is unaffected.
        assertEquals(NativeMapScene.PATH, NativeMapScene.kind(new JSONObject("{\"highway\":\"service\"}"), false));
        assertEquals(NativeMapScene.PATH, NativeMapScene.roadClass("service"));
        assertEquals(NativeMapScene.LOCAL, NativeMapScene.roadClass("unclassified"));
        assertEquals(NativeMapScene.MAIN, NativeMapScene.roadClass("tertiary"));
        assertEquals(NativeMapScene.MOTORWAY, NativeMapScene.roadClass("trunk_link"));
        assertEquals(NativeMapScene.LOCAL, NativeMapScene.kind(new JSONObject("{\"highway\":\"residential\"}"), false));
    }
}
