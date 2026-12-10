package com.drivemate.app;
import org.junit.Test;
import org.json.*;
import static org.junit.Assert.*;
public class NativeRegionPacksTest {
    private JSONObject entry()throws Exception{return new JSONObject().put("id","south-manchester").put("tag","dmregion-test").put("asset","south-manchester.zip").put("bytes",10000)
        .put("sha256","a".repeat(64)).put("manifestSha256","b".repeat(64)).put("parentSourceSha256",NativeRegionPacks.SOURCE)
        .put("bounds",new JSONArray().put(-2.333).put(53.382).put(-2.237).put(53.443));}
    @Test public void catalogRejectsTraversalAndUnpinnedSource()throws Exception{
        NativeRegionPacks.Entry e=new NativeRegionPacks.Entry(entry());
        assertTrue(e.covers(new GeoMath.Point(53.4,-2.28)));assertFalse(e.covers(new GeoMath.Point(53.5,-2.28)));
        try{new NativeRegionPacks.Entry(entry().put("asset","../bad.zip"));fail("unsafe asset");}catch(java.io.IOException expected){}
        try{new NativeRegionPacks.Entry(entry().put("parentSourceSha256","c".repeat(64)));fail("wrong source");}catch(java.io.IOException expected){}
        try{NativeRegionPacks.validateManifest(e,new byte[]{1,2,3});fail("bad manifest");}catch(java.io.IOException expected){}
    }
    @Test public void ukGridCellsFromTheSignedCatalogsSource()throws Exception{
        String source="f".repeat(64);
        JSONObject cell=entry().put("id","uk-12-11").put("asset","uk-12-11.zip").put("parentSourceSha256",source)
            .put("bounds",new JSONArray().put(-2.248).put(53.152).put(-1.752).put(53.448));
        NativeRegionPacks.Entry e=new NativeRegionPacks.Entry(cell,source);
        assertTrue(e.covers(new GeoMath.Point(53.41,-2.16)));
        try{new NativeRegionPacks.Entry(cell,NativeRegionPacks.SOURCE);fail("catalog source must match");}catch(java.io.IOException expected){}
        try{new NativeRegionPacks.Entry(cell.put("bounds",new JSONArray().put(-2.3).put(53.1).put(-1.6).put(53.4)),source);fail("too wide");}catch(java.io.IOException expected){}
    }
}
