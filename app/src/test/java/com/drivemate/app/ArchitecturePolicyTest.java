package com.drivemate.app;
import static org.junit.Assert.*;
import org.junit.Test;
public class ArchitecturePolicyTest {
    @Test public void binaryWindowMatchesExhaustiveScanIncludingDuplicateOffsets(){
        java.util.Random random=new java.util.Random(727);
        for(int round=0;round<80;round++){
            double[] offsets=new double[500];
            for(int i=1;i<offsets.length;i++)offsets[i]=offsets[i-1]+random.nextInt(4);
            for(int trial=0;trial<100;trial++){
                double low=random.nextInt(900)-20,high=low+random.nextInt(120);
                java.util.List<Integer> expected=new java.util.ArrayList<>(), actual=new java.util.ArrayList<>();
                for(int i=1;i<offsets.length;i++)if(offsets[i]>=low&&offsets[i-1]<=high)expected.add(i);
                for(int i=Math.max(1,ArchitecturePolicy.lowerBound(offsets,low));i<offsets.length&&offsets[i-1]<=high;i++)
                    if(offsets[i]>=low)actual.add(i);
                assertEquals(expected,actual);
            }
        }
    }
    @Test public void optionalWorkYieldsUnderPressure(){
        for(int heat=0;heat<=6;heat++){
            assertEquals(heat<2,ArchitecturePolicy.speculativeAllowed(heat,false));
            assertFalse(ArchitecturePolicy.speculativeAllowed(heat,true));
        }
    }
}
