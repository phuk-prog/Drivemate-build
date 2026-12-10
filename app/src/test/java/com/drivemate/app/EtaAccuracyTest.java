package com.drivemate.app;
import static org.junit.Assert.*;
import java.io.File;
import java.util.*;
import org.junit.Test;
public class EtaAccuracyTest {
    @Test public void arrivedTripRecordsSignedError(){
        EtaAccuracy e=new EtaAccuracy();e.begin(1000,0);
        String l=e.finish(true,1100_000,12_345);
        assertEquals("{\"predicted_s\":1000,\"actual_s\":1100,\"distance_m\":12300,\"error_pct\":10.0}",l);
    }
    @Test public void unfinishedShortOrUnstartedTripsAreIgnored(){
        EtaAccuracy e=new EtaAccuracy();
        assertNull(e.finish(true,5000,100));
        e.begin(1000,0);assertNull(e.finish(false,900_000,100));
        e.begin(60,0);assertNull(e.finish(true,90_000,100));
        e.begin(1000,0);e.cancel();assertNull(e.finish(true,900_000,100));
    }
    @Test public void percentilesUseAbsoluteErrorNearestRank(){
        List<Double> v=Arrays.asList(-10.0,5.0,2.0,-1.0,20.0,3.0,4.0,6.0,7.0,8.0);
        assertEquals(5.0,EtaAccuracy.percentile(v,50),0);
        assertEquals(20.0,EtaAccuracy.percentile(v,95),0);
        assertTrue(Double.isNaN(EtaAccuracy.percentile(new ArrayList<>(),50)));
    }
    @Test public void fileKeepsNewestAndSkipsJunk()throws Exception{
        File f=File.createTempFile("eta",".jsonl");f.deleteOnExit();
        for(int i=0;i<EtaAccuracy.MAX_SAMPLES+5;i++)EtaAccuracy.append(f,EtaAccuracy.line(1000,1000+i,1000));
        List<String> lines=EtaAccuracy.read(f);
        assertEquals(EtaAccuracy.MAX_SAMPLES,lines.size());
        assertTrue(lines.get(lines.size()-1).contains("\"actual_s\":"+(1000+EtaAccuracy.MAX_SAMPLES+4)));
        EtaAccuracy.append(f,null);assertEquals(EtaAccuracy.MAX_SAMPLES,EtaAccuracy.read(f).size());
    }
}
