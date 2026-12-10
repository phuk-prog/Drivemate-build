package com.drivemate.app;
import android.content.Context;
import android.graphics.*;
import android.net.ConnectivityManager;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.json.*;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class DmTileEngineTest{
    @Test public void originalTilesOfflineRoutesSearchAndRender()throws Exception{
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext(),test=InstrumentationRegistry.getInstrumentation().getContext();
        assertNull(((ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetwork());
        android.content.res.AssetManager assets=app.getAssets();
        byte[] raw=DmTileEngine.read(assets.open("dmtiles/manifest.json"),2000000);
        String hash=new String(DmTileEngine.read(assets.open("dmtiles/manifest.sha256"),128)).trim();
        DmTileEngine engine=new DmTileEngine(raw,hash,name->assets.open("dmtiles/"+name+".bin"));
        engine.retainJourney(engine.keys());assertTrue(engine.cachedTiles()>1);
        JSONObject fixture=new JSONObject(new String(DmTileEngine.read(test.getAssets().open("wells-routing.json"),1000000)));
        JSONArray samples=fixture.getJSONArray("samples");assertTrue(samples.length()>=2);
        DmTileEngine.Route result=null;
        for(int i=0;i<samples.length();i++){JSONObject s=samples.getJSONObject(i);JSONArray a=s.getJSONArray("start"),b=s.getJSONArray("end");
            result=engine.route(new GeoMath.Point(a.getDouble(0),a.getDouble(1)),new GeoMath.Point(b.getDouble(0),b.getDouble(1)));
            assertEquals(s.getJSONObject("reference").getDouble("distance_km"),result.metres/1000,0.025);
            assertEquals(s.getJSONObject("reference").getDouble("minutes"),result.seconds/60,0.07);
            android.util.Log.i("OfflineRoutingPilot","DM tile sample "+i+" metres="+result.metres+" ms="+result.ms+" cells="+result.cells.size());
        }
        assertNotNull(result);assertTrue(engine.features(engine.keys()).size()>100);
        String street=null;for(JSONArray row:engine.features(engine.keys())){JSONObject tags=row.getJSONObject(1);if(tags.has("highway")&&tags.optString("name").length()>=2){street=tags.getString("name");break;}}
        assertNotNull("Named street fixture",street);assertTrue(engine.search(street,engine.keys()).size()>0);
        try{engine.route(new GeoMath.Point(53.38,-1.47),new GeoMath.Point(51.21,-2.64));fail("Invented route outside coverage");}catch(DmTileEngine.CoverageException expected){}
        File root=new File(app.getCacheDir(),"dmtiles-persistence-"+System.nanoTime());
        DmTileDiskSource online=new DmTileDiskSource(root,raw,hash,8_000_000,name->assets.open("dmtiles/"+name+".bin"));
        online.prefetch(engine.keys());
        DmTileDiskSource offline=new DmTileDiskSource(root,raw,hash,8_000_000,null);
        DmTileEngine restored=new DmTileEngine(raw,hash,offline);
        DmTileEngine.Route original=restored.route(new GeoMath.Point(51.209,-2.647),new GeoMath.Point(51.207,-2.641),offline.availableCells());
        DmCellPlanner.Coverage planned=restored.coverage(original,48.3,8_000_000);assertTrue(planned.cells.containsAll(original.cells));assertTrue(planned.bytes<=8_000_000);
        DmTileEngine.Route diversion=restored.route(new GeoMath.Point(51.214,-2.646),new GeoMath.Point(51.207,-2.641),offline.availableCells());
        assertTrue(original.metres>0);assertTrue(diversion.metres>0);
        assertNotEquals(original.points.get(0).lat,diversion.points.get(0).lat,0.00001);
        android.util.Log.i("OfflineRoutingPilot","Persistent offline reroute metres="+diversion.metres+" ms="+diversion.ms);
        final DmTileEngine.Route r=result;final List<JSONArray> features=engine.features(engine.keys());
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            DmPilotMapView view=new DmPilotMapView(app,features,r.points);view.layout(0,0,500,500);
            Bitmap b=Bitmap.createBitmap(500,500,Bitmap.Config.ARGB_8888);view.draw(new Canvas(b));
            int blue=0;for(int y=0;y<500;y++)for(int x=0;x<500;x++)if(b.getPixel(x,y)==Color.rgb(33,105,220))blue++;
            assertTrue("Route not rendered",blue>20);b.recycle();
        });
        // Synthetic directed edge: nearest physical node is a sink at origin
        // and a valid arrival node at destination. Never invent reverse edges.
        String k="1060_-40";
        JSONArray sink=new JSONArray().put(1).put(53000000).put(-2000000).put(new JSONArray()).put(new JSONArray());
        JSONArray edge=new JSONArray().put(1).put(1).put(k).put(100).put(2200).put(200);
        JSONArray source=new JSONArray().put(2).put(53000020).put(-2000000).put(new JSONArray().put(edge)).put(new JSONArray());
        JSONObject tile=new JSONObject().put("nodes",new JSONArray().put(sink).put(source)).put("features",new JSONArray()).put("places",new JSONArray());
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(java.util.zip.GZIPOutputStream out=new java.util.zip.GZIPOutputStream(bytes)){out.write(tile.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        byte[] compressed=bytes.toByteArray();JSONObject meta=new JSONObject().put("name",k+".dmt.gz").put("sha256",DmTileEngine.sha(compressed)).put("bytes",compressed.length);
        byte[] manifest=new JSONObject().put("format","drivemate-tiles-v1").put("license","ODbL-1.0").put("cell_microdegrees",50000).put("global_rules",new JSONObject()).put("tiles",new JSONObject().put(k,meta)).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        DmTileEngine directed=new DmTileEngine(manifest,DmTileEngine.sha(manifest),name->new ByteArrayInputStream(compressed));
        DmTileEngine.Route directedRoute=directed.route(new GeoMath.Point(53,-2),new GeoMath.Point(53,-2));
        assertEquals(53.00002,directedRoute.points.get(0).lat,0.0000001);
        assertEquals(53,directedRoute.points.get(1).lat,0.0000001);
        DmTileEngine broken=new DmTileEngine(raw,hash,name->new ByteArrayInputStream(new byte[]{1,2,3}));
        try{broken.retainJourney(broken.keys());fail("Accepted broken tile");}catch(IOException expected){}
    }
    @Test public void headingConstrainsActualDepartureNotJustJunctionChoice() throws Exception {
        String k="1060_-40";
        JSONArray nodes=new JSONArray()
            .put(testNode(1,53000000,-1990000,k,new long[][]{{2,50000},{3,1000}}))
            .put(testNode(2,53000000,-1988500,k,new long[][]{{4,50000}}))
            .put(testNode(3,53000000,-1991500,k,new long[][]{{4,1000}}))
            .put(testNode(4,53001000,-1991500,k,new long[][]{}));
        JSONObject tile=new JSONObject().put("nodes",nodes).put("features",new JSONArray()).put("places",new JSONArray());
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(java.util.zip.GZIPOutputStream out=new java.util.zip.GZIPOutputStream(bytes)){
            out.write(tile.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] compressed=bytes.toByteArray();
        JSONObject meta=new JSONObject().put("name",k+".dmt.gz").put("sha256",DmTileEngine.sha(compressed)).put("bytes",compressed.length);
        byte[] manifest=new JSONObject().put("format","drivemate-tiles-v1").put("license","ODbL-1.0").put("cell_microdegrees",50000)
            .put("global_rules",new JSONObject()).put("tiles",new JSONObject().put(k,meta)).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        DmTileEngine engine=new DmTileEngine(manifest,DmTileEngine.sha(manifest),name->new ByteArrayInputStream(compressed));
        GeoMath.Point start=new GeoMath.Point(53,-1.99),end=new GeoMath.Point(53.001,-1.9915);
        assertEquals(Long.valueOf(3),engine.route(start,end).nodeIds.get(1));
        DmTileEngine.Route forward=engine.route(start,end,null,90,null);
        assertEquals(Long.valueOf(1),forward.nodeIds.get(0));
        assertEquals(Long.valueOf(2),forward.nodeIds.get(1));
    }
    private static JSONArray testNode(long id,int lat,int lon,String cell,long[][] exits) throws Exception {
        JSONArray edges=new JSONArray();
        for(long[] e:exits)edges.put(new JSONArray().put(id*10+e[0]).put(e[0]).put(cell).put(id*100+e[0]).put(200000).put(e[1]));
        return new JSONArray().put(id).put(lat).put(lon).put(edges).put(new JSONArray());
    }

    @Test public void confirmedDepartureReroutesWithoutDoubleDebounce() {
        NavigationGuidanceEngine lost=new NavigationGuidanceEngine();lost.confirmedSinceRouteInstall=true;
        for(int i=0;i<4;i++)assertFalse(departure(lost,100000+i*1000,0,90,8).reroute);
        assertTrue(departure(lost,104000,0,90,8).reroute);
        NavigationGuidanceEngine off=new NavigationGuidanceEngine();off.confirmedSinceRouteInstall=true;
        assertFalse(departure(off,100000,60,90,8).reroute);
        assertFalse(departure(off,101000,60,90,8).reroute);
        assertTrue(departure(off,103000,60,90,8).reroute);
        NavigationGuidanceEngine wrong=new NavigationGuidanceEngine();wrong.confirmedSinceRouteInstall=true;
        assertFalse(departure(wrong,100000,0,270,8).reroute);
        assertTrue(departure(wrong,102000,0,270,8).reroute);
        NavigationGuidanceEngine gap=new NavigationGuidanceEngine();gap.confirmedSinceRouteInstall=true;
        assertFalse(departure(gap,100000,60,90,8).reroute);
        assertFalse(departure(gap,110000,60,90,8).reroute);
        assertFalse(departure(gap,111000,60,90,80).reroute);
    }
    private static NavigationGuidanceEngine.Departure departure(NavigationGuidanceEngine engine,long now,double off,float bearing,float accuracy) {
        List<GeoMath.Point> points=Arrays.asList(new GeoMath.Point(53,-1.99),new GeoMath.Point(53,-1.98));
        TomTomApi.Route route=new TomTomApi.Route(points,Collections.emptyList(),GeoMath.length(points),60,0,
            Collections.emptyList(),Collections.emptyList(),Collections.emptyList(),NativeRegionalRouter.PROVIDER);
        android.location.Location fix=new android.location.Location("gps");fix.setLatitude(53);fix.setLongitude(-1.99);
        fix.setAccuracy(accuracy);fix.setSpeed(10);fix.setBearing(bearing);fix.setTime(now);
        NavigationMatch.State match=new NavigationMatch.State(new GeoMath.Progress(0,off,route.lengthMetres),false,
            accuracy>35?NavigationMatch.Reason.POOR_ACCURACY:NavigationMatch.Reason.OUTSIDE_WINDOW,false);
        NavigationGuidanceEngine.Facts facts=NavigationGuidanceEngine.facts(route,new TomTomApi.Destination("Test","",points.get(1)),fix,match);
        return engine.assess(facts,fix,now,0,0,0,false);
    }

    @Test public void failedCatalogFetchDoesNotBlockRecoveryForTwelveHours() throws Exception {
        Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File root=new File(base.getCacheDir(),"catalog-retry-"+System.nanoTime());assertTrue(root.mkdirs());
        File folder=new File(root,"map-catalog");assertTrue(folder.mkdirs());
        Context isolated=new android.content.ContextWrapper(base){
            @Override public File getFilesDir(){return root;}
            @Override public Context getApplicationContext(){return this;}
        };
        int[] requests={0};
        MapCatalog.Fetcher unavailable=(url,max)->{requests[0]++;throw new IOException("Synthetic offline failure");};
        MapCatalog.refresh(isolated,false,unavailable);
        MapCatalog.refresh(isolated,false,unavailable);
        assertEquals(2,requests[0]);assertFalse(new File(folder,"checked").exists());
        assertTrue(folder.delete());assertTrue(root.delete());
    }

    @Test public void verifiedLocalLanesSurviveLongJourneyButTrafficExpires() throws Exception {
        List<GeoMath.Point> points=Arrays.asList(new GeoMath.Point(53,-1.99),new GeoMath.Point(53,-1.98));
        RouteIntelligence.LaneSection lanes=LaneTags.section(new JSONObject().put("oneway","yes")
            .put("turn:lanes:forward","left|through").put("lanes:forward",2),Boolean.TRUE,"TURN_LEFT",-90,0,300);
        assertNotNull(lanes);
        TomTomApi.Route route=new TomTomApi.Route(points,Collections.emptyList(),GeoMath.length(points),600,0,
            Collections.singletonList(lanes),Collections.emptyList(),
            Collections.singletonList(new RouteIntelligence.TrafficSection(100,200,60,"ROADWORKS")),NativeRegionalRouter.PROVIDER);
        route.geometrySourceSha=NativeRegionPacks.SOURCE;
        android.location.Location fix=new android.location.Location("gps");fix.setSpeed(10);
        long now=route.fetchedAtMs+540000;
        RoadGuidanceSnapshot old=RoadGuidanceSnapshot.calculate(route,fix,50,0,8,250,true,false,now);
        assertTrue(old.confident);assertSame(lanes,old.lanes);assertNull(old.traffic);
        assertNull(RoadGuidanceSnapshot.calculate(route,fix,50,0,80,250,true,false,now).lanes);
        assertNull(RoadGuidanceSnapshot.calculate(route,fix,50,0,8,250,true,true,now).lanes);
        route.geometrySourceSha="";
        assertNull(RoadGuidanceSnapshot.calculate(route,fix,50,0,8,250,true,false,now).lanes);
    }

}
