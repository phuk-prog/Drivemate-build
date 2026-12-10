package com.drivemate.app;

import android.content.Context;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import org.json.*;

/** The map catalog the map repo refreshes every day: which UK display-tile release and which UK region packs
 *  are current. Trusted only when its ECDSA P-256 signature matches the key built into the app; every file it
 *  names is still checked against its size and SHA-256 when downloaded. Without a valid catalog the app keeps
 *  the releases it was built with. */
final class MapCatalog {
    static final String URL_BASE="https://github.com/phuk-prog/Drivemate-map/releases/download/map-current/";
    /** Public half of the map repo's MAP_CATALOG_SIGNING_KEY (SubjectPublicKeyInfo, DER, base64). */
    static final String PUBLIC_KEY="MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEdj83FF99QEZMNylg3k/DHWAlkCHe4vwDbsvz/UB+uPHz8uD60+bqBIdxuu3DULAOwPZ5tqaNmzUQp+62nHVybQ==";
    static final String FORMAT="drivemate-map-catalog-v1";
    static final long REFRESH_MS=12L*3600_000L;
    static final int MAX_BYTES=4_000_000,MAX_REGIONS=5000;

    static final class Tiles {
        final String tag,asset,sha;final long bytes;
        Tiles(String tag,String asset,String sha,long bytes){this.tag=tag;this.asset=asset;this.sha=sha;this.bytes=bytes;}
        String url(){return "https://github.com/phuk-prog/Drivemate-map/releases/download/"+tag+"/"+asset;}
    }
    static final class Snapshot {
        final String generated,sourceTag,sourceSha,sourceTimestamp;final Tiles tiles;final List<NativeRegionPacks.Entry> regions;
        Snapshot(String generated,String sourceTag,String sourceSha,String sourceTimestamp,Tiles tiles,List<NativeRegionPacks.Entry> regions){
            this.generated=generated;this.sourceTag=sourceTag;this.sourceSha=sourceSha;this.sourceTimestamp=sourceTimestamp;this.tiles=tiles;this.regions=regions;}
    }

    private static volatile Snapshot cached;
    private static volatile boolean loaded;

