package com.drivemate.app;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

public class MapLayersTest {
    @Test public void labelDensityByZoom() {
        assertTrue(MapLayers.labelVisible(NativeMapScene.LABEL, 10));
        assertFalse(MapLayers.labelVisible(NativeMapScene.MAIN, 12.5));
        assertTrue(MapLayers.labelVisible(NativeMapScene.MAIN, 13));
        assertFalse(MapLayers.labelVisible(NativeMapScene.LOCAL, 14.5));
        assertTrue(MapLayers.labelVisible(NativeMapScene.LOCAL, 15));
        assertFalse(MapLayers.labelVisible(NativeMapScene.BUILDING, 18));
    }

    @Test public void repeatedNamesAreDropped() {
        List<float[]> shown = new ArrayList<>();
        shown.add(new float[]{100, 100});
        assertTrue(MapLayers.repeatsNearby(200, 150, shown));
        assertFalse(MapLayers.repeatsNearby(600, 100, shown));
        assertFalse(MapLayers.repeatsNearby(200, 150, null));
    }

    @Test public void speedSignsAreNotStacked() {
        // At the car: the cluster shows it.
        assertFalse(MapLayers.showLimitMarker(32, -1, 10, Double.NaN, 0));
        // Same limit as before: no sign.
        assertFalse(MapLayers.showLimitMarker(32, 32, 200, Double.NaN, 0));
        assertTrue(MapLayers.showLimitMarker(48, 32, 200, Double.NaN, 0));
        // Two changes 20 m apart: only the first.
        assertFalse(MapLayers.showLimitMarker(64, 48, 220, 200, 0));
        assertTrue(MapLayers.showLimitMarker(64, 48, 300, 200, 0));
    }

    @Test public void baseReloadShrinksWithZoom() {
        assertTrue(MapLayers.baseReloadMetres(13) > MapLayers.baseReloadMetres(17));
        assertEquals(100, MapLayers.baseReloadMetres(20), 1e-9);
    }

    @Test public void sourceZoomFollowsScreenDensity() {
        // 2.625x phone at "zoom 14.7": zoom-13 tiles, never the sparse zoom-12 fallback of the old 16-tile cap.
        assertEquals(13, MapLayers.sourceZoom(14.7, 2.625));
        assertEquals(14, MapLayers.sourceZoom(17, 2.625));   // capped: tiles drawn enlarged beyond 14
        assertEquals(14, MapLayers.sourceZoom(14.5, 1));
        assertEquals(2, MapLayers.sourceZoom(1, 3));
        assertEquals(14, MapLayers.sourceZoom(14.7, Double.NaN));
        assertTrue(MapLayers.BROWSE_OVERLAY);   // 2.3.11: exact roads replace tile roads at street zoom
    }

    @Test public void roadsThinOutAtOverviewZoomAndKeepClassOrder() {
        float far = MapLayers.roadWidth(NativeMapScene.MOTORWAY, 11), near = MapLayers.roadWidth(NativeMapScene.MOTORWAY, 16);
        org.junit.Assert.assertTrue(far < near);
        for (double z = 8; z <= 20; z += .5) {
            org.junit.Assert.assertTrue(MapLayers.roadWidth(NativeMapScene.MOTORWAY, z) >= MapLayers.roadWidth(NativeMapScene.MAIN, z));
            org.junit.Assert.assertTrue(MapLayers.roadWidth(NativeMapScene.MAIN, z) >= MapLayers.roadWidth(NativeMapScene.LOCAL, z));
            org.junit.Assert.assertTrue(MapLayers.roadWidth(NativeMapScene.PATH, z) >= 0);
        }
    }

    @Test public void casingsOnlyWhereRoadsAreWideEnough() {
        org.junit.Assert.assertFalse(MapLayers.casing(NativeMapScene.LOCAL, 12));
        org.junit.Assert.assertFalse(MapLayers.casing(NativeMapScene.MAIN, 12));
        org.junit.Assert.assertTrue(MapLayers.casing(NativeMapScene.MAIN, 14));
        org.junit.Assert.assertTrue(MapLayers.casing(NativeMapScene.LOCAL, 15));
    }

