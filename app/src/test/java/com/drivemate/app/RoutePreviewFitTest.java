package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;

public class RoutePreviewFitTest {
    @Test public void wholeStockportLengthRouteFitsBetweenPortraitOverlays(){
        double w=NativeMapProjection.x(-2.20),e=NativeMapProjection.x(-2.15);
        double n=NativeMapProjection.y(53.43),s=NativeMapProjection.y(53.40);
        int width=691,height=1280,top=130,bottom=330,side=36;
        NativeMapProjection.Fit f=NativeMapProjection.fit(w,e,n,s,width,height,top,bottom,side);
        NativeMapProjection.Camera c=new NativeMapProjection.Camera(NativeMapProjection.lat(f.y),NativeMapProjection.lon(f.x),f.zoom,0,0,width,height);
        for(double x:new double[]{w,e})for(double y:new double[]{n,s}){
            float[] p=new float[2];c.screen(x,y,p);
            assertTrue("Horizontal route bounds",p[0]>=side&&p[0]<=width-side);
            assertTrue("Vertical route bounds",p[1]>=top&&p[1]<=height-bottom);
        }
    }
    @Test public void shortRoutesDoNotUseExtremeStreetZoom(){
        NativeMapProjection.Fit f=NativeMapProjection.fit(.4,.400000001,.3,.300000001,691,1280,130,330,36);
        assertEquals(17.5,f.zoom,0);
    }
}
