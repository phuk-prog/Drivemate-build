package com.drivemate.app;

/** Bounded signed-distance mask using a two-pass chamfer transform.
 * Encoded in the red channel; 128 is the glyph boundary. */
final class SdfField {
    private SdfField(){}
    static int[] encode(int[] argb,int w,int h,float range){
        if(w<=0||h<=0||(long)w*h!=argb.length||argb.length>65536||!(range>0)||!Float.isFinite(range))
            throw new IllegalArgumentException("invalid distance field");
        float[] in=new float[argb.length],out=new float[argb.length];
        for(int i=0;i<argb.length;i++){
            boolean ink=(argb[i]>>>24)>=128;
            in[i]=ink?0:1e6f;out[i]=ink?1e6f:0;
        }
        transform(in,w,h);transform(out,w,h);
        int[] result=new int[argb.length];
        for(int i=0;i<result.length;i++){
            float a=(argb[i]>>>24)/255f;
            float d=a>0&&a<1?a-.5f:out[i]-in[i];
            if(a==1)d-=.5f;else if(a==0)d+=.5f;
            int v=Math.round(255*Math.max(0,Math.min(1,.5f+d/(2*range))));
            result[i]=0xff000000|(v<<16)|(v<<8)|v;
        }
        return result;
    }
    private static void transform(float[] a,int w,int h){
        final float diag=1.41421356f;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int i=y*w+x;float v=a[i];
            if(x>0)v=Math.min(v,a[i-1]+1);
            if(y>0){v=Math.min(v,a[i-w]+1);if(x>0)v=Math.min(v,a[i-w-1]+diag);if(x+1<w)v=Math.min(v,a[i-w+1]+diag);}
            a[i]=v;
        }
        for(int y=h-1;y>=0;y--)for(int x=w-1;x>=0;x--){
            int i=y*w+x;float v=a[i];
            if(x+1<w)v=Math.min(v,a[i+1]+1);
            if(y+1<h){v=Math.min(v,a[i+w]+1);if(x>0)v=Math.min(v,a[i+w-1]+diag);if(x+1<w)v=Math.min(v,a[i+w+1]+diag);}
            a[i]=v;
        }
    }
}
