package com.drivemate.app;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.json.*;

/** Region packs from the app's pinned list or the signed daily map catalog (MapCatalog), downloaded on Wi-Fi
 * from immutable GitHub releases and installed only when every file matches its hash. Installed packs keep
 * working offline and without a catalog; newer versions replace them on Wi-Fi. A journey that spans neighbouring
 * packs of one OSM source is searched over their verified join ({@link DmTileEngine#join}); never inferred. */
final class NativeRegionPacks {
    static final String SOURCE="2c31f7d0c5c7280aee2130f38f7ebabb990626a8f5a208dba3c0279ada6c3164";
    static final int MAX_ARCHIVE=160_000_000,MAX_MANIFEST=2_000_000;
    /** Largest pack: one UK grid cell (0.5 x 0.3 degrees). */
    static final double MAX_W=.5,MAX_H=.3;
    /** Most packs searched as one graph (memory and download bound). */
    static final int MAX_JOIN=3;
    static final class Entry {
        final String id,tag,asset,sha,manifestSha,source;final int bytes;final double[] bounds;final JSONObject json;
        Entry(JSONObject j)throws Exception{this(j,SOURCE);}
        /** source: the OSM source digest this pack must come from (the pinned one, or the signed catalog's). */
        Entry(JSONObject j,String expectedSource)throws Exception{
            json=j;source=j.getString("parentSourceSha256");
            id=j.getString("id");tag=j.getString("tag");asset=j.getString("asset");sha=j.getString("sha256");manifestSha=j.getString("manifestSha256");bytes=j.getInt("bytes");
            if(!id.matches("[a-z0-9-]{1,64}")||!tag.matches("dmregion-[A-Za-z0-9._-]{1,100}")||!asset.equals(id+".zip")||
                !sha.matches("[a-f0-9]{64}")||!manifestSha.matches("[a-f0-9]{64}")||bytes<=0||bytes>MAX_ARCHIVE||
                expectedSource==null||!expectedSource.matches("[a-f0-9]{64}")||!expectedSource.equals(source))throw new IOException("Invalid regional pack identity");
            JSONArray a=j.getJSONArray("bounds");if(a.length()!=4)throw new IOException("Invalid regional bounds");
            bounds=new double[4];for(int i=0;i<4;i++){bounds[i]=a.getDouble(i);if(!Double.isFinite(bounds[i]))throw new IOException("Invalid regional bounds");}
            if(bounds[0]<-9||bounds[2]>3||bounds[1]<49||bounds[3]>61||bounds[0]>=bounds[2]||bounds[1]>=bounds[3]||
                bounds[2]-bounds[0]>MAX_W||bounds[3]-bounds[1]>MAX_H)throw new IOException("Unsupported regional bounds");
        }
        boolean covers(GeoMath.Point p){return RouteMapPolicy.insideBounds(p,bounds);}
    }
    /** Entry bounds sit this far inside the pack's own extract (see validateManifest). */
    static final double PAD=.002,ADJACENT=.01;
    /** Packs of one source whose extracts share a border segment (a corner touch is not enough). */
    static boolean adjacent(Entry a,Entry b){
        if(!a.source.equals(b.source)||a.id.equals(b.id))return false;
        double[] p=a.bounds,q=b.bounds;
        double overlapX=Math.min(p[2],q[2])-Math.max(p[0],q[0]),overlapY=Math.min(p[3],q[3])-Math.max(p[1],q[1]);
        boolean sideBySide=overlapY>.05&&overlapX>-ADJACENT,stacked=overlapX>.05&&overlapY>-ADJACENT;
        return sideBySide||stacked;
    }
    /** Fewest packs, at most {@code max}, linking the pack around {@code from} to one around {@code to}, in order.
     *  One entry when a single pack covers both; empty when none links them. Pure: only the entries given are used. */
    static List<Entry> chain(Collection<Entry> pool,GeoMath.Point from,GeoMath.Point to,int max){
        if(to==null)return Collections.emptyList();
        List<Entry> sorted=new ArrayList<>(pool);sorted.sort(Comparator.comparing((Entry e)->e.id));
        Map<String,List<Entry>> path=new HashMap<>();ArrayDeque<Entry> queue=new ArrayDeque<>();
        for(Entry e:sorted)if(e.covers(from)){if(e.covers(to))return Collections.singletonList(e);path.put(e.id,Collections.singletonList(e));queue.add(e);}
        while(!queue.isEmpty()){
            Entry at=queue.poll();List<Entry> so=path.get(at.id);if(so.size()>=max)continue;
            for(Entry next:sorted){
                if(path.containsKey(next.id)||!adjacent(at,next))continue;
                List<Entry> chain=new ArrayList<>(so);chain.add(next);path.put(next.id,chain);
                if(next.covers(to))return chain;
                queue.add(next);
            }
        }
        return Collections.emptyList();
    }
    private final Context app;private final File root;
    NativeRegionPacks(Context context){app=context.getApplicationContext();root=new File(app.getFilesDir(),"native-regions");}
    /** Packs on offer: the signed daily catalog when the phone has one, plus any pinned in the app. */
    List<Entry> catalog()throws Exception{
        byte[] raw=DmTileEngine.read(app.getAssets().open("native-region-catalog.json"),65536);
        JSONArray rows=new JSONArray(new String(raw,StandardCharsets.UTF_8));if(rows.length()>16)throw new IOException("Too many regional pins");
        List<Entry> out=new ArrayList<>();Set<String> ids=new HashSet<>();
        MapCatalog.Snapshot signed=MapCatalog.current(app);
        if(signed!=null)for(Entry e:signed.regions)if(ids.add(e.id))out.add(e);
        for(int i=0;i<rows.length();i++){Entry e=new Entry(rows.getJSONObject(i));if(ids.add(e.id))out.add(e);}return out;
    }
    /** Catalog packs covering a point, smallest first (the cell to offer for "download this area"). */
    List<Entry> covering(GeoMath.Point p)throws Exception{
        List<Entry> out=new ArrayList<>();for(Entry e:catalog())if(e.covers(p))out.add(e);
        out.sort(Comparator.comparingDouble(e->(e.bounds[2]-e.bounds[0])*(e.bounds[3]-e.bounds[1])));return out;
    }
    File folder(Entry e){return new File(root,e.id+"-"+e.manifestSha);}
    boolean installed(Entry e){return new File(folder(e),"manifest.json").isFile();}
    /** True when some version of this area is on the phone (it may be older than e). */
    boolean installedAny(String id){for(Entry e:installedEntries())if(e.id.equals(id))return true;return false;}
    /** Every complete install on the phone, read from the entry saved beside it, so packs keep working
     *  offline, without a catalog and after the catalog has moved on to a newer source. */
    List<Entry> installedEntries(){
        List<Entry> out=new ArrayList<>();File[] dirs=root.listFiles();if(dirs==null)return out;
        for(File d:dirs){
            File entry=new File(d,"entry.json");if(!d.isDirectory()||!entry.isFile()||!new File(d,"manifest.json").isFile())continue;
            try{JSONObject j=new JSONObject(new String(MapCatalog.read(new FileInputStream(entry),65536),StandardCharsets.UTF_8));
                Entry e=new Entry(j,j.getString("parentSourceSha256"));if(folder(e).equals(d))out.add(e);}catch(Exception damaged){}
        }
        return out;
    }
    /** Installed areas whose catalog entry is newer (a fresher OSM build), to update on Wi-Fi. */
    List<Entry> updates()throws Exception{
        Map<String,Entry> offered=new HashMap<>();for(Entry e:catalog())offered.put(e.id,e);
        List<Entry> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(Entry have:installedEntries()){Entry next=offered.get(have.id);if(next!=null&&!installed(next)&&seen.add(next.id))out.add(next);}
        return out;
    }
    /** Deletes older installs of an area once a newer one is complete (kept while a route still has them open). */
    void removeSuperseded(){
        Map<String,File> newest=new HashMap<>();List<Entry> all=installedEntries();
        for(Entry e:all){File f=folder(e),best=newest.get(e.id);if(best==null||f.lastModified()>best.lastModified())newest.put(e.id,f);}
        for(Entry e:all){File f=folder(e);if(!f.equals(newest.get(e.id))&&!OPEN.containsKey(f.getPath()))remove(f);}
    }
    /** Updates every installed area that has a newer pack, on any working connection except roaming. Returns how many were updated. */
    int updateInstalled(LocalRoutingPack.Progress progress){
        int done=0;removeSuperseded();
        try{for(Entry e:updates()){if(!wifi())break;try{install(e,progress);done++;}catch(Exception oneFailed){}}}catch(Exception none){}
        return done;
    }
    /** Fetches the area around {@code here} and its neighbours that are not on the phone yet (see AutoMapPlan), on unmetered
     *  any working connection except roaming. Returns how many were installed; any failure stops quietly and leaves what is already installed untouched. */
    int autoDownload(GeoMath.Point here,LocalRoutingPack.Progress progress){
        int done=0;
        try{
            Set<String> have=new HashSet<>();for(Entry e:installedEntries())have.add(e.id);
            for(Entry e:AutoMapPlan.wanted(catalog(),have,here)){if(!wifi())break;try{install(e,progress);done++;}catch(Exception oneFailed){break;}}
        }catch(Exception none){}
        return done;
    }
    /** Install at most one reviewed catalog area covering the whole request. Neighbouring packs are joined only through DmTileEngine.join (below), never guessed.
     * Called off the UI thread before initial routing, or while idle after a fresh location. */
    void prepareCoverage(GeoMath.Point from,GeoMath.Point to,LocalRoutingPack.Progress progress)throws Exception{
        try{candidates(from,to);return;}catch(IOException missing){}
        if(!wifi())throw new IOException("Routing map missing · connect to the internet (not roaming) to download this area automatically");
        MapCatalog.refresh(app,false);
        Entry selected=null;
        for(Entry e:covering(from))if(to==null||e.covers(to)){selected=e;break;}
        if(selected==null){
            // No single pack holds both ends: fetch the neighbouring packs along the journey and search them joined.
            List<Entry> corridor=chain(catalog(),from,to,MAX_JOIN);
            if(corridor.size()>1){
                for(Entry e:corridor){progress.update("Preparing routing map · "+e.id);install(e,progress);}
                candidates(from,to);
                return;
            }
        }
        if(selected==null)throw new IOException("No verified routing area is available for this journey yet. Display maps do not supply navigation data.");
        progress.update("Preparing routing map · "+selected.id);
        install(selected,progress);
        candidates(from,to); // A downloaded manifest alone is not evidence the graph opens.
    }
    private boolean wifi(){return MapNetworkPolicy.allowedNow(app);}
    private static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte x:bytes)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
    static JSONObject validateManifest(Entry e,byte[] raw)throws Exception{
        if(raw.length>MAX_MANIFEST||!DmTileEngine.sha(raw).equals(e.manifestSha))throw new IOException("Regional manifest hash mismatch");
        JSONObject m=new JSONObject(new String(raw,StandardCharsets.UTF_8));
        if(!"drivemate-tiles-v1".equals(m.optString("format"))||!"way-node-segments-v1".equals(m.optString("geometry_contract"))||
            !e.source.equals(m.optString("parent_source_sha256"))||!e.id.equals(m.optString("region_id"))||
            !"ODbL-1.0".equals(m.optString("license"))||m.optInt("cell_microdegrees")!=50000)throw new IOException("Regional map contract mismatch");
        String[] b=m.getString("bbox").split(",");if(b.length!=4)throw new IOException("Regional manifest bounds missing");
        for(int i=0;i<4;i++){double expected=Double.parseDouble(b[i])+(i<2?.002:-.002);if(!Double.isFinite(expected)||Math.abs(expected-e.bounds[i])>1e-7)throw new IOException("Regional bounds mismatch");}
        JSONObject tiles=m.getJSONObject("tiles");if(tiles.length()<1||tiles.length()>128)throw new IOException("Regional cell count");
        long total=raw.length;Iterator<String> keys=tiles.keys();
        while(keys.hasNext()){String k=keys.next();JSONObject t=tiles.getJSONObject(k);
            if(!k.matches("-?[0-9]+_-?[0-9]+")||!t.getString("name").equals(k+".dmt.gz")||!t.getString("sha256").matches("[a-f0-9]{64}")||
                t.getLong("bytes")<=0||t.getLong("bytes")>8000000)throw new IOException("Invalid regional cell");
            total+=t.getLong("bytes");if(total>150_000_000)throw new IOException("Regional cell budget");
        }return m;
    }
    /** Opened regions, shared by every search, reroute and display load in this app run, so tiles parsed by one
     *  are reused by the next (each call used to open the region afresh, with an empty tile cache). The key holds
     *  the manifest hash, so a reinstalled pack gets a new entry. */
    private static final Map<String,DmUnifiedRegion> OPEN=new java.util.concurrent.ConcurrentHashMap<>();
    static DmUnifiedRegion stockport(Context context)throws Exception{
        DmUnifiedRegion r=OPEN.get("stockport");if(r!=null)return r;
        synchronized(OPEN){r=OPEN.get("stockport");if(r==null){r=new DmUnifiedRegion(context.getApplicationContext(),true);OPEN.put("stockport",r);}return r;}
    }
    /** Frees parsed tiles in every open region (the system is short of memory). */
    static void releaseMemory(){for(DmUnifiedRegion r:OPEN.values())r.engine.releaseMemory();}
    DmUnifiedRegion open(Entry e)throws Exception{
        File dir=folder(e);String key=dir.getPath();
        DmUnifiedRegion cached=OPEN.get(key);if(cached!=null)return cached;
        synchronized(OPEN){
            cached=OPEN.get(key);if(cached!=null)return cached;
            byte[] raw=DmTileEngine.read(new FileInputStream(new File(dir,"manifest.json")),MAX_MANIFEST);validateManifest(e,raw);
            DmUnifiedRegion r=new DmUnifiedRegion(raw,e.manifestSha,n->new FileInputStream(new File(dir,n)),e.bounds);
            OPEN.put(key,r);return r;
        }
    }
    /** The chain's packs searched as one graph; cached per exact set of installed pack versions. */
    DmUnifiedRegion openJoined(List<Entry> chain)throws Exception{
        StringBuilder k=new StringBuilder("join");for(Entry e:chain)k.append('|').append(folder(e).getPath());
        String key=k.toString();DmUnifiedRegion cached=OPEN.get(key);if(cached!=null)return cached;
        synchronized(OPEN){
            cached=OPEN.get(key);if(cached!=null)return cached;
            List<DmTileEngine> engines=new ArrayList<>();List<double[]> boxes=new ArrayList<>();
            for(Entry e:chain){
                if(!e.source.equals(chain.get(0).source))throw new IOException("Packs come from different map sources");
                DmUnifiedRegion part=open(e);engines.add(part.engine);
                double[] b=e.bounds;boxes.add(new double[]{b[0]-PAD,b[1]-PAD,b[2]+PAD,b[3]+PAD});
            }
            DmUnifiedRegion r=new DmUnifiedRegion(DmTileEngine.join(engines),chain.get(0).source,boxes);
            OPEN.put(key,r);return r;
        }
    }
    DmUnifiedRegion select(GeoMath.Point from,GeoMath.Point to)throws Exception{
        return candidates(from,to).get(0);
    }
    List<DmUnifiedRegion> candidates(GeoMath.Point from,GeoMath.Point to)throws Exception{
        List<RegionCandidates.Loader<DmUnifiedRegion>> regions=new ArrayList<>();
        if(RouteMapPolicy.insideStockport(from)&&(to==null||RouteMapPolicy.insideStockport(to)))regions.add(()->stockport(app));
        // An independently compiled corridor pack may cover a journey that spans two smaller extracts.
        List<Entry> choices=new ArrayList<>();
        Map<String,Entry> newest=new HashMap<>();
        for(Entry e:installedEntries()){Entry old=newest.get(e.id);if(old==null||folder(e).lastModified()>folder(old).lastModified())newest.put(e.id,e);}
        for(Entry e:newest.values())if(e.covers(from)&&(to==null||e.covers(to)))choices.add(e);
        choices.sort(Comparator.comparingDouble((Entry e)->(e.bounds[2]-e.bounds[0])*(e.bounds[3]-e.bounds[1])).thenComparing(e->e.id));
        for(Entry e:choices)regions.add(()->open(e));
        // Last resort: neighbouring installed packs of one source, joined. Tried after every single pack, and only
        // when no single pack holds both ends (a route that merely leaves one pack falls through the boundary check).
        if(to!=null){
            List<Entry> joined=chain(newest.values(),from,to,MAX_JOIN);
            if(joined.size()>1)regions.add(()->openJoined(joined));
        }
        // A corrupt manifest in one area must not hide another independently verified covering area.
        return RegionCandidates.collect(regions,failure->failure instanceof IOException||failure instanceof JSONException);
    }
    private HttpURLConnection connect(Entry e)throws Exception{
        URL url=new URL("https://github.com/phuk-prog/Drivemate-map/releases/download/"+e.tag+"/"+e.asset);
        for(int i=0;i<6;i++){
            if(!wifi())throw new IOException("Regional download needs a working internet connection (not roaming)");
            if(!"https".equals(url.getProtocol())||!(url.getHost().equals("github.com")||url.getHost().endsWith(".githubusercontent.com")))throw new IOException("Unexpected map host");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(30000);c.setRequestProperty("Accept-Encoding","identity");
            int status=c.getResponseCode();if(status==200)return c;
            String next=c.getHeaderField("Location");c.disconnect();if(status<300||status>=400||next==null)throw new IOException("Regional download HTTP "+status);url=new URL(url,next);
        }throw new IOException("Too many regional redirects");
    }
    private static void remove(File f){File[] children=f.listFiles();if(children!=null)for(File child:children)remove(child);f.delete();}
    synchronized void install(Entry e,LocalRoutingPack.Progress progress)throws Exception{
        if(installed(e)){open(e);return;}
        if(!wifi())throw new IOException("Connect to the internet first (not roaming)");
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Regional storage unavailable");
        if(root.getUsableSpace()<2L*e.bytes+32_000_000)throw new IOException("Insufficient regional map space");
        File zip=new File(root,e.id+".download"),stage=new File(root,e.id+".stage"),dest=folder(e);
        remove(stage);zip.delete();if(!stage.mkdir())throw new IOException("Cannot stage regional map");
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;
            HttpURLConnection c=connect(e);
            try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(zip)){
                byte[] b=new byte[65536];int n;long notified=0;
                while((n=in.read(b))!=-1){if(!wifi())throw new IOException("Connection lost; download cancelled");total+=n;if(total>e.bytes)throw new IOException("Archive too long");digest.update(b,0,n);out.write(b,0,n);
                    if(total-notified>=1_000_000){notified=total;progress.update("Downloading "+e.id+" · "+total/1_000_000+" MB");}}
                out.getFD().sync();
            }finally{c.disconnect();}
            if(total!=e.bytes||!e.sha.equals(hex(digest.digest())))throw new IOException("Regional archive hash mismatch");
            try(ZipFile z=new ZipFile(zip)){
                ZipEntry manifest=z.getEntry("manifest.json");if(manifest==null||manifest.isDirectory())throw new IOException("Manifest missing");
                byte[] raw=DmTileEngine.read(z.getInputStream(manifest),MAX_MANIFEST);JSONObject m=validateManifest(e,raw);
                JSONObject tiles=m.getJSONObject("tiles");if(z.size()!=tiles.length()+1)throw new IOException("Unexpected archive entries");
                Set<String> names=new HashSet<>();Enumeration<? extends ZipEntry> all=z.entries();
                while(all.hasMoreElements()){ZipEntry item=all.nextElement();if(item.isDirectory()||!names.add(item.getName()))throw new IOException("Unexpected ZIP item");}
                Iterator<String> it=tiles.keys();while(it.hasNext()){
                    JSONObject t=tiles.getJSONObject(it.next());String name=t.getString("name");ZipEntry item=z.getEntry(name);
                    if(item==null||item.getSize()!=t.getLong("bytes"))throw new IOException("Regional cell missing");
                    byte[] b=DmTileEngine.read(z.getInputStream(item),t.getInt("bytes"));if(b.length!=t.getInt("bytes")||!DmTileEngine.sha(b).equals(t.getString("sha256")))throw new IOException("Regional cell digest mismatch");
                    try(FileOutputStream out=new FileOutputStream(new File(stage,name))){out.write(b);out.getFD().sync();}
                }
                try(FileOutputStream out=new FileOutputStream(new File(stage,"manifest.json"))){out.write(raw);out.getFD().sync();}
            }
            try(FileOutputStream out=new FileOutputStream(new File(stage,"entry.json"))){out.write(e.json.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
            if(dest.exists()||!stage.renameTo(dest))throw new IOException("Cannot atomically install regional pack");
            File[] older=root.listFiles();if(older!=null)for(File f:older)if(f.isDirectory()&&!f.equals(dest)&&f.getName().startsWith(e.id+"-")&&f.getName().length()==e.id.length()+65&&!OPEN.containsKey(f.getPath()))remove(f);
            progress.update("Verified regional pack installed · "+e.id+" · preview only");
        }finally{zip.delete();remove(stage);}
    }
}
