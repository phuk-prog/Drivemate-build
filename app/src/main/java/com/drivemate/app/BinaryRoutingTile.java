package com.drivemate.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.BufferUnderflowException;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/** DMB1 routing-only tile payload. Big endian, bounded; compressed bytes still require the pinned digest. */
final class BinaryRoutingTile {
    static final String ENCODING="dmb1";
    private BinaryRoutingTile(){}
    private static int count(ByteBuffer b,int max,int stride)throws IOException{
        int n=b.getInt();
        if(n<0||n>max||(long)n*stride>b.remaining())throw new IOException("Invalid binary tile count");
        return n;
    }
    static JSONObject decode(byte[] raw)throws Exception{
        if(raw.length>24_000_000)throw new IOException("Binary tile exceeds budget");
        ByteBuffer b=ByteBuffer.wrap(raw);
        try{
            if(b.getInt()!=0x444d4231)throw new IOException("Invalid binary tile magic");
            int nodes=count(b,80_000,24);
            JSONArray all=new JSONArray();
            for(int i=0;i<nodes;i++){
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Binary tile cancelled");
                long id=b.getLong();int lat=b.getInt(),lon=b.getInt();
                if(lat<-90_000_000||lat>90_000_000||lon<-180_000_000||lon>180_000_000)throw new IOException("Invalid binary coordinate");
                int edges=b.getInt(),rules=b.getInt();
                if(edges<0||rules<0||(long)edges*48+(long)rules*24>b.remaining())throw new IOException("Invalid binary edge/rule counts");
                JSONArray es=new JSONArray(),rs=new JSONArray();
                for(int j=0;j<edges;j++){
                    long edge=b.getLong(),dst=b.getLong();int y=b.getInt(),x=b.getInt();
                    long way=b.getLong(),mm=b.getLong(),ms=b.getLong();
                    if(mm<=0||ms<=0||y<-1800||y>1800||x<-3600||x>3600)throw new IOException("Invalid binary edge");
                    es.put(new JSONArray().put(edge).put(dst).put(y+"_"+x).put(way).put(mm).put(ms));
                }
                for(int j=0;j<rules;j++)rs.put(new JSONArray().put(b.getLong()).put(b.getLong()).put(b.getLong()));
                all.put(new JSONArray().put(id).put(lat).put(lon).put(es).put(rs));
            }
            int length=count(b,24_000_000,1);
            if(length!=b.remaining())throw new IOException("Unexpected binary tile trailing data");
            byte[] places=new byte[length];b.get(places);
            return new JSONObject().put("nodes",all).put("places",new JSONArray(new String(places,StandardCharsets.UTF_8))).put("features",new JSONArray());
        }catch(BufferUnderflowException e){throw new IOException("Truncated binary tile",e);}
    }
}
