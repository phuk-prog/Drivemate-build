package com.drivemate.app;
import android.graphics.*;
import java.util.*;

/** Draws the base map (areas, roads, names) for one camera. One instance per thread: it owns its paths and paint.
 * Shapes of the same style are batched into one Path, so every road class is one draw call, casings
 * are all drawn before fills (no dark rings where roads meet or tiles join), and panning stays cheap. */
final class NativeBaseRenderer {
    static final class Frame {
        NativeMapProjection.Camera camera;NativeMapScene scene,background,previous;
        double zoom,tilt;int width,height;float density;boolean night,showBuildings,extrude;
        int labelTop,labelBottom;
        /** The car and the next turn: no names are placed on them (null when unknown). */
        GeoMath.Point carAt,turnAt;
        /** GPU engine draws areas and roads: clear to transparent and draw names only. */
        boolean labelsOnly;
        /** When set, names are placed but not drawn: the GPU engine draws them (same placement rules). */
        List<Placed> collect;
    }
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG),halo=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    // [bridge pass][kind PATH..MOTORWAY][tunnel]
    private final Path[][][] roads=new Path[2][4][2];
    private final Path water=new Path(),green=new Path(),land=new Path(),buildings=new Path(),waterLines=new Path(),rail=new Path();
    private final float[] screen=new float[2],corner=new float[2];
    private final ArrayList<NativeMapScene.Shape> visible=new ArrayList<>();
    private final ArrayList<RectF> occupied=new ArrayList<>();
    private final HashMap<String,List<float[]>> labelNames=new HashMap<>();
    private Frame f;private int roadsDrawn,buildingsDrawn;
    /** Named shapes per scene, worked out once per scene rather than scanning every shape each frame. */
    private final NativeMapScene[] namedFor=new NativeMapScene[2];
    @SuppressWarnings("unchecked") private final ArrayList<NativeMapScene.Shape>[] namedCache=new ArrayList[]{new ArrayList<>(),new ArrayList<>()};
    private List<NativeMapScene.Shape> named(NativeMapScene sc,int slot){
        if(namedFor[slot]!=sc){
            ArrayList<NativeMapScene.Shape> out=namedCache[slot];out.clear();
            for(NativeMapScene.Shape s:sc.shapes)if(s.oneway!=0||!s.name.isEmpty()&&(s.kind==NativeMapScene.LABEL||s.kind==NativeMapScene.STREET_LABEL||s.kind>=NativeMapScene.LOCAL&&s.kind<=NativeMapScene.MOTORWAY))out.add(s);
            namedFor[slot]=sc;
        }
        return namedCache[slot];
    }
    NativeBaseRenderer(){
        for(Path[][] a:roads)for(Path[] b:a)for(int i=0;i<b.length;i++)b[i]=new Path();
        water.setFillType(Path.FillType.WINDING);green.setFillType(Path.FillType.WINDING);land.setFillType(Path.FillType.WINDING);buildings.setFillType(Path.FillType.WINDING);
        halo.setStyle(Paint.Style.STROKE);halo.setStrokeJoin(Paint.Join.ROUND);
    }
    int roadsDrawn(){return roadsDrawn;}int buildingsDrawn(){return buildingsDrawn;}
    private float dp(float n){return n*f.density;}
    private int color(int day,int dark){return f.night?dark:day;}

    void render(Canvas canvas,Frame frame){
        f=frame;roadsDrawn=buildingsDrawn=0;
        if(f.labelsOnly){
            NativeMapProjection.Camera c=f.camera;visible.clear();
            if(f.background!=null)for(NativeMapScene.Shape s:named(f.background,0))if(visible(s,c))visible.add(s);
            if(f.scene!=null&&f.scene!=f.background)for(NativeMapScene.Shape s:named(f.scene,1))if(visible(s,c))visible.add(s);
            labels(canvas,c);
            return;
        }
        canvas.drawColor(color(0xffeef1e9,0xff132634));
        NativeMapProjection.Camera c=f.camera;paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
        visible.clear();
        if(f.background!=null&&f.background!=f.scene){
            double[] b=f.scene==null?null:f.scene.bounds;
            double bw=b==null?0:NativeMapProjection.x(b[0]),be=b==null?0:NativeMapProjection.x(b[2]),bn=b==null?0:NativeMapProjection.y(b[3]),bs=b==null?0:NativeMapProjection.y(b[1]);
            for(NativeMapScene.Shape s:f.background.shapes){
                if(s.kind==NativeMapScene.BUILDING&&(!f.showBuildings||f.zoom<15)||!visible(s,c))continue;
                if((!s.area||s.kind==NativeMapScene.BUILDING)&&b!=null){double mx=(s.w+s.e)/2,my=(s.s+s.n)/2;if(mx>=bw&&mx<=be&&my>=Math.min(bn,bs)&&my<=Math.max(bn,bs))continue;}
                visible.add(s);
            }
        }
        // Previous base map: only where the new one has no tiles, and without names (they may be out of date).
        if(f.previous!=null&&f.background!=null&&f.previous!=f.background&&f.background.bounds!=null){
            double[] b=f.background.bounds;
            double bw=NativeMapProjection.x(b[0]),be=NativeMapProjection.x(b[2]),y1=NativeMapProjection.y(b[3]),y2=NativeMapProjection.y(b[1]);
            double bn=Math.min(y1,y2),bs=Math.max(y1,y2);
            ArrayList<NativeMapScene.Shape> older=new ArrayList<>();
            for(NativeMapScene.Shape s:f.previous.shapes){
                if(s.kind==NativeMapScene.LABEL||s.kind==NativeMapScene.STREET_LABEL||s.kind==NativeMapScene.BUILDING||!visible(s,c))continue;
                double mx=(s.w+s.e)/2,my=(s.s+s.n)/2;if(mx>=bw&&mx<=be&&my>=bn&&my<=bs)continue;
                older.add(s);
            }
            visible.addAll(0,older);
        }
        if(f.scene!=null)for(NativeMapScene.Shape s:f.scene.shapes){if(s.kind==NativeMapScene.BUILDING&&(!f.showBuildings||f.zoom<15)||!visible(s,c))continue;visible.add(s);}
        areas(canvas,c);lines(canvas,c);labels(canvas,c);
    }
    private boolean visible(NativeMapScene.Shape s,NativeMapProjection.Camera c){
        float minX=Float.POSITIVE_INFINITY,minY=minX,maxX=Float.NEGATIVE_INFINITY,maxY=maxX;
        for(int i=0;i<4;i++){c.screen((i&1)==0?s.w:s.e,(i&2)==0?s.s:s.n,screen);if(!Float.isFinite(screen[0])||!Float.isFinite(screen[1]))return !s.area;minX=Math.min(minX,screen[0]);maxX=Math.max(maxX,screen[0]);minY=Math.min(minY,screen[1]);maxY=Math.max(maxY,screen[1]);}
        return maxX>=-30&&minX<=f.width+30&&maxY>=-30&&minY<=f.height+30;
    }
    private boolean segmentVisible(float[] a,float[] b){
        return Math.max(a[0],b[0])>=-24&&Math.min(a[0],b[0])<=f.width+24&&Math.max(a[1],b[1])>=-24&&Math.min(a[1],b[1])<=f.height+24;
    }
    /** Appends a polygon (all rings) to target; false if any vertex is behind the camera. */
    private boolean appendArea(Path target,NativeMapScene.Shape s,NativeMapProjection.Camera c){
        path.rewind();
        for(int j=0;j<s.parts.length;j++){
            int start=s.parts[j],end=j+1<s.parts.length?s.parts[j+1]:s.xy.length;
            for(int i=start;i<end;i+=2){c.screen(s.xy[i],s.xy[i+1],screen);if(!Float.isFinite(screen[0])||!Float.isFinite(screen[1]))return false;if(i==start)path.moveTo(screen[0],screen[1]);else path.lineTo(screen[0],screen[1]);}
            path.close();
        }
        target.addPath(path);return true;
    }
    /** Appends a polyline, joining consecutive visible segments into one continuous run. */
    private boolean appendLine(Path target,NativeMapScene.Shape s,NativeMapProjection.Camera c){
        boolean drawn=false;
        for(int j=0;j<s.parts.length;j++){
            int start=s.parts[j],end=j+1<s.parts.length?s.parts[j+1]:s.xy.length;boolean open=false;float lx=0,ly=0;
            for(int i=start+2;i<end;i+=2){
                if(c.segment(s.xy[i-2],s.xy[i-1],s.xy[i],s.xy[i+1],screen,corner)&&segmentVisible(screen,corner)){
                    if(!open||Math.abs(lx-screen[0])>.5f||Math.abs(ly-screen[1])>.5f)target.moveTo(screen[0],screen[1]);
                    target.lineTo(corner[0],corner[1]);lx=corner[0];ly=corner[1];open=true;drawn=true;
                }else open=false;
            }
        }
        return drawn;
    }
    private void areas(Canvas canvas,NativeMapProjection.Camera c){
        water.rewind();green.rewind();land.rewind();buildings.rewind();
        boolean extrude=f.extrude&&f.tilt>10&&f.zoom>=16;
        for(NativeMapScene.Shape s:visible){
            if(!s.area)continue;
            if(s.kind==NativeMapScene.BUILDING){
                if(extrude&&s.height>0&&s.parts.length==1)continue;
                if(appendArea(buildings,s,c))buildingsDrawn++;
            }else if(s.kind==NativeMapScene.WATER)appendArea(water,s,c);
            else appendArea(s.green?green:land,s,c);
        }
        fill(canvas,land,color(MapLayers.DAY_LAND,MapLayers.NIGHT_LAND));fill(canvas,green,color(MapLayers.DAY_GREEN,MapLayers.NIGHT_GREEN));fill(canvas,water,color(0xffa6d5e9,0xff254d6b));
        fill(canvas,buildings,color(0xffd7cbb9,0xff334654));stroke(canvas,buildings,color(0xffc2b6a3,0xff455867),.7f);
        if(extrude)for(NativeMapScene.Shape s:visible)if(s.area&&s.kind==NativeMapScene.BUILDING&&s.height>0&&s.parts.length==1)extruded(canvas,c,s);
    }
    private void extruded(Canvas canvas,NativeMapProjection.Camera c,NativeMapScene.Shape s){
        float h=(float)Math.min(dp(85),s.height*c.scale/(40075016.7*Math.max(.15,Math.cos(Math.toRadians(NativeMapProjection.lat(c.cy)))))*Math.sin(Math.toRadians(f.tilt)));
        path.rewind();
        if(h<=1){buildings.rewind();if(appendArea(buildings,s,c)){fill(canvas,buildings,color(0xffd7cbb9,0xff334654));buildingsDrawn++;}return;}
        Path side=new Path();
        for(int i=0;i<s.xy.length-2;i+=2){c.screen(s.xy[i],s.xy[i+1],screen);c.screen(s.xy[i+2],s.xy[i+3],corner);if(!Float.isFinite(screen[0])||!Float.isFinite(corner[0]))return;side.moveTo(screen[0],screen[1]);side.lineTo(corner[0],corner[1]);side.lineTo(corner[0],corner[1]-h);side.lineTo(screen[0],screen[1]-h);side.close();}
        fill(canvas,side,color(0xffb7aa97,0xff283b4a));
        buildings.rewind();if(!appendArea(buildings,s,c))return;buildings.offset(0,-h);
        fill(canvas,buildings,color(0xffe0d4c3,0xff425869));stroke(canvas,buildings,color(0xffc2b6a3,0xff526575),.7f);buildingsDrawn++;
    }
    private void lines(Canvas canvas,NativeMapProjection.Camera c){
        waterLines.rewind();rail.rewind();
        // Same density-corrected styling zoom as the GPU engine, so both renderers hide the same detail.
        final double vz=MapLayers.visualZoom(f.zoom,f.density);
        for(Path[][] a:roads)for(Path[] b:a)for(Path p:b)p.rewind();
        for(NativeMapScene.Shape s:visible){
            if(s.area||s.kind==NativeMapScene.LABEL)continue;
            if(s.kind==NativeMapScene.WATER){appendLine(waterLines,s,c);continue;}
            if(s.kind==NativeMapScene.RAIL){appendLine(rail,s,c);continue;}
            if(s.kind<NativeMapScene.PATH||s.kind>NativeMapScene.MOTORWAY||MapLayers.roadDetail(s.kind,vz)<=0)continue;
            if(appendLine(roads[s.bridge?1:0][s.kind-NativeMapScene.PATH][s.tunnel?1:0],s,c))roadsDrawn++;
        }
        stroke(canvas,waterLines,color(0xff8bc6e2,0xff376989),2);
        stroke(canvas,rail,color(0xff969c9e,0xff687782),1);
        for(int pass=0;pass<2;pass++){
            // All casings first (widest class last so it frames the others), then fills from minor to motorway.
            for(int k=0;k<4;k++){int kind=NativeMapScene.PATH+k;if(!MapLayers.casing(kind,vz))continue;float w=MapLayers.roadWidth(kind,vz)+1.2f;
                for(int t=0;t<2;t++)stroke(canvas,roads[pass][k][t],color(0xffb1b8b9,0xff10202d),w);}
            for(int k=0;k<4;k++){int kind=NativeMapScene.PATH+k;float w=MapLayers.roadWidth(kind,vz);if(w<=0)continue;
                int fillColor=kind==NativeMapScene.MOTORWAY?color(0xfff1cd9d,0xffa18b68):kind==NativeMapScene.MAIN?color(0xffffe7a7,0xff667178):color(0xffffffff,0xff50616d);
                // Without casings, minor roads need a darker fill to show against the land colour.
                if(!MapLayers.casing(kind,vz)&&kind<=NativeMapScene.LOCAL)fillColor=color(0xffc9ced0,0xff50616d);
                stroke(canvas,roads[pass][k][0],fillColor,w);
                stroke(canvas,roads[pass][k][1],color(0xffd6d8d6,0xff465461),w);}
        }
    }
    /** A name placed on screen. style: 0 place, 1 road name (along the road), 2 M shield, 3 A shield, 4 B shield. */
    static final class Placed {
        final String text;final float x,y,size,angle,alpha;final int style;
        /** World position of the anchor and of the road either side (follow: the name turns with the road), so the
         *  GPU engine can move a placed name with the camera between placements. */
        double wx=Double.NaN,wy,ax,ay,bx,by;boolean follow;
        /** From an exact (routing pack) road, which stays when tile roads are hidden. */
        boolean exact;
        Placed(String text,float x,float y,float size,float angle,int style,float alpha){this.text=text;this.x=x;this.y=y;this.size=size;this.angle=angle;this.style=style;this.alpha=alpha;}
        Placed at(float nx,float ny,float nangle){Placed p=new Placed(text,nx,ny,size,nangle,style,alpha);p.wx=wx;p.wy=wy;p.ax=ax;p.ay=ay;p.bx=bx;p.by=by;p.follow=follow;p.exact=exact;return p;}
    }
    /** Text widths by size and name: measuring is the costly part of placing names, and names repeat every frame. */
    private final java.util.HashMap<String,Float> widths=new java.util.HashMap<>();
    private float width(String text,float size){
        String k=Math.round(size*4)+"|"+text;Float w=widths.get(k);
        if(w==null){w=paint.measureText(text);if(widths.size()>4000)widths.clear();widths.put(k,w);}
        return w;
    }
    private static final java.util.regex.Pattern REF=java.util.regex.Pattern.compile("^([MAB])[0-9]{1,4}(\\([MT]\\))?$");
    /** Shield style for a UK road number, or -1 for a name. */
    static int shieldStyle(String name){
        java.util.regex.Matcher m=REF.matcher(name.trim());
        if(!m.matches())return -1;
        char c=m.group(1).charAt(0);
        return c=='M'?2:c=='A'?3:4;
    }
    /** Names fade in over this many milliseconds instead of popping. */
    static final long FADE_MS=220;
    private final HashMap<String,long[]> seen=new HashMap<>();
    private boolean fading;
    boolean fading(){return fading;}

    /** Screen space kept clear of names: around the car and around the next turn on the route. */
    private void reserveMarkers(NativeMapProjection.Camera c){
        float r=dp(34);
        if(f.carAt!=null){c.screen(NativeMapProjection.x(f.carAt.lon),NativeMapProjection.y(f.carAt.lat),screen);
            if(Float.isFinite(screen[0]))occupied.add(new RectF(screen[0]-r,screen[1]-r,screen[0]+r,screen[1]+r));}
        if(f.turnAt!=null){c.screen(NativeMapProjection.x(f.turnAt.lon),NativeMapProjection.y(f.turnAt.lat),screen);
            if(Float.isFinite(screen[0])){float t=r*1.4f;occupied.add(new RectF(screen[0]-t,screen[1]-t,screen[0]+t,screen[1]+t));}}
    }
    private void labels(Canvas canvas,NativeMapProjection.Camera c){
        occupied.clear();labelNames.clear();fading=false;
        long now=android.os.SystemClock.uptimeMillis();
        paint.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));paint.setStyle(Paint.Style.FILL);
        halo.setTypeface(paint.getTypeface());halo.setStrokeWidth(dp(3));halo.setColor(color(0xf2f8faf7,0xf2142737));
        float top=Math.max(0,f.labelTop),bottom=f.height-Math.max(0,f.labelBottom);
        // Keep names off the car and the next turn (they used to sit on top of them).
        reserveMarkers(c);
        // Priority: cities, towns, villages, hamlets; then motorway numbers, main roads, local streets.
        for(int pass=0;pass<7;pass++)for(NativeMapScene.Shape s:visible){
            int want=pass<4?NativeMapScene.LABEL:pass==4?NativeMapScene.MOTORWAY:pass==5?NativeMapScene.MAIN:NativeMapScene.LOCAL;
            double z=MapLayers.visualZoom(f.zoom,f.density);
            int kind=s.kind==NativeMapScene.STREET_LABEL?s.roadKind:s.kind;
            if(kind!=want||s.name.isEmpty()||!MapLayers.labelVisible(kind,z)||occupied.size()>=MapLayers.labelBudget(z))continue;
            if(pass<4&&(Math.min(3,s.rank)!=pass||!MapLayers.placeVisible(s.rank,z)))continue;
            boolean place=want==NativeMapScene.LABEL;
            int style=place?0:shieldStyle(s.name);if(style<0)style=1;
            float size=dp(place?13:style>=2?11:11.5f);paint.setTextSize(size);halo.setTextSize(size);
            int i=(s.xy.length/4)*2;c.screen(s.xy[i],s.xy[i+1],screen);float x=screen[0],y=screen[1];if(!Float.isFinite(x)||!Float.isFinite(y))continue;
            float w=width(s.name,size);
            float angle=0;boolean follow=false;int fa=i,fb=i;
            if(style==1&&s.xy.length>=4){
                // Street names follow the road at their position, kept upright.
                int a=Math.max(0,i-2),b=Math.min(s.xy.length-2,i+2);
                c.screen(s.xy[a],s.xy[a+1],corner);float ax=corner[0],ay=corner[1];c.screen(s.xy[b],s.xy[b+1],corner);
                if(Float.isFinite(ax)&&Float.isFinite(corner[0])){
                    angle=(float)Math.toDegrees(Math.atan2(corner[1]-ay,corner[0]-ax));
                    if(angle>90)angle-=180;else if(angle<-90)angle+=180;
                    if(Math.hypot(corner[0]-ax,corner[1]-ay)<w*0.6f)angle=0;   // too short or curly to follow
                    else{follow=true;fa=a;fb=b;}
                }
            }
            float pad=style>=2?dp(5):dp(8);
            float hw=w/2+pad,hh=(size+dp(10))/2;
            double r=Math.toRadians(angle);float cos=(float)Math.abs(Math.cos(r)),sin=(float)Math.abs(Math.sin(r));
            float bx=hw*cos+hh*sin,by=hw*sin+hh*cos,cy=y-size/2+dp(1);
            RectF box=new RectF(x-bx,cy-by,x+bx,cy+by);
            if(box.left<0||box.right>f.width||box.top<top||box.bottom>bottom)continue;
            boolean collision=false;for(RectF other:occupied)if(RectF.intersects(other,box)){collision=true;break;}if(collision)continue;
            List<float[]> same=labelNames.get(s.name);if(MapLayers.repeatsNearby(x,y,same))continue;
            if(same==null){same=new ArrayList<>();labelNames.put(s.name,same);}same.add(new float[]{x,y});
            occupied.add(box);
            String key=style+"|"+s.name;long[] t=seen.get(key);if(t==null){t=new long[]{now,now};seen.put(key,t);}t[1]=now;
            float alpha=Math.min(1f,(now-t[0])/(float)FADE_MS);if(alpha<1)fading=true;
            if(f.collect!=null){Placed pl=new Placed(s.name,x,y,size,angle,style,alpha);pl.wx=s.xy[i];pl.wy=s.xy[i+1];pl.ax=s.xy[fa];pl.ay=s.xy[fa+1];pl.bx=s.xy[fb];pl.by=s.xy[fb+1];pl.follow=follow;pl.exact=s.exact;f.collect.add(pl);continue;}
            drawName(canvas,s.name,x,y,size,angle,style,alpha,w);
        }
        onewayArrows(canvas,c,now,top,bottom);
        if(seen.size()>600||now%50==0){java.util.Iterator<long[]> it=seen.values().iterator();while(it.hasNext())if(now-it.next()[1]>1500)it.remove();}
    }

    /** Placed-symbol style for a one-way arrow: keeps its true direction (names are turned upright). */
    static final int ONEWAY_STYLE=5;
    /** One arrow per visible one-way road (local and main), at its middle, pointing the legal way, after all names
     *  (names win any overlap). Spaced like repeated names; from {@link MapLayers#ONEWAY_MIN_ZOOM}. */
    private void onewayArrows(Canvas canvas,NativeMapProjection.Camera c,long now,float top,float bottom){
        double z=MapLayers.visualZoom(f.zoom,f.density);
        if(z<MapLayers.ONEWAY_MIN_ZOOM)return;
        float size=dp(14),r=size*.7f;int placed=0;
        for(NativeMapScene.Shape s:visible){
            if(s.oneway==0||s.kind<NativeMapScene.LOCAL||s.kind>NativeMapScene.MAIN||s.xy.length<4||placed>=24)continue;
            int i=Math.max(0,(s.xy.length/4)*2-2),j=i+2;if(j+1>=s.xy.length)continue;
            int a=s.oneway>0?i:j,b=s.oneway>0?j:i;
            c.screen(s.xy[a],s.xy[a+1],screen);float ax=screen[0],ay=screen[1];c.screen(s.xy[b],s.xy[b+1],corner);
            if(!Float.isFinite(ax)||!Float.isFinite(corner[0])||Math.hypot(corner[0]-ax,corner[1]-ay)<size*1.5f)continue;
            float x=(ax+corner[0])/2,y=(ay+corner[1])/2,angle=(float)Math.toDegrees(Math.atan2(corner[1]-ay,corner[0]-ax));
            RectF box=new RectF(x-r,y-r,x+r,y+r);
            if(box.left<0||box.right>f.width||box.top<top||box.bottom>bottom)continue;
            boolean collision=false;for(RectF other:occupied)if(RectF.intersects(other,box)){collision=true;break;}if(collision)continue;
            List<float[]> same=labelNames.get("\u2192");if(MapLayers.repeatsNearby(x,y,same))continue;
            if(same==null){same=new ArrayList<>();labelNames.put("\u2192",same);}same.add(new float[]{x,y});
            occupied.add(box);placed++;
            if(f.collect!=null){Placed pl=new Placed("\u2192",x,y,size,angle,ONEWAY_STYLE,1f);pl.wx=(s.xy[a]+s.xy[b])/2;pl.wy=(s.xy[a+1]+s.xy[b+1])/2;
                pl.ax=s.xy[a];pl.ay=s.xy[a+1];pl.bx=s.xy[b];pl.by=s.xy[b+1];pl.follow=true;pl.exact=s.exact;f.collect.add(pl);continue;}
            canvas.save();canvas.rotate(angle,x,y);drawOnewayArrow(canvas,x,y,size,f.night,paint);canvas.restore();
        }
    }
    /** A slim arrow pointing along +x, centred on (cx, cy), in a size x size box: dark on light by day. */
    static void drawOnewayArrow(Canvas canvas,float cx,float cy,float size,boolean night,Paint p){
        Path a=new Path();float h=size/2f,shaft=size*.09f,head=size*.30f;
        a.moveTo(cx-h*.85f,cy-shaft);a.lineTo(cx+h*.85f-head,cy-shaft);a.lineTo(cx+h*.85f-head,cy-head*.85f);a.lineTo(cx+h*.85f,cy);
        a.lineTo(cx+h*.85f-head,cy+head*.85f);a.lineTo(cx+h*.85f-head,cy+shaft);a.lineTo(cx-h*.85f,cy+shaft);a.close();
        Paint.Style was=p.getStyle();int colour=p.getColor();
        p.setStyle(Paint.Style.FILL);p.setColor(night?0xffaebdc7:0xff7d8a93);canvas.drawPath(a,p);
        p.setStyle(was);p.setColor(colour);
    }
    private void drawName(Canvas canvas,String text,float x,float y,float size,float angle,int style,float alpha,float w){
        int a=Math.round(alpha*255);
        canvas.save();canvas.rotate(angle,x,y-size/2);
        if(style>=2){
            float pad=dp(4);RectF r=new RectF(x-w/2-pad,y-size-dp(1),x+w/2+pad,y+dp(4));
            int bg=style==2?0xff2a64b7:style==3?0xff1f6b3a:0xffffffff, fg=style==2?0xffffffff:style==3?0xffffd34d:0xff1d1d1d;
            paint.setColor(bg);paint.setAlpha(a);canvas.drawRoundRect(r,dp(3),dp(3),paint);
            if(style==4){paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1));paint.setColor(0xff1d1d1d);paint.setAlpha(a);canvas.drawRoundRect(r,dp(3),dp(3),paint);paint.setStyle(Paint.Style.FILL);}
            paint.setColor(fg);paint.setAlpha(a);canvas.drawText(text,x-w/2,y,paint);
        }else{
            halo.setAlpha(Math.round(alpha*0xf2));canvas.drawText(text,x-w/2,y,halo);
            paint.setColor(style==0?color(0xff1f2d38,0xffeef4f8):color(0xff4a5862,0xffc9d6de));paint.setAlpha(a);canvas.drawText(text,x-w/2,y,paint);
        }
        canvas.restore();paint.setAlpha(255);
    }
    private void stroke(Canvas c,Path p,int color,float width){if(p.isEmpty())return;paint.setColor(color);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(width));c.drawPath(p,paint);}
    private void fill(Canvas c,Path p,int color){if(p.isEmpty())return;paint.setColor(color);paint.setStyle(Paint.Style.FILL);c.drawPath(p,paint);}
}
