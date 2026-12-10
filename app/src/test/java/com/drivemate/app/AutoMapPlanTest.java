package com.drivemate.app;
import static org.junit.Assert.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.Test;
public class AutoMapPlanTest {
    private static final String SRC="a".repeat(64);
    private static NativeRegionPacks.Entry e(String id,double w,double s,double ea,double n,int bytes)throws Exception{
        JSONObject j=new JSONObject().put("id",id).put("tag","dmregion-t").put("asset",id+".zip").put("sha256","b".repeat(64))
            .put("manifestSha256","c".repeat(64)).put("bytes",bytes).put("parentSourceSha256",SRC)
            .put("bounds",new org.json.JSONArray().put(w).put(s).put(ea).put(n));
        return new NativeRegionPacks.Entry(j,SRC);
    }
    // Three side-by-side areas of 0.25 x 0.15 degrees in Leicestershire latitudes.
    private List<NativeRegionPacks.Entry> grid()throws Exception{
        return Arrays.asList(e("w",-1.50,52.55,-1.25,52.70,5_000_000),e("m",-1.25,52.55,-1.00,52.70,13_000_000),e("e",-1.00,52.55,-0.75,52.70,6_000_000),e("far",-5.0,50.0,-4.75,50.15,5_000_000));
    }
    @Test public void homeAreaFirstThenNeighboursNearestFirst()throws Exception{
        List<NativeRegionPacks.Entry> r=AutoMapPlan.wanted(grid(),new HashSet<>(),new GeoMath.Point(52.63,-1.20));
        assertEquals(Arrays.asList("m","w","e"),ids(r));
    }
    @Test public void installedAreasAreSkipped()throws Exception{
        Set<String> have=new HashSet<>(Arrays.asList("m"));
        assertEquals(Arrays.asList("e","w"),ids(AutoMapPlan.wanted(grid(),have,new GeoMath.Point(52.63,-1.10))));
    }
    @Test public void outsideCatalogOrBadPointGivesNothing()throws Exception{
        assertTrue(AutoMapPlan.wanted(grid(),new HashSet<>(),new GeoMath.Point(55.0,-3.0)).isEmpty());
        assertTrue(AutoMapPlan.wanted(grid(),new HashSet<>(),null).isEmpty());
        assertTrue(AutoMapPlan.wanted(grid(),new HashSet<>(),new GeoMath.Point(Double.NaN,0)).isEmpty());
    }
    @Test public void byteBudgetStopsTheList()throws Exception{
        List<NativeRegionPacks.Entry> big=Arrays.asList(e("m",-1.25,52.55,-1.00,52.70,40_000_000),e("w",-1.50,52.55,-1.25,52.70,30_000_000));
        assertEquals(Arrays.asList("m"),ids(AutoMapPlan.wanted(big,new HashSet<>(),new GeoMath.Point(52.63,-1.10))));
    }
    private static List<String> ids(List<NativeRegionPacks.Entry> l){List<String> o=new ArrayList<>();for(NativeRegionPacks.Entry x:l)o.add(x.id);return o;}
}