    static boolean verify(byte[] data,String signatureB64,String publicKeyB64){
        try{
            PublicKey key=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(decode(publicKeyB64)));
            Signature s=Signature.getInstance("SHA256withECDSA");s.initVerify(key);s.update(data);
            return s.verify(decode(signatureB64.trim()));
        }catch(Exception e){return false;}
    }
    private static byte[] decode(String b64){
        return java.util.Base64.getMimeDecoder().decode(b64);
    }
    private static boolean tag(String s){return s!=null&&s.matches("[A-Za-z0-9._-]{1,100}");}
    private static boolean sha(String s){return s!=null&&s.matches("[0-9a-f]{64}");}

    /** Same rules as tools/map_catalog.py check() in the map repo. */
    static Snapshot parse(byte[] raw)throws Exception{
        if(raw.length>MAX_BYTES)throw new IOException("Map catalog too large");
        JSONObject j=new JSONObject(new String(raw,StandardCharsets.UTF_8));
        if(!FORMAT.equals(j.optString("format")))throw new IOException("Unknown map catalog format");
        JSONObject src=j.getJSONObject("source"),t=j.getJSONObject("tiles");
        String sourceTag=src.getString("tag"),sourceSha=src.getString("sha256");
        if(!tag(sourceTag)||!sha(sourceSha))throw new IOException("Invalid map source");
        Tiles tiles=new Tiles(t.getString("tag"),t.getString("asset"),t.getString("sha256"),t.getLong("bytes"));
        if(!tiles.tag.matches("tiles-[0-9]{8}T[0-9]{4}Z")||!"united-kingdom.pmtiles".equals(tiles.asset)||!sha(tiles.sha)||
            tiles.bytes<=0||tiles.bytes>=2_147_483_648L)throw new IOException("Invalid tiles entry");
        JSONArray rows=j.getJSONArray("regions");if(rows.length()>MAX_REGIONS)throw new IOException("Too many regions");
        List<NativeRegionPacks.Entry> regions=new ArrayList<>();Set<String> ids=new HashSet<>();
        for(int i=0;i<rows.length();i++){
            JSONObject r=rows.getJSONObject(i);
            if(r.optBoolean("roadValidated",true))throw new IOException("Region packs are candidate data");
            JSONObject enriched=new JSONObject(r.toString());
            enriched.put("sourceTimestamp",src.optString("timestamp",""));
            NativeRegionPacks.Entry e=new NativeRegionPacks.Entry(enriched,sourceSha);
            if(!ids.add(e.id))throw new IOException("Repeated region");regions.add(e);
        }
        return new Snapshot(j.optString("generated"),sourceTag,sourceSha,src.optString("timestamp",""),tiles,Collections.unmodifiableList(regions));
    }

    private static File dir(Context c){return new File(c.getApplicationContext().getFilesDir(),"map-catalog");}

    /** The last verified catalog stored on the phone, or null. Never touches the network. */
    static Snapshot current(Context context){
        if(loaded)return cached;
        synchronized(MapCatalog.class){
            if(!loaded){cached=readStored(context);loaded=true;}
            return cached;
        }
    }
    private static Snapshot readStored(Context context){
        try{
            VerifiedCatalogStore.Pair pair=VerifiedCatalogStore.read(dir(context));
            if(verify(pair.catalog,new String(pair.signature,StandardCharsets.US_ASCII),PUBLIC_KEY))return parse(pair.catalog);
        }catch(Exception invalid){} // Legacy verified pairs remain a migration/recovery source.
        try{
            File d=dir(context);byte[] raw=read(new FileInputStream(new File(d,"catalog.json")),MAX_BYTES);
            String sig=new String(read(new FileInputStream(new File(d,"catalog.json.sig")),4096),StandardCharsets.US_ASCII);
            return verify(raw,sig,PUBLIC_KEY)?parse(raw):null;
        }catch(Exception none){return null;}
    }

    /** Fetches the catalog when the stored one is older than 12 hours (or force). Keeps the old one unless the
     *  new one verifies. Returns the catalog in use afterwards. Call off the main thread. */
    interface Fetcher { byte[] get(String address,int max)throws IOException; }
    static Snapshot refresh(Context context,boolean force){return refresh(context,force,MapCatalog::fetch);}
    static synchronized Snapshot refresh(Context context,boolean force,Fetcher fetcher){
        current(context);
        File d=dir(context);File stamp=new File(d,"checked");
        if(!force&&current(context)!=null&&!MapFreshness.due(stamp.isFile()?stamp.lastModified():0,System.currentTimeMillis(),REFRESH_MS))return current(context);
        long attempt=System.currentTimeMillis();
        context.getSharedPreferences("map_freshness",Context.MODE_PRIVATE).edit().putLong("last_attempt",attempt).putBoolean("last_ok",false).putString("state","checking").apply();
        try{
            byte[] raw=fetcher.get(URL_BASE+"catalog.json",MAX_BYTES),sig=fetcher.get(URL_BASE+"catalog.json.sig",4096);
            if(!verify(raw,new String(sig,StandardCharsets.US_ASCII),PUBLIC_KEY))throw new IOException("Map catalog signature invalid");
            Snapshot s=parse(raw);
            if(!d.isDirectory()&&!d.mkdirs())throw new IOException("Catalog storage unavailable");
            VerifiedCatalogStore.write(d,raw,sig);
            synchronized(MapCatalog.class){cached=s;loaded=true;}
            try{write(stamp,new byte[0]);}catch(IOException ignored){} // Persisted verified pair is still usable.
            context.getSharedPreferences("map_freshness",Context.MODE_PRIVATE).edit().putLong("last_success",System.currentTimeMillis()).putBoolean("last_ok",true).putString("state","success").apply();
            return s;
        }catch(Exception e){
            context.getSharedPreferences("map_freshness",Context.MODE_PRIVATE).edit().putString("state","failed").apply();
            // A failed fetch must not suppress recovery for twelve hours. Keep the last verified catalog.
            return current(context);
        }
    }
    private static void write(File f,byte[] b)throws IOException{
        File tmp=new File(f.getPath()+".tmp");
        try(FileOutputStream out=new FileOutputStream(tmp)){out.write(b);out.getFD().sync();}
        if(!tmp.renameTo(f)){f.delete();if(!tmp.renameTo(f))throw new IOException("Cannot store "+f.getName());}
        f.setLastModified(System.currentTimeMillis());
    }
    static byte[] read(InputStream in,int max)throws IOException{
        try(InputStream s=in;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[16384];int n;while((n=s.read(b))!=-1){if(out.size()+n>max)throw new IOException("Too large");out.write(b,0,n);}return out.toByteArray();}
    }
    private static byte[] fetch(String address,int max)throws IOException{
        URL url=new URL(address);
        for(int i=0;i<6;i++){
            if(!"https".equals(url.getProtocol())||!(url.getHost().equals("github.com")||url.getHost().endsWith(".githubusercontent.com")))throw new IOException("Unexpected catalog host");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(30000);
            try{
                int status=c.getResponseCode();
                if(status==200)return read(c.getInputStream(),max);
                String next=c.getHeaderField("Location");if(status<300||status>=400||next==null)throw new IOException("Catalog HTTP "+status);
                url=new URL(url,next);
            }finally{c.disconnect();}
        }
        throw new IOException("Too many catalog redirects");
    }
}
