package com.drivemate.app;

import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPInputStream;
import android.os.SystemClock;

/** Original tiled routing proof; bounded A*, not road validated. */
public final class DmTileEngine {
    public interface Source { InputStream open(String name)throws Exception; }
    private final JSONObject catalog,globalRules;
    private final Source source;
    private final boolean binaryRouting;
    private final DmCellPlanner planner;
    /** Non-null for a joined engine: several region packs searched as one graph (see {@link #join}). */
    private final DmTileEngine[] parts;
    /** Tiles in memory. Every method that uses it is synchronized: a display or road-intelligence load clears it,
     *  which must never happen part-way through a route search on another thread (that made reroutes reload
     *  tiles over and over: 8 s searches on the test phone). */
    private final LinkedHashMap<String,Tile> cache=new LinkedHashMap<>(16,.75f,true);
    private final Set<String> pinned=new HashSet<>();
    private static final int CELL=50000,MAX_TILES=24,MAX_NODES=80000;
    /** A* guide speed: above the UK's 70 mph (113 km/h) limit, so routes stay optimal, but far less search than 160. */
    static final double HEURISTIC_KMH=130;
    public static final class CoverageException extends IOException{CoverageException(String s){super(s);}}
    /** A search that ran out of road: every junction it could reach is in {@link #reach} and none was the goal. */
    private static final class ExhaustedException extends IOException{final Set<Long> reach;ExhaustedException(Set<Long> reach){super("No connected route inside pilot limits");this.reach=reach;}}
    private static void checkCancelled()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("DriveMate work cancelled");}
    static byte[] read(InputStream input,int max)throws IOException{
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){checkCancelled();if(out.size()+n>max)throw new IOException("Tile size exceeds limit");out.write(b,0,n);}return out.toByteArray();}
    }
    static String sha(byte[] b)throws Exception{
        StringBuilder s=new StringBuilder(64);for(byte v:MessageDigest.getInstance("SHA-256").digest(b)){int n=v&255;s.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}return s.toString();
    }
    public DmTileEngine(byte[] manifest,String expected,Source source)throws Exception{
        if(!sha(manifest).equals(expected))throw new IOException("Manifest checksum mismatch");
        JSONObject m=new JSONObject(new String(manifest,java.nio.charset.StandardCharsets.UTF_8));
        if(!"drivemate-tiles-v1".equals(m.getString("format"))||m.getInt("cell_microdegrees")!=CELL||!"ODbL-1.0".equals(m.getString("license")))throw new IOException("Unsupported map format");
        String encoding=m.optString("tile_encoding","json");
        if(!"json".equals(encoding)&&!BinaryRoutingTile.ENCODING.equals(encoding))throw new IOException("Unsupported tile encoding");
        binaryRouting=BinaryRoutingTile.ENCODING.equals(encoding);
        catalog=m.getJSONObject("tiles");globalRules=m.getJSONObject("global_rules");this.source=source;planner=new DmCellPlanner(catalog);parts=null;
    }
    private DmTileEngine(DmTileEngine[] parts,JSONObject catalog,JSONObject globalRules)throws Exception{
        this.parts=parts;this.catalog=catalog;this.globalRules=globalRules;source=null;binaryRouting=false;planner=new DmCellPlanner(catalog);
    }
    /** Edge ids restart in every pack, but the search keys states by arrival edge, so each part's ids are lifted into their own range. */
    static final int PART_SHIFT=40;
    /** Searches several region packs as one graph. Each part is a normal, already verified engine (manifest and tile
     *  checksums are still checked per tile). Packs are cut from one OSM extract with complete ways, so a pack
     *  keeps the original node ids and cells on a shared border exist, partly, in both packs: they are merged into one
     *  tile on load. Anything inconsistent (same node id at two places) fails the load instead of guessing. */
    public static DmTileEngine join(List<DmTileEngine> list)throws Exception{
        if(list.size()<2||list.size()>4)throw new IOException("Unsupported pack join");
        DmTileEngine[] ps=list.toArray(new DmTileEngine[0]);
        for(DmTileEngine p:ps)if(p.parts!=null)throw new IOException("Nested pack join");
        JSONObject cat=new JSONObject(),rules=new JSONObject();
        for(DmTileEngine p:ps){
            for(Iterator<String> it=p.catalog.keys();it.hasNext();){
                String k=it.next();JSONObject meta=p.catalog.getJSONObject(k),have=cat.optJSONObject(k);
                JSONObject cross=meta.optJSONObject("crossing_ms");
                if(have==null){
                    JSONObject m=new JSONObject().put("name",k+".dmt.gz").put("bytes",meta.optInt("bytes"));
                    if(cross!=null)m.put("crossing_ms",new JSONObject(cross.toString()));
                    cat.put(k,m);
                }else{
                    // A lower bound for the union is the smaller of the two; unknown in either part means unknown.
                    JSONObject mine=have.optJSONObject("crossing_ms");
                    if(cross==null||mine==null)have.remove("crossing_ms");
                    else for(Iterator<String> j=cross.keys();j.hasNext();){String to=j.next();long v=cross.getLong(to);if(!mine.has(to)||v<mine.getLong(to))mine.put(to,v);}
                }
            }
            for(Iterator<String> it=p.globalRules.keys();it.hasNext();){
                String way=it.next();JSONArray from=p.globalRules.getJSONArray(way),to=rules.optJSONArray(way);
                if(to==null){to=new JSONArray();rules.put(way,to);}
                Set<String> seen=new HashSet<>();for(int i=0;i<to.length();i++)seen.add(to.get(i).toString());
                for(int i=0;i<from.length();i++)if(seen.add(from.get(i).toString()))to.put(from.get(i));
            }
        }
        return new DmTileEngine(ps,cat,rules);
    }
    /** True when this engine is a join of several packs. */
    public boolean isJoined(){return parts!=null;}
    /** One tile of a joined engine: each pack's half is read as a normal (lazy) tile, then junctions are merged on the
     *  working arrays and the big sections are merged only if something asks for them. */
    private Tile mergeParts(String k)throws Exception{
        List<Tile> halves=new ArrayList<>();List<Integer> lifts=new ArrayList<>();
        for(int pi=0;pi<parts.length;pi++){
            DmTileEngine part=parts[pi];if(!part.catalog.has(k))continue;
            Tile t;synchronized(part){t=part.fromVerified(k);}
            halves.add(t);lifts.add(pi);
        }
        if(halves.isEmpty())throw new CoverageException("Road data outside downloaded coverage");
        LinkedHashMap<Long,long[]> shape=new LinkedHashMap<>();   // id -> {lat,lon}
        Map<Long,List<long[]>> edgeRows=new HashMap<>();          // {eid,dst,way,len*1000,sec*1000}
        Map<Long,List<String>> edgeCells=new HashMap<>();
        Map<Long,Set<String>> edgeSeen=new HashMap<>(),ruleSeen=new HashMap<>();
        Map<Long,List<long[]>> ruleRows=new HashMap<>();
        for(int h=0;h<halves.size();h++){
            long lift=((long)lifts.get(h))<<PART_SHIFT;
            for(Node n:halves.get(h).nodes.values()){
                n.parse();
                long lat=Math.round(n.point.lat*1e6),lon=Math.round(n.point.lon*1e6);
                long[] have=shape.get(n.id);
                if(have==null){shape.put(n.id,new long[]{lat,lon});edgeRows.put(n.id,new ArrayList<>());edgeCells.put(n.id,new ArrayList<>());edgeSeen.put(n.id,new HashSet<>());ruleSeen.put(n.id,new HashSet<>());ruleRows.put(n.id,new ArrayList<>());}
                else if(have[0]!=lat||have[1]!=lon)throw new IOException("Packs disagree about junction "+n.id);
                for(int i=0;i<n.eId.length;i++){
                    String sig=n.eDst[i]+":"+n.eCell[i]+":"+n.eWay[i]+":"+Math.round(n.eLen[i]*1000);
                    if(!edgeSeen.get(n.id).add(sig))continue;
                    edgeRows.get(n.id).add(new long[]{n.eId[i]+lift,n.eDst[i],n.eWay[i],Math.round(n.eLen[i]*1000),Math.round(n.eSec[i]*1000)});edgeCells.get(n.id).add(n.eCell[i]);
                }
                for(long[] r:n.nRules)if(ruleSeen.get(n.id).add(Arrays.toString(r)))ruleRows.get(n.id).add(r);
            }
        }
        List<Node> merged=new ArrayList<>(shape.size());
        for(Map.Entry<Long,long[]> e:shape.entrySet()){
            long id=e.getKey();List<long[]> rows=edgeRows.get(id);int m=rows.size();
            long[] eid=new long[m],dst=new long[m],way=new long[m];double[] len=new double[m],sec=new double[m];String[] cell=new String[m];
            for(int i=0;i<m;i++){long[] r=rows.get(i);eid[i]=r[0];dst[i]=r[1];way[i]=r[2];len[i]=r[3]/1000.0;sec[i]=r[4]/1000.0;cell[i]=edgeCells.get(id).get(i);}
            merged.add(new Node(id,(int)e.getValue()[0],(int)e.getValue()[1],k,eid,dst,cell,way,len,sec,ruleRows.get(id).toArray(new long[0][])));
        }
        final List<Tile> hs=halves;
        return new Tile(merged,
            new Lazy(()->unionByFirst(hs,0,true),-1),new Lazy(()->unionPlaces(hs),-1),
            new Lazy(()->unionByFirst(hs,2,false),6000),new Lazy(()->unionByFirst(hs,3,false),1000),k);
    }
    /** Union of one section across halves, de-duplicated on each row's first element; for features the longer way geometry wins. */
    private static JSONArray unionByFirst(List<Tile> halves,int section,boolean longer)throws JSONException{
        LinkedHashMap<Long,JSONArray> rows=new LinkedHashMap<>();
        for(Tile t:halves){
            JSONArray a=section==0?t.features():section==2?t.roadsideNodes():t.enforcement();
            if(a==null)continue;
            for(int i=0;i<a.length();i++){
                JSONArray r=a.getJSONArray(i);JSONArray old=rows.get(r.getLong(0));
                if(old==null||longer&&r.getJSONArray(2).length()>old.getJSONArray(2).length())rows.put(r.getLong(0),r);
            }
        }
        return new JSONArray(rows.values());
    }
    private static JSONArray unionPlaces(List<Tile> halves)throws JSONException{
        JSONArray out=new JSONArray();Set<String> seen=new HashSet<>();
        for(Tile t:halves){JSONArray a=t.places();for(int i=0;i<a.length();i++){JSONArray r=a.getJSONArray(i);if(seen.add(r.toString()))out.put(r);}}
        return out;
    }
    static String key(double lat,double lon){return Math.floorDiv((int)Math.round(lat*1e6),CELL)+"_"+Math.floorDiv((int)Math.round(lon*1e6),CELL);}
    public Set<String> keys(){Set<String> out=new TreeSet<>();catalog.keys().forEachRemaining(out::add);return out;}
    static final class Node{
        final long id;final GeoMath.Point point;private final JSONArray edges,rules;final String cell;
        Node(JSONArray a,String cell)throws JSONException{id=a.getLong(0);point=new GeoMath.Point(a.getInt(1)/1e6,a.getInt(2)/1e6);edges=a.getJSONArray(3);rules=a.getJSONArray(4);this.cell=cell;}
        /** A junction read straight from tile text: edges and rules are already in their working arrays. */
        Node(long id,int lat,int lon,String cell,long[] eId,long[] eDst,String[] eCell,long[] eWay,double[] eLen,double[] eSec,long[][] nRules){
            this.id=id;point=new GeoMath.Point(lat/1e6,lon/1e6);edges=null;rules=null;this.cell=cell;
            this.eDst=eDst;this.eWay=eWay;this.eCell=eCell;this.eLen=eLen;this.eSec=eSec;this.nRules=nRules;this.eId=eId;
        }
        // Edges and turn rules read out of the JSON once, on first use by the route search (the hot loop).
        long[] eId,eDst,eWay;String[] eCell;double[] eLen,eSec;long[][] nRules;
        synchronized void parse()throws JSONException{
            if(eId!=null)return;
            int n=edges.length();long[] id=new long[n],dst=new long[n],way=new long[n];String[] cl=new String[n];double[] len=new double[n],sec=new double[n];
            for(int i=0;i<n;i++){JSONArray e=edges.getJSONArray(i);id[i]=e.getLong(0);dst[i]=e.getLong(1);cl[i]=e.getString(2);way[i]=e.getLong(3);len[i]=e.getLong(4)/1000.0;sec[i]=e.getLong(5)/1000.0;}
            long[][] r=new long[rules.length()][];
            for(int i=0;i<r.length;i++){JSONArray x=rules.getJSONArray(i);r[i]=new long[]{x.getLong(0),x.getLong(1),x.getLong(2)};}
            nRules=r;eDst=dst;eWay=way;eCell=cl;eLen=len;eSec=sec;eId=id;
        }
    }
    static final class Tile{
        final Map<Long,Node> nodes=new HashMap<>();
        /** Big sections (road geometry and tags, places, roadside records) are parsed only when something asks for them:
         *  routing needs just the junction graph, and these were about two thirds of every tile's JSON. */
        private final Lazy features,places,roadsideNodes,enforcement;
        JSONArray features()throws JSONException{return features.get();}
        JSONArray places()throws JSONException{return places.get();}
        JSONArray roadsideNodes()throws JSONException{return roadsideNodes.get();}
        JSONArray enforcement()throws JSONException{return enforcement.get();}
        private PlacePrefixIndex placeIndex;
        private Map<Long,JSONObject> roadsideById;
        /** Tags of a signal / crossing / calming node of this cell, or null. */
        JSONObject roadsideTags(long node)throws JSONException{
            if(roadsideById==null){roadsideById=new HashMap<>();JSONArray all=roadsideNodes();
                if(all!=null)for(int i=0;i<all.length();i++){JSONArray r=all.getJSONArray(i);roadsideById.put(r.getLong(0),r.optJSONObject(3));}}
            return roadsideById.get(node);
        }
        private Map<Long,JSONObject> roadTags;
        JSONObject roadTags(long way)throws JSONException{
            if(roadTags==null){roadTags=new HashMap<>();JSONArray all=features();for(int i=0;i<all.length();i++){JSONArray f=all.getJSONArray(i);roadTags.put(f.getLong(0),f.getJSONObject(1));}}
            return roadTags.get(way);
        }
        private Node[] latitudeIndex;
        Node[] latitudeIndex(){
            if(latitudeIndex==null){latitudeIndex=nodes.values().toArray(new Node[0]);Arrays.sort(latitudeIndex,Comparator.comparingDouble(n->n.point.lat));}
            return latitudeIndex;
        }
        int lowerLatitude(double latitude){Node[] a=latitudeIndex();int lo=0,hi=a.length;while(lo<hi){int mid=(lo+hi)>>>1;if(a[mid].point.lat<latitude)lo=mid+1;else hi=mid;}return lo;}
        PlacePrefixIndex placeIndex()throws Exception{
            if(placeIndex==null){
                JSONArray places=places();String[] names=new String[places.length()],postcodes=new String[names.length];
                for(int i=0;i<names.length;i++){if((i&255)==0)checkCancelled();JSONArray row=places.getJSONArray(i);names[i]=row.getString(0);postcodes[i]=row.length()>4?row.optString(4):null;}
                placeIndex=new PlacePrefixIndex(names,postcodes);
            }
            return placeIndex;
        }
        Tile(JSONObject data,String key)throws Exception{
            this(data.getJSONArray("nodes"),new Lazy(data.getJSONArray("features")),new Lazy(data.getJSONArray("places")),new Lazy(data.optJSONArray("roadside_nodes"),6000),new Lazy(data.optJSONArray("enforcement"),1000),key);
        }
        /** Decoded JSON text: only the nodes are parsed now. Falls back to a full parse for anything unusual. */
        static Tile fromText(byte[] text,String key)throws Exception{
            Map<String,int[]> top=splitTop(text);
            if(top==null||!top.containsKey("nodes")||!top.containsKey("features")||!top.containsKey("places"))return new Tile(new JSONObject(new String(text,java.nio.charset.StandardCharsets.UTF_8)),key);
            int[] nr=top.get("nodes");List<Node> fast=NodeText.parse(text,nr[0],nr[1],key);
            if(fast!=null)return new Tile(fast,new Lazy(slice(text,top.get("features")),-1),new Lazy(slice(text,top.get("places")),-1),
                top.containsKey("roadside_nodes")?new Lazy(slice(text,top.get("roadside_nodes")),6000):new Lazy((JSONArray)null,6000),
                top.containsKey("enforcement")?new Lazy(slice(text,top.get("enforcement")),1000):new Lazy((JSONArray)null,1000),key);
            return new Tile(new JSONArray(slice(text,nr)),new Lazy(slice(text,top.get("features")),-1),new Lazy(slice(text,top.get("places")),-1),
                top.containsKey("roadside_nodes")?new Lazy(slice(text,top.get("roadside_nodes")),6000):new Lazy((JSONArray)null,6000),
                top.containsKey("enforcement")?new Lazy(slice(text,top.get("enforcement")),1000):new Lazy((JSONArray)null,1000),key);
        }
        private Tile(List<Node> list,Lazy features,Lazy places,Lazy roadside,Lazy enforcement,String key)throws Exception{
            if(list.size()>MAX_NODES)throw new IOException("Tile graph exceeds pilot bounds");
            for(Node n:list)if(!key.equals(DmTileEngine.key(n.point.lat,n.point.lon))||nodes.put(n.id,n)!=null)throw new IOException("Wrong tile node");
            this.features=features;this.places=places;roadsideNodes=roadside;this.enforcement=enforcement;
        }
        private Tile(JSONArray a,Lazy features,Lazy places,Lazy roadside,Lazy enforcement,String key)throws Exception{
            if(a.length()>MAX_NODES)throw new IOException("Tile graph exceeds pilot bounds");
            for(int i=0;i<a.length();i++){Node n=new Node(a.getJSONArray(i),key);if(!key.equals(DmTileEngine.key(n.point.lat,n.point.lon))||nodes.put(n.id,n)!=null)throw new IOException("Wrong tile node");}
            this.features=features;this.places=places;roadsideNodes=roadside;this.enforcement=enforcement;
        }
    }
    /** A JSON array parsed on first use. A limit above zero is the most rows allowed (checked when parsed). */
    static final class Lazy{
        private String text;private JSONArray value;private final int limit;
        Lazy(JSONArray v){this(v,-1);}
        Lazy(JSONArray v,int limit){value=v;this.limit=limit;}
        Lazy(String text,int limit){this.text=text;this.limit=limit;}
        interface Source{JSONArray build()throws JSONException;}
        private Source source;
        Lazy(Source source,int limit){this.source=source;this.limit=limit;}
        JSONArray get()throws JSONException{
            if(value==null&&text!=null){value=new JSONArray(text);text=null;}
            if(value==null&&source!=null){value=source.build();source=null;}
            if(value!=null&&limit>0&&value.length()>limit)throw new JSONException("Road intelligence exceeds cell budget");
            return value;
        }
    }
    private static String slice(byte[] b,int[] r){return new String(b,r[0],r[1]-r[0],java.nio.charset.StandardCharsets.UTF_8);}
    /** Byte ranges of the values of a JSON object's top-level keys, without building any objects; null when the text is not a plain object. */
    static Map<String,int[]> splitTop(byte[] b){
        int n=b.length,i=0;while(i<n&&b[i]<=' ')i++;
        if(i>=n||b[i]!='{')return null;i++;
        Map<String,int[]> out=new HashMap<>();
        while(true){
            while(i<n&&b[i]<=' ')i++;
            if(i>=n)return null;
            if(b[i]=='}')return out;
            if(b[i]==',')i++;
            while(i<n&&b[i]<=' ')i++;
            if(i>=n||b[i]!='"')return null;
            int ks=++i;while(i<n&&b[i]!='"'){if(b[i]=='\\')return null;i++;}
            if(i>=n)return null;String key=new String(b,ks,i-ks,java.nio.charset.StandardCharsets.UTF_8);i++;
            while(i<n&&b[i]<=' ')i++;
            if(i>=n||b[i]!=':')return null;i++;
            while(i<n&&b[i]<=' ')i++;
            int start=i,depth=0;boolean str=false;
            for(;i<n;i++){
                byte c=b[i];
                if(str){if(c=='\\')i++;else if(c=='"')str=false;continue;}
                if(c=='"')str=true;else if(c=='['||c=='{')depth++;else if(c==']'||c=='}'){if(depth==0)break;depth--;}else if(c==','&&depth==0)break;
            }
            if(i>=n||str||depth!=0)return null;
            int end=i;while(end>start&&b[end-1]<=' ')end--;
            out.put(key,new int[]{start,end});
        }
    }
    private Tile load(String k)throws Exception{
        checkCancelled();
        Tile old=cache.get(k);if(old!=null)return old;
        java.lang.ref.SoftReference<Tile> soft=kept.remove(k);Tile reused=soft==null?null:soft.get();
        if(reused!=null){putCache(k,reused);return reused;}
        Tile t=parts!=null?mergeParts(k):fromVerified(k);
        putCache(k,t);return t;
    }
    private Tile fromVerified(String k)throws Exception{
        byte[] decoded=decodeBytes(k);
        return binaryRouting?new Tile(BinaryRoutingTile.decode(decoded),k):Tile.fromText(decoded,k);
    }
    /** Reads, verifies the checksum of and gunzips one tile of this (single-pack) engine. */
    private byte[] decodeBytes(String k)throws Exception{
        JSONObject meta=catalog.optJSONObject(k);if(meta==null)throw new CoverageException("Road data outside downloaded coverage");
        if(!k.matches("-?[0-9]+_-?[0-9]+")||!(k+".dmt.gz").equals(meta.getString("name")))throw new IOException("Unsafe tile name");
        int bytes=meta.getInt("bytes");if(bytes<=0||bytes>8_000_000)throw new IOException("Oversized tile");
        byte[] raw=read(source.open(meta.getString("name")),bytes);
        String expected=meta.getString("sha256");
        // Verify the exact bytes on every storage reload, not just a previously seen expected digest.
        if(raw.length!=bytes||!sha(raw).equals(expected))throw new IOException("Tile checksum mismatch");
        byte[] decoded=read(new GZIPInputStream(new ByteArrayInputStream(raw)),24_000_000);
        return decoded;
    }
    private void putCache(String k,Tile t)throws CoverageException{
        if(cache.size()>=MAX_TILES){Iterator<Map.Entry<String,Tile>> it=cache.entrySet().iterator();boolean removed=false;
            while(it.hasNext()){Map.Entry<String,Tile> e=it.next();if(!pinned.contains(e.getKey())){keep(e.getKey(),e.getValue());it.remove();removed=true;break;}}
            if(!removed)throw new CoverageException("Pilot cache limit");}
        cache.put(k,t);
    }
    /** Route scans (intelligence, tags, legal turns, junctions) and the next reroute reuse tiles already parsed.
     *  A parsed tile is large: holding even 4 firmly ran the test phone's 192 MB heap out of memory. So after each
     *  call the tiles are only softly held: Android frees them before it would run out of memory, in any engine,
     *  and otherwise the next call reuses them instead of re-reading and parsing the file. */
    static final int KEEP_MAX=12;
    private final LinkedHashMap<String,java.lang.ref.SoftReference<Tile>> kept=new LinkedHashMap<String,java.lang.ref.SoftReference<Tile>>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,java.lang.ref.SoftReference<Tile>> e){return size()>KEEP_MAX;}
    };
    private void keep(String k,Tile t){kept.put(k,new java.lang.ref.SoftReference<>(t));}
    private void trimCache(){
        Iterator<Map.Entry<String,Tile>> it=cache.entrySet().iterator();
        while(it.hasNext()){Map.Entry<String,Tile> e=it.next();if(!pinned.contains(e.getKey())){keep(e.getKey(),e.getValue());it.remove();}}
    }
    /** Drops every parsed tile (the system is short of memory). */
    public synchronized void releaseMemory(){pinned.clear();cache.clear();kept.clear();}
    /** Cells whose square overlaps the bounds {west,south,east,north}, widened by padDegrees, that exist in this map. */
    Set<String> cellsCovering(double[] bounds,double padDegrees){
        Set<String> out=new TreeSet<>();
        int y0=Math.floorDiv((int)Math.round((bounds[1]-padDegrees)*1e6),CELL),y1=Math.floorDiv((int)Math.round((bounds[3]+padDegrees)*1e6),CELL);
        int x0=Math.floorDiv((int)Math.round((bounds[0]-padDegrees)*1e6),CELL),x1=Math.floorDiv((int)Math.round((bounds[2]+padDegrees)*1e6),CELL);
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){String k=y+"_"+x;if(catalog.has(k))out.add(k);}
        return out;
    }
    /** Ways are stored in every cell that holds one of their nodes; this pad catches a way whose nodes all lie just
     *  outside the bounds' cells but whose box still crosses the bounds. */
    static final double FEATURE_PAD_DEGREES=.01;
    public synchronized void retainJourney(Set<String> cells)throws Exception{
        if(cells.size()>MAX_TILES)throw new CoverageException("Journey exceeds pilot cache");
        Set<String> prior=new HashSet<>(pinned);pinned.clear();
        try{for(String k:cells){load(k);pinned.add(k);}}catch(Exception e){pinned.clear();pinned.addAll(prior);throw e;}
    }
    public int cachedTiles(){return cache.size();}
    public DmCellPlanner.Coverage coverage(Route route,double radiusKm,long budget)throws Exception{return planner.coverage(route.points,route.cells,radiusKm,budget);}
    private Node nearest(GeoMath.Point p,Set<String> allowed,boolean origin)throws Exception{return nearest(p,allowed,origin,Double.NaN);}
    /** Bearings from a junction to the far end of each of its usable exits. */
    private double[] exitBearings(Node n,Set<String> allowed,RoutePreferences preferences)throws Exception{
        List<Double> out=new ArrayList<>();
        n.parse();
        for(int i=0;i<n.eId.length;i++){
            String cell=n.eCell[i];
            if((allowed!=null&&!allowed.contains(cell))||!catalog.has(cell)||preferences.any()&&!edgeAllowed(load(n.cell),n.eWay[i],preferences))continue;
            Node far=load(cell).nodes.get(n.eDst[i]);if(far==null)continue;
            out.add(GeoMath.bearingDegrees(n.point,far.point));
        }
        double[] r=new double[out.size()];for(int i=0;i<r.length;i++)r[i]=out.get(i);return r;
    }
    private Node nearest(GeoMath.Point p,Set<String> allowed,boolean origin,double travelBearing)throws Exception{
        return nearestCandidates(p,allowed,origin,travelBearing,1).get(0);
    }
    /**
     * Up to {@code max} junctions within 350 m, best first. Several are returned because the nearest
     * one can sit in a small isolated pocket of the road graph that cannot reach anything else.
     */
    private List<Node> nearestCandidates(GeoMath.Point p,Set<String> allowed,boolean origin,double travelBearing,int max)throws Exception{
        return nearestCandidates(p,allowed,origin,travelBearing,max,RoutePreferences.NONE);
    }
    private List<Node> nearestCandidates(GeoMath.Point p,Set<String> allowed,boolean origin,double travelBearing,int max,RoutePreferences preferences)throws Exception{
        List<Node> out=new ArrayList<>();
        for(Object[] f:scoredCandidates(p,allowed,origin,travelBearing,max,preferences))out.add((Node)f[1]);
        return out;
    }
    /** Candidate junctions as {score in metres, Node}, best first: distance, plus a heading penalty for a moving car. */
    private List<Object[]> scoredCandidates(GeoMath.Point p,Set<String> allowed,boolean origin,double travelBearing,int max,RoutePreferences preferences)throws Exception{
        int y=Math.floorDiv((int)Math.round(p.lat*1e6),CELL),x=Math.floorDiv((int)Math.round(p.lon*1e6),CELL);
        if(!catalog.has(key(p.lat,p.lon))||(allowed!=null&&!allowed.contains(key(p.lat,p.lon))))throw new CoverageException("Position outside pilot map");
        Map<String,Tile> nearby=new HashMap<>();
        for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++){
            String k=(y+dy)+"_"+(x+dx);if(!catalog.has(k)||(allowed!=null&&!allowed.contains(k)))continue;
            nearby.put(k,load(k));
        }
        Set<Long> incoming=new HashSet<>();
        if(!origin)for(Tile tile:nearby.values())for(Node n:tile.nodes.values()){
            n.parse();
            for(int i=0;i<n.eId.length;i++)if(nearby.containsKey(n.eCell[i])&&edgeAllowed(tile,n.eWay[i],preferences))incoming.add(n.eDst[i]);
        }
        List<Object[]> found=new ArrayList<>();   // {score, node}
        for(Tile tile:nearby.values()){
            double delta=SNAP_RADIUS_METRES/110000.0;
            Node[] sorted=tile.latitudeIndex();
            for(int candidate=tile.lowerLatitude(p.lat-delta);candidate<sorted.length&&sorted[candidate].point.lat<=p.lat+delta;candidate++){
            Node n=sorted[candidate];checkCancelled();
            if(origin){
                boolean hasExit=false;n.parse();for(int i=0;i<n.eId.length;i++){if((allowed==null||allowed.contains(n.eCell[i]))&&edgeAllowed(tile,n.eWay[i],preferences)){hasExit=true;break;}}
                if(!hasExit)continue;
            }else if(!incoming.contains(n.id))continue;
            double d=GeoMath.distance(p,n.point);if(d>=SNAP_RADIUS_METRES)continue;double score=d;
            if(origin&&Double.isFinite(travelBearing))score+=StartSnap.penaltyMetres(travelBearing,exitBearings(n,allowed,preferences))
                    +StartSnap.positionPenaltyMetres(travelBearing,GeoMath.bearingDegrees(p,n.point),d);
            if(score<SNAP_RADIUS_METRES)found.add(new Object[]{score,n});
            }
        }
        found.sort((u,v)->{int c=Double.compare((Double)u[0],(Double)v[0]);return c!=0?c:Long.compare(((Node)u[1]).id,((Node)v[1]).id);});
        List<Object[]> out=new ArrayList<>(found.subList(0,Math.min(max,found.size())));
        if(out.isEmpty())throw new CoverageException("No eligible directed road node nearby");
        return out;
    }
    private boolean edgeAllowed(Tile tile,long way,RoutePreferences preferences)throws Exception{
        if(!preferences.any())return true;
        JSONObject tags=tile.roadTags(way);
        if(tags==null)throw new RoutePreferences.UnavailableException();
        return preferences.allows(tags.optString("highway"),tags.optString("route"),tags.optString("surface"),tags.optString("tracktype"),tags.optString("toll"));
    }
    /** Road-use penalty per way (service roads, bus streets), read from its tags once. See {@link RoadUsePenalty}. */
    private final Map<Long,double[]> roadUseCache=new java.util.concurrent.ConcurrentHashMap<>();
    private double searchSeconds(String cell,long way,double seconds,double metres)throws Exception{
        double[] p=roadUseCache.get(way);
        if(p==null){p=RoadUsePenalty.profile(load(cell).roadTags(way));roadUseCache.put(way,p);}
        return RoadUsePenalty.apply(p,seconds,metres);
    }
    /** Search cost of passing through a junction node: a traffic signal, signalled crossing or zebra costs its
     *  {@link RouteDelays} seconds, so a route past twice as many signals loses to an equally quick one with fewer. */
    private double nodeSearchSeconds(Node node)throws Exception{
        return RouteDelays.seconds(RouteDelays.kind(load(node.cell).roadsideTags(node.id)));
    }
    /** Adds {@link RouteDelays} to the real travel seconds along the found path. Shown ETA only: the search is done. */
    private void addJunctionDelays(State end)throws Exception{
        List<State> path=new ArrayList<>();for(State s=end;s!=null;s=s.parent)path.add(s);Collections.reverse(path);
        double extra=0,groupStart=-1e9,lastZebra=-1e9;int groupKind=RouteDelays.NONE;
        for(int i=0;i<path.size();i++){
            State s=path.get(i);s.real+=extra;
            if(i==0||i==path.size()-1)continue;
            double delay=0;
            int kind=RouteDelays.kind(load(s.node.cell).roadsideTags(s.node.id));
            boolean signalled=kind==RouteDelays.SIGNAL||kind==RouteDelays.CROSSING_SIGNAL;
            if(signalled){
                if(s.distance-groupStart>RouteDelays.MERGE_METRES){delay+=RouteDelays.seconds(kind);groupStart=s.distance;groupKind=kind;}
                else if(kind==RouteDelays.SIGNAL&&groupKind==RouteDelays.CROSSING_SIGNAL){delay+=RouteDelays.SIGNAL_SECONDS-RouteDelays.CROSSING_SIGNAL_SECONDS;groupKind=kind;}
            }else if(kind==RouteDelays.ZEBRA&&s.distance-lastZebra>RouteDelays.MERGE_METRES){delay+=RouteDelays.ZEBRA_SECONDS;lastZebra=s.distance;}
            if(s.way!=path.get(i+1).way){
                State before=path.get(i-1),after=path.get(i+1);
                for(int j=i-1;j>0&&s.distance-path.get(j).distance<RouteDelays.TURN_ARM_METRES;j--)before=path.get(j-1);
                for(int j=i+1;j<path.size()-1&&path.get(j).distance-s.distance<RouteDelays.TURN_ARM_METRES;j++)after=path.get(j+1);
                delay+=RouteDelays.turnSeconds(TurnPenalty.turnDegrees(before.node.point,s.node.point,after.node.point));
            }
            extra+=delay;
        }
    }
    static final double SNAP_RADIUS_METRES=350;
    /** Junctions tried at each end before giving up; the nearest can be in an isolated pocket. */
    /** Nearest junctions tried at each end, by rank. A start or finish inside a pocket a car cannot leave (a road closed to
     *  motor vehicles on the only way out) has many dead junctions nearer than the first one a car can use; the ladder
     *  found 3 of 30 rung-3 pairs with 45+ of them. Searches that run out of road are remembered so a pocket costs one search. */
    static final int START_CANDIDATES=80,END_CANDIDATES=80,MAX_ATTEMPTS=40;
    static final class State{
        final Node node;final long edge,way,prev;final double cost,distance,priority;final State parent;
        /** Real travel seconds along this path. cost may also include search-only penalties and is not shown to the driver. */
        double real;
        State(Node n,long e,long w,long p,double c,double d,double f,State prevState){node=n;edge=e;way=w;prev=p;cost=c;distance=d;priority=f;parent=prevState;}
    }
    public static final class Route{
        public final List<GeoMath.Point> points;public final List<Long> ways,nodeIds,edgeIds;public final List<Double> elapsedSeconds;public final Set<String> cells;public final double metres,seconds;public final int expansions;public final long ms;
        Route(State end,int count,long elapsed){List<Double> times=new ArrayList<>();List<GeoMath.Point> p=new ArrayList<>();List<Long>w=new ArrayList<>(),n=new ArrayList<>(),e=new ArrayList<>();Set<String> c=new HashSet<>();metres=end.distance;seconds=end.real;expansions=count;ms=elapsed;
            for(State s=end;s!=null;s=s.parent){times.add(s.real);p.add(s.node.point);n.add(s.node.id);c.add(s.node.cell);if(s.edge!=0){w.add(s.way);e.add(s.edge);}}Collections.reverse(times);elapsedSeconds=Collections.unmodifiableList(times);Collections.reverse(p);Collections.reverse(w);Collections.reverse(n);Collections.reverse(e);points=Collections.unmodifiableList(p);ways=Collections.unmodifiableList(w);nodeIds=Collections.unmodifiableList(n);edgeIds=Collections.unmodifiableList(e);cells=Collections.unmodifiableSet(c);}
    }
    /** Global turn rules by way, read out of the JSON once. */
    private final Map<Long,List<long[]>> globalRuleCache=new java.util.concurrent.ConcurrentHashMap<>();
    private List<long[]> rules(State s)throws JSONException{
        List<long[]> g=globalRuleCache.get(s.way);
        if(g==null){
            g=new ArrayList<>();JSONArray a=globalRules.optJSONArray(Long.toString(s.way));
            if(a!=null)for(int i=0;i<a.length();i++){JSONArray r=a.getJSONArray(i);g.add(new long[]{r.getLong(0),r.getLong(1)});}
            if(g.isEmpty())g=Collections.emptyList();
            globalRuleCache.put(s.way,g);
        }
        s.node.parse();
        List<long[]> out=null;
        for(long[] r:s.node.nRules)if(r[0]==s.way){if(out==null)out=new ArrayList<>(g);out.add(new long[]{r[1],r[2]});}
        return out!=null?out:g;
    }
    public Route route(GeoMath.Point start,GeoMath.Point finish)throws Exception{return route(start,finish,null);}
    public Route route(GeoMath.Point start,GeoMath.Point finish,Set<String> allowed)throws Exception{return route(start,finish,allowed,Double.NaN,null);}
    /** @param travelBearing car heading to prefer a start junction ahead of the car, or NaN
     *  @param penalisedWays ways made more expensive to find a different alternative, or null */
    public synchronized Route route(GeoMath.Point start,GeoMath.Point finish,Set<String> allowed,double travelBearing,Set<Long> penalisedWays)throws Exception{
        return route(start,finish,allowed,travelBearing,penalisedWays,RoutePreferences.NONE);
    }
    public synchronized Route route(GeoMath.Point start,GeoMath.Point finish,Set<String> allowed,double travelBearing,Set<Long> penalisedWays,RoutePreferences preferences)throws Exception{
        Objects.requireNonNull(preferences,"Route preferences");
        long began=SystemClock.elapsedRealtime();
        List<Object[]> starts=scoredCandidates(start,allowed,true,travelBearing,START_CANDIDATES,preferences),ends=scoredCandidates(finish,allowed,false,Double.NaN,END_CANDIDATES,preferences);
        // Try the cheapest snaps first: the start counts double (it is a real position on a road, the finish a chosen
        // point), so the first pair is always the nearest start with the nearest finish. If one end sits in a pocket cars
        // cannot leave, the next nearest junction that can be used is taken, never a start moved into another network.
        List<double[]> pairs=new ArrayList<>();
        for(int i=0;i<starts.size();i++)for(int j=0;j<ends.size();j++)pairs.add(new double[]{2*(Double)starts.get(i)[0]+(Double)ends.get(j)[0],i,j});
        pairs.sort((u,v)->{int c=Double.compare(u[0],v[0]);if(c!=0)return c;c=Double.compare(u[1],v[1]);return c!=0?c:Double.compare(u[2],v[2]);});
        IOException lastFailure=null;int attempts=0;List<Set<Long>> exhausted=new ArrayList<>();
        for(double[] pair:pairs){
            if(attempts>=MAX_ATTEMPTS)break;
            if(SystemClock.elapsedRealtime()-began>=25000)throw lastFailure!=null?lastFailure:new CoverageException("No connected route inside pilot limits");
            Node a=(Node)starts.get((int)pair[1])[1],b=(Node)ends.get((int)pair[2])[1];if(a.id==b.id)continue;
            // An earlier search from a junction that reaches a also ran out of road without reaching b: skip.
            boolean doomed=false;for(Set<Long> reach:exhausted)if(reach.contains(a.id)&&!reach.contains(b.id)){doomed=true;break;}
            if(doomed)continue;
            attempts++;
            try{return searchRoute(a,b,allowed,penalisedWays,began,travelBearing,preferences);}
            catch(ExhaustedException out){lastFailure=new CoverageException(out.getMessage());exhausted.add(out.reach);}
            catch(CoverageException noPath){lastFailure=noPath;}
        }
        if(lastFailure==null)throw new IOException("Same snapped junction");
        throw lastFailure;
    }
    private Route searchRoute(Node a,Node b,Set<String> allowed,Set<Long> penalisedWays,long began,double travelBearing,RoutePreferences preferences)throws Exception{
        Map<String,Long> lower=planner.lowerBounds(b.cell);
        PriorityQueue<State> q=new PriorityQueue<>(Comparator.comparingDouble(s->s.priority));LongCostTable best=new LongCostTable();
        q.add(new State(a,0,0,0,0,0,0,null));best.put(0L,0.0);int count=0;Set<Long> visited=new HashSet<>();
        while(!q.isEmpty()&&count<MAX_NODES&&best.size()<180000&&q.size()<160000&&SystemClock.elapsedRealtime()-began<25000){
            checkCancelled();
            State s=q.poll();if(s.cost>best.getOrDefault(s.edge,Double.POSITIVE_INFINITY)+1e-7)continue;
            visited.add(s.node.id);
            if(s.node.id==b.id){android.util.Log.i("DriveMateRoute","search "+count+" junctions, "+(SystemClock.elapsedRealtime()-began)+" ms");addJunctionDelays(s);return new Route(s,count,SystemClock.elapsedRealtime()-began);}
            count++;List<long[]> rs=rules(s);
            Node here=s.node;here.parse();
            double nodeDelay=s.parent!=null?nodeSearchSeconds(here):0;
            for(int i=0;i<here.eId.length;i++){
                long id=here.eId[i],dst=here.eDst[i],way=here.eWay[i];
                if(preferences.any()&&!edgeAllowed(load(here.cell),way,preferences))continue;
                if(s.edge!=0&&!LocalRoutingPilot.allowed(s.prev,dst,way,rs))continue;
                double length=here.eLen[i],seconds=here.eSec[i];if(length<=0||seconds<=0)throw new IOException("Invalid edge");
                double cost=s.cost+(s.parent!=null?nodeDelay:0)+searchSeconds(here.cell,way,seconds,length)*(penalisedWays!=null&&penalisedWays.contains(way)?AlternativeRoutes.PENALTY_FACTOR:1.0);if(cost+1e-7>=best.getOrDefault(id,Double.POSITIVE_INFINITY))continue;
                String nextCell=here.eCell[i];if(allowed!=null&&!allowed.contains(nextCell))continue;
                Node next=load(nextCell).nodes.get(dst);if(next==null)throw new IOException("Broken cross-tile connection");
                if(s.parent==null&&!StartSnap.allowsDeparture(travelBearing,GeoMath.bearingDegrees(here.point,next.point)))continue;
                if(s.parent!=null)cost+=TurnPenalty.seconds(s.parent.node.point,s.node.point,next.point);
                if(cost+1e-7>=best.getOrDefault(id,Double.POSITIVE_INFINITY))continue;
                best.put(id,cost);State ns=new State(next,id,way,s.node.id,cost,s.distance+length,cost+Math.max(GeoMath.distance(next.point,b.point)*3.6/HEURISTIC_KMH,lower.getOrDefault(next.cell,0L)/1000.0),s);ns.real=s.real+seconds;q.add(ns);
            }
        }
        if(q.isEmpty())throw new ExhaustedException(visited);
        throw new CoverageException("No connected route inside pilot limits");
    }
    public synchronized List<JSONArray> search(String query,Set<String> cells)throws Exception{return search(query,cells,20);}
    /** Best matches first within each cell (see {@link PlacePrefixIndex#findRanked}), at most {@code limit} in total. */
    synchronized List<JSONArray> search(String query,Set<String> cells,int limit)throws Exception{
        String q=query.trim().toLowerCase(Locale.ROOT);List<JSONArray> out=new ArrayList<>();
        if(q.length()<2)return out;
        for(String k:new TreeSet<>(cells)){
            checkCancelled();
            if(out.size()>=limit)break;
            Tile tile=load(k);
            for(int i:tile.placeIndex().findRanked(q,limit-out.size()))out.add(tile.places().getJSONArray(i));
        }
        return out;
    }
    public synchronized List<JSONArray> features(Set<String> cells)throws Exception{
        Map<Long,JSONArray> out=new LinkedHashMap<>();for(String k:new TreeSet<>(cells)){JSONArray a=load(k).features();for(int i=0;i<a.length();i++){JSONArray row=a.getJSONArray(i);out.put(row.getLong(0),row);}}return new ArrayList<>(out.values());
    }
    /** Display-only bounded scan. Release graph and unrelated tile JSON before converting to GPU features.
     * Complete original ways are retained, never simplified or clipped to the viewport. */
    synchronized List<JSONArray> boundedFeatures(Set<String> cells,double[] bounds,Set<Long> required,boolean buildingsOnly,
                                    int maxFeatures,int maxVertices)throws Exception{
        return boundedFeatures(cells,bounds,required,null,buildingsOnly,maxFeatures,maxVertices);
    }
    /** @param requiredCells cells holding the required ways (a route's cells), or null when unknown. Only cells under
     *  the bounds and the required cells are read: reading every cell of the region for a small area was most of the
     *  time spent preparing a route or the free-drive road picture. */
    synchronized List<JSONArray> boundedFeatures(Set<String> cells,double[] bounds,Set<Long> required,Set<String> requiredCells,
                                    boolean buildingsOnly,int maxFeatures,int maxVertices)throws Exception{
        Set<String> use=new TreeSet<>();
        if(requiredCells==null&&!required.isEmpty())use.addAll(cells);
        else{
            if(bounds!=null)use.addAll(cellsCovering(bounds,FEATURE_PAD_DEGREES));
            if(requiredCells!=null)use.addAll(requiredCells);
            use.retainAll(cells);
        }
        Map<Long,JSONArray> result=new LinkedHashMap<>();int vertices=0;
        try{
            for(String k:use){
                JSONArray rows=load(k).features();
                for(int i=0;i<rows.length();i++){
                    JSONArray row=rows.getJSONArray(i);long id=row.getLong(0);
                    if(result.containsKey(id))continue;
                    JSONObject tags=row.getJSONObject(1);
                    if(buildingsOnly&&(!tags.has("building")||"no".equals(tags.optString("building"))))continue;
                    JSONArray coords=row.getJSONArray(2);
                    boolean mandatory=required.contains(id);
                    if(!mandatory&&(bounds==null||!intersects(coords,bounds)))continue;
                    if(coords.length()>maxVertices-vertices||result.size()>=maxFeatures)
                        throw new CoverageException("Display region exceeds bounded geometry budget");
                    result.put(id,row);vertices+=coords.length();
                }
                trimCache();
            }
            if(!result.keySet().containsAll(required))throw new CoverageException("Route way outside available display region");
            return new ArrayList<>(result.values());
        }finally{trimCache();}
    }
    static boolean intersects(JSONArray coords,double[] bounds)throws JSONException{
        double west=180,east=-180,south=90,north=-90;
        for(int i=0;i<coords.length();i++){
            JSONArray p=coords.getJSONArray(i);double y=p.getInt(0)/1e6,x=p.getInt(1)/1e6;
            west=Math.min(west,x);east=Math.max(east,x);south=Math.min(south,y);north=Math.max(north,y);
        }
        return coords.length()>0&&west<=bounds[2]&&east>=bounds[0]&&south<=bounds[3]&&north>=bounds[1];
    }
    /** Optional exact source records: deduplicate by original OSM identity, never nearest pixels. */
    synchronized NativeRouteIntelligence.Result routeIntelligence(Route route)throws Exception{
        Map<Long,JSONArray> nodes=new HashMap<>(),relations=new HashMap<>();
        
        try{
            for(String key:new TreeSet<>(route.cells)){
                Tile t=load(key);collectIntelligence(t.roadsideNodes(),nodes,6000);collectIntelligence(t.enforcement(),relations,1000);
            }
            return NativeRouteIntelligence.match(route.points,route.nodeIds,route.ways,new JSONArray(nodes.values()),new JSONArray(relations.values()));
        }finally{trimCache();}
    }
    /** Mapped speed-camera node rows [id,lat_e6,lon_e6,tags] inside bounds {west,south,east,north}; tiles outside the pack are skipped. */
    synchronized List<JSONArray> speedCameras(double[] bounds)throws Exception{
        List<JSONArray> out=new ArrayList<>();Set<Long> seen=new HashSet<>();
        try{
            Set<String> have=keys();
            int latLo=Math.floorDiv((int)Math.round(bounds[1]*1e6),CELL),latHi=Math.floorDiv((int)Math.round(bounds[3]*1e6),CELL);
            int lonLo=Math.floorDiv((int)Math.round(bounds[0]*1e6),CELL),lonHi=Math.floorDiv((int)Math.round(bounds[2]*1e6),CELL);
            for(int la=latLo;la<=latHi;la++)for(int lo=lonLo;lo<=lonHi;lo++){
                String k=la+"_"+lo;if(!have.contains(k))continue;
                JSONArray rows=load(k).roadsideNodes();if(rows==null)continue;
                for(int i=0;i<rows.length();i++){
                    JSONArray r=rows.getJSONArray(i);JSONObject t=r.optJSONObject(3);
                    if(t==null||!"speed_camera".equals(t.optString("highway")))continue;
                    double y=r.getLong(1)/1e6,x=r.getLong(2)/1e6;
                    if(x<bounds[0]||x>bounds[2]||y<bounds[1]||y>bounds[3]||!seen.add(r.getLong(0)))continue;
                    out.add(r);
                }
            }
            return out;
        }finally{trimCache();}
    }
    private static void collectIntelligence(JSONArray input,Map<Long,JSONArray> out,int max)throws Exception{
        if(input==null)return;
        for(int i=0;i<input.length();i++){JSONArray row=input.getJSONArray(i);long id=row.getLong(0);JSONArray previous=out.putIfAbsent(id,row);
            if(previous!=null&&!previous.toString().equals(row.toString()))throw new IOException("Conflicting source intelligence");
            if(out.size()>max)throw new IOException("Route intelligence exceeds budget");}
    }
    /** Tags and legal outgoing choices for the actual directed route, not a proximity guess. */
    synchronized Map<Long,JSONObject> routeTags(Route route)throws Exception{
        Set<Long> required=new HashSet<>(route.ways);Map<Long,JSONObject> out=new HashMap<>();
        
        try{
            for(String key:new TreeSet<>(route.cells)){
                JSONArray rows=load(key).features();
                for(int i=0;i<rows.length();i++){
                    JSONArray row=rows.getJSONArray(i);long id=row.getLong(0);
                    if(required.contains(id))out.put(id,row.getJSONObject(1));
                }
                
            }
            if(!out.keySet().containsAll(required))throw new CoverageException("Missing exact route way tags");
            return out;
        }finally{trimCache();}
    }
    synchronized int[] legalChoices(Route route)throws Exception{
        int[] count=new int[route.points.size()];
        try{
            for(int i=1;i<route.points.size()-1;i++){
                GeoMath.Point p=route.points.get(i);Node n=load(key(p.lat,p.lon)).nodes.get(route.nodeIds.get(i));
                if(n==null)throw new CoverageException("Missing route junction");
                State state=new State(n,route.edgeIds.get(i-1),route.ways.get(i-1),route.nodeIds.get(i-1),0,0,0,null);
                List<long[]> restrictions=rules(state);Set<Long> exits=new HashSet<>();boolean actual=false;
                n.parse();
                for(int j=0;j<n.eId.length;j++){
                    long dst=n.eDst[j],way=n.eWay[j];
                    if(LocalRoutingPilot.allowed(state.prev,dst,way,restrictions)){
                        exits.add(dst);if(n.eId[j]==route.edgeIds.get(i))actual=true;
                    }
                }
                if(!actual)throw new CoverageException("Route turn no longer permitted");
                count[i]=exits.size();
            }
            return count;
        }finally{trimCache();}
    }
    /**
     * Per route node: how many other legal exits are ordinary roads (for roundabout exit
     * counts) and whether a real road forks off to the left or right. Ways the engine
     * cannot classify set {@code unknownExit}, which suppresses an exit count.
     */
    synchronized JunctionDetail[] junctionDetails(Route route)throws Exception{
        int n=route.points.size();JunctionDetail[] out=new JunctionDetail[n];
        // Pass 1: gather other legal exits at each interior node and the ways they use.
        class Alt{final long way;final double bearing;Alt(long w,double b){way=w;bearing=b;}}
        List<List<Alt>> alts=new ArrayList<>();Set<Long> wanted=new HashSet<>();Set<String> cells=new TreeSet<>(route.cells);
        double[] routeBearing=new double[n];
        // An exit whose road could not be loaded is unknown, never silently skipped (it would undercount).
        boolean[] unknownAt=new boolean[n];
        try{
            for(int i=0;i<n;i++)alts.add(new ArrayList<>());
            for(int i=1;i<n-1;i++){
                GeoMath.Point p=route.points.get(i);Node node=load(key(p.lat,p.lon)).nodes.get(route.nodeIds.get(i));
                if(node==null)throw new CoverageException("Missing route junction");
                routeBearing[i]=GeoMath.bearingDegrees(p,route.points.get(i+1));
                State state=new State(node,route.edgeIds.get(i-1),route.ways.get(i-1),route.nodeIds.get(i-1),0,0,0,null);
                List<long[]> restrictions=rules(state);
                node.parse();
                for(int j=0;j<node.eId.length;j++){
                    long dst=node.eDst[j],way=node.eWay[j];
                    if(node.eId[j]==route.edgeIds.get(i))continue;
                    if(!LocalRoutingPilot.allowed(state.prev,dst,way,restrictions))continue;
                    String cell=node.eCell[j];if(!catalog.has(cell)){unknownAt[i]=true;continue;}
                    Node far=load(cell).nodes.get(dst);if(far==null){unknownAt[i]=true;continue;}
                    alts.get(i).add(new Alt(way,GeoMath.bearingDegrees(node.point,far.point)));wanted.add(way);cells.add(cell);
                }
            }
            // Pass 2: highway class of every other way, from the cells involved.
            Map<Long,String> classes=new HashMap<>();
            // Motorway carriageways that end at a point (keyed by its 1e-6 degree coordinates): the main road a
            // slip road joins. Their lane count tells a merge from a lane gain.
            Map<String,int[]> motorwayEnds=new HashMap<>();
            for(String cell:cells){
                if(!catalog.has(cell))continue;
                JSONArray rows=load(cell).features();
                for(int k=0;k<rows.length();k++){
                    JSONArray row=rows.getJSONArray(k);long id=row.getLong(0);
                    if(row.length()>2&&"motorway".equals(row.getJSONObject(1).optString("highway"))){
                        JSONArray coords=row.getJSONArray(2);
                        if(coords.length()>1){
                            JSONArray last=coords.getJSONArray(coords.length()-1);
                            int lanes=row.getJSONObject(1).optInt("lanes",0);
                            String end=last.getInt(0)+","+last.getInt(1);
                            int[] old=motorwayEnds.get(end);
                            // Two carriageways ending at one point: ambiguous, no lane count.
                            motorwayEnds.put(end,old==null?new int[]{lanes,(int)(id&0x7fffffff)}:new int[]{0,-1});
                        }
                    }
                    if(wanted.contains(id)){
                        JSONObject tags=row.getJSONObject(1);
                        boolean roundaboutWay="roundabout".equals(tags.optString("junction"))||"circular".equals(tags.optString("junction"));
                        classes.put(id,roundaboutWay?"roundabout":tags.optString("highway",""));
                    }
                }
            }
            for(int i=1;i<n-1;i++){
                int countable=0;boolean unknown=unknownAt[i],forkL=false,forkR=false,slipL=false,slipR=false;
                for(Alt a:alts.get(i)){
                    String cls=classes.get(a.way);
                    if(cls==null||cls.isEmpty()){unknown=true;continue;}
                    // Another roundabout way is not an exit; an ordinary road is; a driveway or path is ignored.
                    if(JunctionDetail.countableHighway(cls)){
                        countable++;
                        double rel=JunctionDetail.relative(routeBearing[i],a.bearing);
                        if(JunctionDetail.isFork(rel)){if(rel>0)forkR=true;else forkL=true;}
                        if(JunctionDetail.slipHighway(cls)&&Math.abs(rel)<=JunctionDetail.FORK_MAX_DEGREES){if(rel>0)slipR=true;else slipL=true;}
                    }else if(!"roundabout".equals(cls)&&!JunctionDetail.ignorableHighway(cls))unknown=true;
                }
                GeoMath.Point at=route.points.get(i);
                int[] main=motorwayEnds.get(Math.round(at.lat*1e6)+","+Math.round(at.lon*1e6));
                long inWay=route.ways.get(i-1),outWay=route.ways.get(i);
                int mainLanes=main==null||main[1]<0||main[1]==(int)(inWay&0x7fffffff)||main[1]==(int)(outWay&0x7fffffff)?0:main[0];
                out[i]=new JunctionDetail(countable,unknown,forkL,forkR,slipL,slipR,mainLanes);
            }
            return out;
        }finally{trimCache();}
    }
    /** Search one verified cell at a time, avoiding retaining the whole regional graph. */
    synchronized List<JSONArray> regionalSearch(String query)throws Exception{return regionalSearch(query,null);}
    synchronized List<JSONArray> regionalSearch(String query,GeoMath.Point near)throws Exception{
        ArrayList<JSONArray> rows=new ArrayList<>();Set<String> seen=new HashSet<>();
        try{
            for(String k:keys()){
                checkCancelled();
                for(JSONArray row:search(query,Collections.singleton(k),60)){
                    String identity=row.optString(0)+"|"+row.optInt(1)+"|"+row.optInt(2);
                    if(seen.add(identity))rows.add(row);
                }
                // Better text matches first; among equals the nearest to the driver (the cell order is arbitrary).
                final AddressQuery parsed=AddressQuery.parse(query);
                rows.sort(java.util.Comparator.<JSONArray>comparingInt(row->{String n=row.optString(0).toLowerCase(Locale.ROOT);return parsed.empty()?2:parsed.tier(n,AddressQuery.split(n));})
                        .thenComparingDouble(row->near==null?0:GeoMath.distance(near,new GeoMath.Point(row.optInt(1)/1e6,row.optInt(2)/1e6))));
                while(rows.size()>20)rows.remove(rows.size()-1);
                seen.clear();
                for(JSONArray row:rows)seen.add(row.optString(0)+"|"+row.optInt(1)+"|"+row.optInt(2));
                trimCache();
            }
            return rows;
        }finally{trimCache();}
    }
    public synchronized JSONObject wayTags(long id,Set<String> cells)throws Exception{
        for(JSONArray f:features(cells))if(f.getLong(0)==id)return f.getJSONObject(1);
        return new JSONObject();
    }
}
