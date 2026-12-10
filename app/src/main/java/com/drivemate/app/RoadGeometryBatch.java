package com.drivemate.app;
import java.util.List;

/** Stable opaque road tiles in a shared local coordinate space. Preserves tile and bridge order. */
final class RoadGeometryBatch {
    static final int MAX_BYTES=2*1024*1024;
    final double x,y,scale;
    final float[] lines,joints,areas;
    final int[] indices;
    private RoadGeometryBatch(double x,double y,double scale,float[] lines,float[] joints,float[] areas,int[] indices){
        this.x=x;this.y=y;this.scale=scale;this.lines=lines;this.joints=joints;this.areas=areas;this.indices=indices;
    }
    static long bytes(List<GlTessellator.Mesh> meshes){
        long bytes=0;
        for(GlTessellator.Mesh m:meshes)bytes+=4L*(m.lines.length+(long)m.joints.length+m.lineIndex.length+m.areas.length);
        return bytes;
    }
    static RoadGeometryBatch build(List<GlTessellator.Mesh> meshes,int budget){
        if(meshes.isEmpty()||bytes(meshes)>budget)return null;
        GlTessellator.Mesh anchor=null;int nl=0,nj=0,ni=0,na=0;
        for(GlTessellator.Mesh m:meshes){
            if(m.lines.length==0&&m.joints.length==0&&m.areas.length==0)continue;
            if(!Double.isFinite(m.scale)||m.scale<=0)return null;
            if(anchor==null)anchor=m;
            nl+=m.lines.length;nj+=m.joints.length;ni+=m.lineIndex.length;na+=m.areas.length;
        }
        if(anchor==null)return null;
        double x=anchor.originX,y=anchor.originY,scale=anchor.scale;
        float[] lines=new float[nl],joints=new float[nj],areas=new float[na];int[] indices=new int[ni];
        int l=0,j=0,k=0,ai=0;
        for(GlTessellator.Mesh m:meshes){
            if(Thread.currentThread().isInterrupted())return null;
            if(m.lines.length==0&&m.joints.length==0&&m.areas.length==0)continue;
            double ox=(m.originX-x)*scale,oy=(m.originY-y)*scale,s=scale/m.scale;
            if(!Double.isFinite(ox)||!Double.isFinite(oy)||Math.abs(ox)+32768*s>2e6||Math.abs(oy)+32768*s>2e6)return null;
            int base=l/6;
            for(int i=0;i<m.lines.length;i+=6){
                lines[l++]=(float)(ox+m.lines[i]*s);lines[l++]=(float)(oy+m.lines[i+1]*s);
                lines[l++]=(float)(ox+m.lines[i+2]*s);lines[l++]=(float)(oy+m.lines[i+3]*s);
                lines[l++]=m.lines[i+4];lines[l++]=m.lines[i+5];
            }
            for(int i=0;i<m.joints.length;i+=3){
                joints[j++]=(float)(ox+m.joints[i]*s);joints[j++]=(float)(oy+m.joints[i+1]*s);joints[j++]=m.joints[i+2];
            }
            for(int i=0;i<m.areas.length;i+=3){areas[ai++]=(float)(ox+m.areas[i]*s);areas[ai++]=(float)(oy+m.areas[i+1]*s);areas[ai++]=m.areas[i+2];}
            for(int i:m.lineIndex)indices[k++]=base+i;
        }
        return new RoadGeometryBatch(x,y,scale,lines,joints,areas,indices);
    }
}