    @Test public void overviewHidesMinorRoadsAndBuildings(){
        assertEquals(0f,MapLayers.roadWidth(NativeMapScene.LOCAL,12),0f);
        assertEquals(0f,MapLayers.roadWidth(NativeMapScene.PATH,15),0f);
        assertTrue(MapLayers.roadWidth(NativeMapScene.LOCAL,13)>0);
        assertTrue(MapLayers.roadWidth(NativeMapScene.PATH,17)>0);
        assertEquals(0f,MapLayers.buildingDetail(14),0f);
        assertEquals(1f,MapLayers.buildingDetail(16),0f);
        assertTrue(MapLayers.labelBudget(10)<MapLayers.labelBudget(17));
        assertEquals(14,MapLayers.visualZoom(15,2),1e-9);
        assertFalse(MapLayers.mapSpeedMarkers(13));
        assertFalse(MapLayers.markerClear(0,0,20,20,1));
        assertTrue(MapLayers.markerClear(0,0,60,60,1));
    }
    @Test public void mapLoadsAreThrottledButFrequentWhileDragging() {
        org.junit.Assert.assertTrue(MapLayers.BASE_MIN_INTERVAL_MS <= 500);
        org.junit.Assert.assertTrue(MapLayers.DRAG_LOAD_INTERVAL_MS >= MapLayers.BASE_MIN_INTERVAL_MS);
    }
    /** PR #114 + #117 reconciled: one display-only policy at density-corrected zoom for GPU and Canvas. */
    @Test public void overviewRoadHierarchyFadesMinorRoadsWithoutHidingMajorRoads(){
        // Local streets fade in over visual zoom 12.5-14, paths over 15-16.5 (smoothstep, no hard pop).
        assertEquals(0f,MapLayers.roadDetail(NativeMapScene.LOCAL,12.5),0f);
        assertEquals(.5f,MapLayers.roadDetail(NativeMapScene.LOCAL,13.25),1e-6f);
        assertEquals(1f,MapLayers.roadDetail(NativeMapScene.LOCAL,14),0f);
        assertEquals(0f,MapLayers.roadDetail(NativeMapScene.PATH,15),0f);
        assertEquals(.5f,MapLayers.roadDetail(NativeMapScene.PATH,15.75),1e-6f);
        assertEquals(1f,MapLayers.roadDetail(NativeMapScene.PATH,16.5),0f);
        // Main roads and motorways are never hidden, at any scale (PR #117 rule).
        for(double z:new double[]{2,5,8,12,16,21}){
            assertEquals(1f,MapLayers.roadDetail(NativeMapScene.MAIN,z),0f);
            assertEquals(1f,MapLayers.roadDetail(NativeMapScene.MOTORWAY,z),0f);
            assertTrue(MapLayers.roadWidth(NativeMapScene.MAIN,z)>0);
            assertTrue(MapLayers.roadWidth(NativeMapScene.MOTORWAY,z)>0);
        }
        // Non-road kinds get no road width.
        assertEquals(0f,MapLayers.roadDetail(NativeMapScene.WATER,16),0f);
        // Monotonic: zooming in never hides a road class that was shown.
        for(int kind=NativeMapScene.PATH;kind<=NativeMapScene.MOTORWAY;kind++)
            for(double z=2;z<21;z+=.25)assertTrue(MapLayers.roadDetail(kind,z+.25)>=MapLayers.roadDetail(kind,z));
    }
    /** Driving views keep turn arrows and speed signs on a dense phone (raw zoom is in physical pixels). */
    @Test public void drivingZoomsKeepManoeuvreDetailOnDensePhones(){
        double cruise=MapLayers.visualZoom(17.6,2.75), turn=MapLayers.visualZoom(19,2.75);
        assertTrue(MapLayers.mapTurnArrows(cruise)&&MapLayers.mapSpeedMarkers(cruise));
        assertTrue(MapLayers.mapTurnArrows(turn));
        assertEquals(1f,MapLayers.roadDetail(NativeMapScene.LOCAL,cruise),0f);
    }
    /** Uncased roads (overview zooms) must stand out from the land by brightness alone. */
    @Test public void uncasedRoadsContrastWithLand(){
        double land=MapLayers.luma(MapLayers.DAY_LAND);
        assertTrue(land-MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.MAIN,false,false))>=30);
        assertTrue(land-MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.MOTORWAY,false,false))>=30);
        assertTrue(land-MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.MOTORWAY,true,false))>=30);
        assertTrue(land-MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.LOCAL,false,false))>=20);
        // Hierarchy kept: uncased main roads darker (more prominent) than uncased local streets.
        assertTrue(MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.MAIN,false,false))
                <MapLayers.luma(MapLayers.dayRoadFill(NativeMapScene.LOCAL,false,false)));
    }

    @Test public void roadsReachRealWidthCloseIn() {
        assertEquals(2.2f, MapLayers.realWidthCap(14), 1e-6f);
        assertEquals(2.2f, MapLayers.realWidthCap(15), 1e-6f);   // town zooms: capped (Kendal)
        assertTrue(MapLayers.realWidthCap(16) > 2.2f && MapLayers.realWidthCap(16) < 8f);
        assertEquals(8f, MapLayers.realWidthCap(17.5), 1e-6f);   // street zoom: real width
    }
}
