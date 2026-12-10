package com.drivemate.app;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class BinaryRoutingTileTest {
    private byte[] fixture(){
        byte[] places="[[\"Sale\",53400000,-2300000,\"town\"]]".getBytes(StandardCharsets.UTF_8);
        ByteBuffer b=ByteBuffer.allocate(8+24+48+24+4+places.length);
        b.putInt(0x444d4231).putInt(1);
        b.putLong(7).putInt(53400000).putInt(-2300000).putInt(1).putInt(1);
        b.putLong(9).putLong(8).putInt(1068).putInt(-46).putLong(10).putLong(123000).putLong(15000);
        b.putLong(11).putLong(12).putLong(1);
        b.putInt(places.length).put(places);
        return b.array();
    }
    @Test public void exactGraphPayload()throws Exception{
        JSONObject j=BinaryRoutingTile.decode(fixture());
        assertEquals("[7,53400000,-2300000,[[9,8,\"1068_-46\",10,123000,15000]],[[11,12,1]]]",j.getJSONArray("nodes").getJSONArray(0).toString());
        assertEquals("Sale",j.getJSONArray("places").getJSONArray(0).getString(0));
        assertEquals(0,j.getJSONArray("features").length());
    }
    @Test public void rejectsEveryTruncationAndTrailingBytes()throws Exception{
        byte[] bytes=fixture();
        for(int i=0;i<bytes.length;i++){
            try{BinaryRoutingTile.decode(java.util.Arrays.copyOf(bytes,i));fail("accepted truncation "+i);}
            catch(java.io.IOException expected){}
        }
        try{BinaryRoutingTile.decode(java.util.Arrays.copyOf(bytes,bytes.length+1));fail("accepted trailing byte");}
        catch(java.io.IOException expected){}
    }
}
