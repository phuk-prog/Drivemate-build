package com.drivemate.app;
import android.graphics.*;
import java.util.*;

/** Worker-generated label masks; GL consumes immutable arrays. Bounded and disposable. */
final class SdfLabelCache {
    static final class Mask{
        final int width,height;final int[] pixels;
        Mask(int w,int h,int[] p){width=w;height=h;pixels=p;}
    }
    private final LinkedHashMap<String,Mask> masks=new LinkedHashMap<>(64,.75f,true);
    private int bytes;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final int BUDGET=4*1024*1024;
    SdfLabelCache(){paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));paint.setColor(Color.WHITE);}
    static String key(String text,float size,float density){return Math.round(size)+"|"+Float.floatToIntBits(density)+"|"+text;}
    synchronized Mask get(String key){return masks.get(key);}
    synchronized void clear(){masks.clear();bytes=0;}
    private synchronized void put(String key,Mask m){
        Mask old=masks.put(key,m);if(old!=null)bytes-=old.pixels.length*4;
        bytes+=m.pixels.length*4;
        while(bytes>BUDGET&&!masks.isEmpty()){
            Iterator<Mask> it=masks.values().iterator();bytes-=it.next().pixels.length*4;it.remove();
        }
    }
    /** Only one label-placement worker calls this; symbols and shields stay raster. */
    void prepare(List<NativeBaseRenderer.Placed> labels,float density){
        int built=0;
        for(NativeBaseRenderer.Placed p:labels){
            if(Thread.currentThread().isInterrupted()||built>=24)break;
            if(p.style<0||p.style>=2||p.text.length()>96)continue;
            String key=key(p.text,p.size,density);if(get(key)!=null)continue;
            paint.setTextSize(Math.max(1,Math.round(p.size)));
            int pad=Math.max(2,Math.round(3*density));
            int w=Math.max(2,Math.round(paint.measureText(p.text))+2*pad),h=Math.max(2,Math.round(p.size+8*density));
            if((long)w*h>32768||w>512||h>128)continue;
            Bitmap bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            try{
                new Canvas(bitmap).drawText(p.text,pad,h/2f+Math.round(p.size)*.36f,paint);
                int[] pixels=new int[w*h];bitmap.getPixels(pixels,0,w,0,0,w,h);
                put(key,new Mask(w,h,SdfField.encode(pixels,w,h,Math.max(2,4*density))));built++;
            }finally{bitmap.recycle();}
        }
    }
}
