package com.drivemate.app;
import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;
public class PlacePrefixIndexTest {
    @Test public void preservesCellOrderPostcodeAndDeduplication(){
        String[] names={"Sale","SALFORD","Manchester","Sale Moor","Sale"};
        String[] postcodes={"M33 1AA","M50 1AA","M1 1AA","M33 2AA",null};
        PlacePrefixIndex index=new PlacePrefixIndex(names,postcodes);
        assertArrayEquals(new int[]{0,3,4},index.find("SALE",20));
        assertArrayEquals(new int[]{0,3},index.find("m33",20));
        assertArrayEquals(new int[]{0},index.find("M33 1",20));
        assertArrayEquals(new int[]{0},index.find("sa",1));
        assertArrayEquals(new int[0],index.find("z",20));
    }
    @Test public void agreesWithLinearScan(){
        Random random=new Random(42);
        String[] keys={"Sale","Salford","Manchester","M33","M33 1","M1","Manchester Road","Station",""};
        String[] names=new String[500],postcodes=new String[500];
        for(int i=0;i<names.length;i++){names[i]=keys[random.nextInt(keys.length)]+i;postcodes[i]=random.nextBoolean()?null:keys[random.nextInt(keys.length)]+i;}
        PlacePrefixIndex index=new PlacePrefixIndex(names,postcodes);
        for(String q:new String[]{"sa","sale","m33","m33 1","m1","station","man","zz","a",""})for(int cap=1;cap<=20;cap++){
            String s=q.trim().toLowerCase(Locale.ROOT);
            java.util.List<Integer> expected=new ArrayList<>();
            if(s.length()>=2)for(int i=0;i<names.length&&expected.size()<cap;i++)if(names[i].toLowerCase(Locale.ROOT).startsWith(s)||postcodes[i]!=null&&postcodes[i].replace(" ","").toLowerCase(Locale.ROOT).startsWith(s.replace(" ","")))expected.add(i);
            assertArrayEquals(expected.stream().mapToInt(Integer::intValue).toArray(),index.find(q,cap));
        }
    }
}
