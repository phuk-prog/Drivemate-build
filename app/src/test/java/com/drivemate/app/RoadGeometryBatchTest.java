package com.drivemate.app;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class RoadGeometryBatchTest {
    private GlTessellator.Mesh mesh(double x,double y,double scale){
        GlTessellator.Mesh m=new GlTessellator.Mesh();
        m.originX=x;m.originY=y;m.scale=scale;
        m.lines=new short[]{0,0,100,50,1,4,100,50,0,0,-1,4};
        m.lineIndex=new int[]{0,1,0,1,0,1};m.joints=new short[]{100,50,4};return m;
    }
    @Test public void preservesCoordinatesAndOffsetsIndices(){
        GlTessellator.Mesh a=mesh(.4,.5,100000),b=mesh(.401,.502,200000);
        RoadGeometryBatch batch=RoadGeometryBatch.build(Arrays.asList(a,b),10000);
        assertNotNull(batch);assertEquals(24,batch.lines.length);
        assertArrayEquals(new int[]{0,1,0,1,0,1,2,3,2,3,2,3},batch.indices);
        assertEquals(100,batch.lines[12],.001);assertEquals(200,batch.lines[13],.001);
        assertEquals(150,batch.lines[14],.001);assertEquals(225,batch.lines[15],.001);
        assertEquals(1,batch.lines[16],0);assertEquals(4,batch.lines[17],0);
        assertEquals(150,batch.joints[3],.001);
    }
    @Test public void rejectsBudgetAndExcessiveSpan(){
        GlTessellator.Mesh a=mesh(.4,.5,100000),b=mesh(.401,.502,200000);
        assertNull(RoadGeometryBatch.build(Arrays.asList(a,b),4));
        assertNull(RoadGeometryBatch.build(Arrays.asList(a,mesh(90,.5,100000)),10000));
    }
}
