package com.drivemate.app;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class JunctionFramingTest {
 @Test public void paddedContextIncludesOtherSideAndExit(){
  List<GeoMath.Point> route=Arrays.asList(new GeoMath.Point(53.4,-2.2),new GeoMath.Point(53.401,-2.2),new GeoMath.Point(53.4015,-2.1995),new GeoMath.Point(53.402,-2.199));
  List<GeoMath.Point> box=JunctionFraming.context(route,111,true);assertEquals(4,box.size());
  assertTrue(box.get(0).lon < -2.2);assertTrue(box.get(2).lat>53.402);
  double fitted=JunctionFraming.fitZoom(20,route.get(1),route.get(0),box,691,1372,160,150,35);assertTrue(fitted<20);
  assertTrue(JunctionFraming.context(route,Double.NaN,true).isEmpty());
 }
 @Test public void orientedFitZoomsNoFurtherOutThanCircleFitAndKeepsBoxOnScreen(){
  List<GeoMath.Point> route=Arrays.asList(new GeoMath.Point(53.4,-2.2),new GeoMath.Point(53.401,-2.2),new GeoMath.Point(53.401,-2.198));
  List<GeoMath.Point> box=JunctionFraming.context(route,111,false);
  GeoMath.Point centre=route.get(1);int w=1080,h=2400,top=500,bottom=520,margin=20;
  double circle=JunctionFraming.fitZoom(21,centre,route.get(0),box,w,h,top,bottom,margin);
  double oriented=JunctionFraming.fitZoom(21,centre,route.get(0),box,0,30,w,h,top,bottom,margin);
  assertTrue(oriented>=circle-1e-9);
  assertTrue(oriented<=21);
  // Every corner fits on screen at the oriented zoom (north-up bearing 0, centre at the tilted anchor).
  double mpp=156543.03392*Math.cos(Math.toRadians(centre.lat))/Math.pow(2,oriented);
  double anchor=h*NativeMapProjection.TILTED_ANCHOR;
  for(GeoMath.Point p:box){
   double east=(p.lon-centre.lon)*111320*Math.cos(Math.toRadians(centre.lat)),north=(p.lat-centre.lat)*111320;
   assertTrue(Math.abs(east)/mpp<=w/2.0-margin+1);
   assertTrue(north>0?north/mpp<=anchor-top-margin+1:-north/mpp<=h-bottom-anchor-margin+1);
  }
 }
 @Test public void onlyReportedExitAndDrivingPoi(){assertEquals(0,JunctionFraming.reportedExit(0));assertEquals(3,JunctionFraming.reportedExit(3));assertEquals(0,JunctionFraming.reportedExit(99));assertTrue(JunctionFraming.nonDrivingPoi("poi_shopping"));assertFalse(JunctionFraming.nonDrivingPoi("poi_fuel"));assertFalse(JunctionFraming.nonDrivingPoi("road_labels"));}
}
