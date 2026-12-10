package com.drivemate.app;
import org.junit.Test;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;
public class NativeMvtDecoderTest {
    private static byte[] v(long n){ByteArrayOutputStream b=new ByteArrayOutputStream();while((n&~127L)!=0){b.write((int)(n&127)|128);n>>>=7;}b.write((int)n);return b.toByteArray();}
    private static byte[] concat(byte[]... all)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();for(byte[] a:all)b.write(a);return b.toByteArray();}
    private static byte[] field(int n,byte[] data)throws Exception{return concat(v(n*8+2),v(data.length),data);}
    @Test public void exactTileLineAndMalformedInput()throws Exception{
        byte[] geometry=concat(v(9),v(20),v(40),v(10),v(20),v(0));
        byte[] f=concat(v(24),v(2),field(4,geometry));
        byte[] layer=concat(field(1,"streets".getBytes("UTF-8")),field(2,f),v(40),v(4096),v(120),v(2));
        List<NativeMapScene.Shape> shapes=NativeMvtDecoder.decode(field(3,layer),14,8090,5300);
        assertEquals(1,shapes.size());assertEquals(4,shapes.get(0).xy.length);
        assertEquals((8090+10/4096.0)/16384,shapes.get(0).xy[0],1e-12);
        assertEquals((8090+20/4096.0)/16384,shapes.get(0).xy[2],1e-12);
        try{NativeMvtDecoder.decode(new byte[]{26,100},14,8090,5300);fail("truncated accepted");}catch(IOException expected){}
    }
    private static byte[] omtRoad(String cls)throws Exception{
        byte[] geometry=concat(v(9),v(20),v(40),v(10),v(20),v(0));
        byte[] f=concat(field(2,concat(v(0),v(0))),v(24),v(2),field(4,geometry));
        byte[] value=field(1,cls.getBytes("UTF-8"));
        byte[] layer=concat(field(1,"transportation".getBytes("UTF-8")),field(2,f),field(3,"class".getBytes("UTF-8")),field(4,value),v(40),v(4096),v(120),v(2));
        return field(3,layer);
    }
    @Test public void openMapTilesRoadsMapToDriveMateKinds()throws Exception{
        List<NativeMapScene.Shape> a=NativeMvtDecoder.decode(omtRoad("primary"),14,8090,5300);
        assertEquals(1,a.size());assertEquals(NativeMapScene.MAIN,a.get(0).kind);
        assertEquals(NativeMapScene.MOTORWAY,NativeMvtDecoder.decode(omtRoad("motorway"),14,8090,5300).get(0).kind);
        assertEquals(NativeMapScene.LOCAL,NativeMvtDecoder.decode(omtRoad("minor"),14,8090,5300).get(0).kind);
        assertEquals(NativeMapScene.RAIL,NativeMvtDecoder.decode(omtRoad("rail"),14,8090,5300).get(0).kind);
        assertTrue(NativeMvtDecoder.decode(omtRoad("ferry"),14,8090,5300).isEmpty());
    }
    private static byte[] str(String v)throws Exception{return field(1,v.getBytes("UTF-8"));}
    private static byte[] bool(boolean b)throws Exception{return concat(v(56),v(b?1:0));}
    /** One line feature with key/value index pairs, on a 4096 tile. */
    private static byte[] line(int... tags)throws Exception{
        byte[] t=new byte[0];for(int x:tags)t=concat(t,v(x));
        byte[] geometry=concat(v(9),v(20),v(40),v(10),v(200),v(0));
        return field(2,concat(field(2,t),v(24),v(2),field(4,geometry)));
    }
    private static byte[] square(int... tags)throws Exception{
        byte[] t=new byte[0];for(int x:tags)t=concat(t,v(x));
        byte[] geometry=concat(v(9),v(0),v(0),v(26),v(200),v(0),v(0),v(200),v(199),v(0),v(15));
        return field(2,concat(field(2,t),v(24),v(3),field(4,geometry)));
    }
    /** Shortbread (DriveMate's UK tiles): names live only in street_labels; streets carry kind/service/oneway. */
    @Test public void shortbreadNamesOnewayServiceLanesAndParks()throws Exception{
        byte[] streets=concat(field(1,"streets".getBytes("UTF-8")),
                line(0,0,1,2),          // residential, oneway=true
                line(0,1,1,3),          // service, oneway=false
                field(3,"kind".getBytes("UTF-8")),field(3,"oneway".getBytes("UTF-8")),
                field(4,str("residential")),field(4,str("service")),field(4,bool(true)),field(4,bool(false)),v(40),v(4096),v(120),v(2));
        byte[] labels=concat(field(1,"street_labels".getBytes("UTF-8")),line(0,0,1,1),
                field(3,"kind".getBytes("UTF-8")),field(3,"name".getBytes("UTF-8")),
                field(4,str("residential")),field(4,str("Emlyn Grove")),v(40),v(4096),v(120),v(2));
        byte[] land=concat(field(1,"land".getBytes("UTF-8")),square(0,0),square(0,1),
                field(3,"kind".getBytes("UTF-8")),field(4,str("park")),field(4,str("residential")),v(40),v(4096),v(120),v(2));
        List<NativeMapScene.Shape> out=NativeMvtDecoder.decode(concat(field(3,streets),field(3,labels),field(3,land)),14,8092,5307);
        assertEquals(5,out.size());
        assertEquals(NativeMapScene.LOCAL,out.get(0).kind);assertEquals(1,out.get(0).oneway);assertEquals("",out.get(0).name);
        assertEquals(NativeMapScene.PATH,out.get(1).kind);assertEquals(0,out.get(1).oneway);
        NativeMapScene.Shape name=out.get(2);
        assertEquals(NativeMapScene.STREET_LABEL,name.kind);assertEquals(NativeMapScene.LOCAL,name.roadKind);assertEquals("Emlyn Grove",name.name);
        assertEquals(NativeMapScene.LAND,out.get(3).kind);assertTrue(out.get(3).green);
        assertEquals(NativeMapScene.LAND,out.get(4).kind);assertFalse(out.get(4).green);
    }
    @Test public void onewayValues(){
        assertEquals(1,NativeMapScene.oneway("yes",null));assertEquals(1,NativeMapScene.oneway("true","false"));
        assertEquals(-1,NativeMapScene.oneway("true","true"));assertEquals(-1,NativeMapScene.oneway("-1",null));
        assertEquals(0,NativeMapScene.oneway("no",null));assertEquals(0,NativeMapScene.oneway(null,null));
        assertTrue(NativeMapScene.greenLand("recreation_ground"));assertFalse(NativeMapScene.greenLand("garden"));assertFalse(NativeMapScene.greenLand(null));
    }
}
