package com.drivemate.app;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class ArchitectureXTest {
    @Test public void cachedProjectionMatchesReferenceIncludingLoops(){
        Random random=new Random(19);
        for(int round=0;round<30;round++){
            List<GeoMath.Point> path=new ArrayList<>();
            for(int i=0;i<300;i++)path.add(new GeoMath.Point(53.4+Math.sin(i*.12)*.01,-2.3+Math.cos(i*.12)*.02));
            path.add(path.get(path.size()-1));
            RouteProjectionIndex index=new RouteProjectionIndex(path);
            for(int i=0;i<60;i++){
                GeoMath.Point gps=new GeoMath.Point(53.38+random.nextDouble()*.04,-2.33+random.nextDouble()*.06);
                GeoMath.Progress a=GeoMath.project(path,gps),b=index.project(gps);
                assertEquals(a.alongMetres,b.alongMetres,1e-8);assertEquals(a.offRouteMetres,b.offRouteMetres,1e-8);assertEquals(a.totalMetres,b.totalMetres,1e-8);
            }
        }
    }
    @Test public void signedDistanceFieldIsMonotoneAndOpaque(){
        int w=9;int[] image=new int[w*w];
        for(int y=2;y<=6;y++)for(int x=2;x<=6;x++)image[y*w+x]=0xffffffff;
        int[] field=SdfField.encode(image,w,w,4);
        for(int value:field)assertEquals(255,value>>>24);
        int outside=(field[4*w]>>16)&255,edge=(field[4*w+2]>>16)&255,center=(field[4*w+4]>>16)&255;
        assertTrue(outside<128);assertTrue(edge>128);assertTrue(center>edge);
        int[] empty=SdfField.encode(new int[9],3,3,4);for(int value:empty)assertEquals(0,value&255);
    }
}
