package com.drivemate.app;
import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;
public class AddressSearchRankedTest {
    private static final String[] NAMES={"34 Bradgate Road, LE7 7AA","34 Bradgate Drive","Bradgate Road","4 Bradgate Road, LE7 7AA","74 Faire Road, LE3 8ED","Market Place","Saint Johns Walk","St Johns"};
    private static final String[] POST={"LE7 7AA",null,null,"LE7 7AA","LE3 8ED",null,null,null};
    private static PlacePrefixIndex idx(){return new PlacePrefixIndex(NAMES,POST);}
    private static Set<Integer> set(int[] a){Set<Integer> s=new HashSet<>();for(int i:a)s.add(i);return s;}
    @Test public void anyWordOrderMatches(){
        assertEquals(set(new int[]{0,1}),set(idx().findRanked("bradgate 34",20)));
        assertEquals(set(new int[]{0,1}),set(idx().findRanked("34 bradgate",20)));
    }
    @Test public void abbreviationsExpand(){
        assertEquals(set(new int[]{0,2,3}),set(idx().findRanked("bradgate rd",20)));
        assertEquals(set(new int[]{4}),set(idx().findRanked("74 faire rd le3",20)));
        assertTrue(set(idx().findRanked("st johns",20)).containsAll(Arrays.asList(6,7)));
    }
    @Test public void finishedNumberMustMatchWholeNumber(){
        Set<Integer> r=set(idx().findRanked("4 bradgate road",20));
        assertTrue(r.contains(3));
        assertFalse("34 must not match typed 4",r.contains(0));
    }
    @Test public void postcodeWithOrWithoutSpace(){
        assertEquals(set(new int[]{0,3}),set(idx().findRanked("le7 7aa",20)));
        assertEquals(set(new int[]{0,3}),set(idx().findRanked("le77aa",20)));
    }
    @Test public void noConfidentMatchReturnsNothing(){
        assertEquals(0,idx().findRanked("99 nowhere lane",20).length);
        assertEquals(0,idx().findRanked("34 bradgate road le9",20).length);
        assertEquals(0,idx().findRanked("",20).length);
    }
    @Test public void rankedBestFirstAndCapped(){
        int[] r=idx().findRanked("bradgate",20);
        assertEquals(4,r.length);
        int[] one=idx().findRanked("bradgate",2);
        assertEquals(2,one.length);
        for(int i=1;i<r.length;i++)assertTrue(idx().tier("bradgate",r[i-1])<=idx().tier("bradgate",r[i]));
    }
    @Test public void queryParsing(){
        assertEquals(Arrays.asList("34","bradgate","road"),AddressQuery.split("34, Bradgate Road"));
        assertEquals(Arrays.asList("st","johns"),AddressQuery.split("St John's"));
    }
}
