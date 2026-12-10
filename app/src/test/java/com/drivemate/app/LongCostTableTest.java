package com.drivemate.app;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class LongCostTableTest {
    @Test public void matchesBoxedMapAcrossGrowthAndUpdates(){
        LongCostTable actual=new LongCostTable();Map<Long,Double> expected=new HashMap<>();
        Random rng=new Random(2026);
        long[] edgeCases={0,-1,Long.MIN_VALUE,Long.MAX_VALUE};
        for(long id:edgeCases){actual.put(id,12.0);expected.put(id,12.0);}
        for(int i=0;i<180000;i++){
            long id=i%4==0?edgeCases[i%edgeCases.length]:rng.nextLong();double cost=rng.nextDouble()*2000;
            assertEquals(expected.getOrDefault(id,Double.POSITIVE_INFINITY),actual.getOrDefault(id,Double.POSITIVE_INFINITY),0);
            actual.put(id,cost);expected.put(id,cost);
        }
        assertEquals(expected.size(),actual.size());
        for(Map.Entry<Long,Double> e:expected.entrySet())assertEquals(e.getValue(),actual.getOrDefault(e.getKey(),-1),0);
        for(long id:edgeCases)assertEquals(expected.get(id),actual.getOrDefault(id,-1),0);
    }
}
