package com.drivemate.app;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import java.util.*;

/** The map's view for DriveMate's GPU engine ({@link GlBaseView} draws the whole map underneath): camera,
 * gestures, the marker snapshot handed to the GPU thread, and screen text (loading, diagnostics, credits).
 * No external map SDK and no second renderer. */
final class NativeMapView extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean loading;
    private NativeMapScene scene,background;
    private GeoMath.Point center,vehicle;
    private RouteRenderGeometry route;
    private double zoom=16,bearing=0,tilt=0,progress=0,turn=Double.NaN,secondTurn=Double.NaN,vehicleBearing=Double.NaN;
    private GeoMath.Point destination,entrance,parked;
    private String destinationLabel="";
    private boolean showBuildings=true,metric,navigating;
    private List<RouteIntelligence.SpeedSection> speeds=Collections.emptyList();
    private List<LiveTrafficIncidents.Event> incidents=Collections.emptyList();
    private long incidentAt;
    private Runnable gesture,paintListener,cameraChanged;
    private List<int[]> roadside=Collections.emptyList();
    private boolean extrude=true;
    private long frameCount,drawTotalNanos,drawMaxNanos;
    long frameCount(){return frameCount;}
    long meanDrawNanos(){return frameCount==0?0:drawTotalNanos/frameCount;}
    long maxDrawNanos(){return drawMaxNanos;}
    private boolean night;
    private int roadsDrawn,routeDrawn,buildingsDrawn;
    private float lastX,lastY,downX,downY;
    private boolean dragging;
    private void beginGesture(){if(!dragging){dragging=true;if(gesture!=null)gesture.run();}}
    private final ScaleGestureDetector scale;
    private final GestureDetector pinGesture;
    private java.util.function.Consumer<GeoMath.Point> pinDrop;
    void setPinDrop(java.util.function.Consumer<GeoMath.Point> value){pinDrop=value;}
    private void offerPin(float x,float y){
        if(center==null||pinDrop==null||dragging||scale.isInProgress())return;
        GeoMath.Point point=PinDropPolicy.ground(camera(),x,y,getWidth(),getHeight());
        if(point!=null){if(gesture!=null)gesture.run();pinDrop.accept(point);}
    }
    NativeMapView(Context context){
        super(context);setContentDescription("DriveMate map. Touch and hold to choose a destination. Accessibility long click chooses the map centre.");
        pinGesture=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent event){return true;}
            @Override public void onLongPress(MotionEvent event){if(event.getPointerCount()==1)offerPin(event.getX(),event.getY());}
        });
        setOnLongClickListener(v->{if(center==null||pinDrop==null)return false;NativeMapProjection.Camera c=camera();offerPin(c.anchorX,c.anchorY);return true;});
        scale=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){beginGesture();setZoom(zoom+Math.log(d.getScaleFactor())/Math.log(2));return true;}
        });
    }
    void setScene(NativeMapScene value){scene=value;changed();route=new RouteRenderGeometry(value==null?Collections.emptyList():value.route);if(value!=null&&!value.route.isEmpty()){center=route.at(route.length*.4);vehicle=center;}invalidate();}
    void setSceneOnly(NativeMapScene value){scene=value;changed();invalidate();}
    /** Base tiles drawn under the scene: areas everywhere, roads only where the scene has none. */
    void setBackgroundScene(NativeMapScene value){setBackgroundScene(value,false);}
    void setBackgroundScene(NativeMapScene value,boolean partial){
        // A partial replacement keeps the previous coverage. A complete replacement relies
        // on GlBaseView's GPU-ready fallback instead of drawing stale base tiles indefinitely.
        if(value==null||!partial)previous=null;
        else if(background!=null&&background!=value)previous=background;
        background=value;changed();invalidate();
    }
    /** The last base map, kept under the new one so areas already seen never blank out while tiles load. */
    private NativeMapScene previous;
    void setLoading(boolean value){if(loading!=value){loading=value;invalidate();}}
    private java.util.function.Supplier<String> debug;
    void setDebug(java.util.function.Supplier<String> value){debug=value;invalidate();}
    void setRoute(List<GeoMath.Point> value){setPreparedRoute(new RouteRenderGeometry(value));}
    void setPreparedRoute(RouteRenderGeometry value){route=value;progress=0;carAlong=Double.NaN;turn=secondTurn=Double.NaN;invalidate();}
    /** Route distance of the shown (predicted) car: signs it has passed are not drawn even before the next confirmed fix. */
    private double carAlong=Double.NaN;
    void setCarAlong(double along){if(Double.isFinite(along))carAlong=along;}
    void setVehicle(GeoMath.Point p,double direction){vehicle=p;vehicleBearing=direction;invalidate();}
    void setMarkers(GeoMath.Point d,GeoMath.Point e,GeoMath.Point p){destination=d;entrance=e;parked=p;invalidate();}
    void setDestinationLabel(String label){destinationLabel=label==null?"":label.trim();invalidate();}
    void setProgressOnly(double p){progress=Math.max(0,p);invalidate();}
    void setTurns(double a,double b){turn=a;secondTurn=b;invalidate();}
    void setEvents(List<RouteIntelligence.SpeedSection> s,boolean metric){speeds=s==null?Collections.emptyList():s;this.metric=metric;invalidate();}
    void setIncidents(List<LiveTrafficIncidents.Event> data,long at){incidents=data==null?Collections.emptyList():data;incidentAt=at;invalidate();}
    void setBuildings(boolean value){extrude=value;changed();invalidate();}
    void setRoadside(List<int[]> points){roadside=points==null?Collections.emptyList():points;invalidate();}
    void setNavigating(boolean value){
        if(navigating==value)return;
        navigating=value;hazardRows=null;corridorRoute=null;invalidate();
    }
    void setCameraChanged(Runnable r){cameraChanged=r;}
    void setGesture(Runnable callback){gesture=callback;}
    void setPaintListener(Runnable callback){paintListener=callback;}
    GeoMath.Point center(){return center;}
    void fit(List<GeoMath.Point> p,int top,int bottom,int side){
        if(p==null||p.size()<2)return;
        if(getWidth()<100||getHeight()<100){postDelayed(()->{if(getWidth()>=100&&getHeight()>=100)fit(p,top,bottom,side);},250);return;}
        double w=1,e=0,n=1,s=0;
        for(GeoMath.Point q:p){double x=NativeMapProjection.x(q.lon),y=NativeMapProjection.y(q.lat);w=Math.min(w,x);e=Math.max(e,x);n=Math.min(n,y);s=Math.max(s,y);}
        fitBounds(w,e,n,s,top,bottom,side);
    }
    void fitPrepared(RouteRenderGeometry geometry,int top,int bottom,int side){
        if(geometry==null||geometry.full().size()<2)return;
        if(getWidth()<100||getHeight()<100){postDelayed(()->{if(route==geometry&&getWidth()>=100&&getHeight()>=100)fitPrepared(geometry,top,bottom,side);},250);return;}
        fitBounds(geometry.west,geometry.east,geometry.north,geometry.south,top,bottom,side);
    }
    private void fitBounds(double w,double e,double n,double s,int top,int bottom,int side){
        NativeMapProjection.Fit fit=NativeMapProjection.fit(w,e,n,s,getWidth(),getHeight(),Math.max(top,labelTop),Math.max(bottom,labelBottom),side);
        setCamera(new GeoMath.Point(NativeMapProjection.lat(fit.y),NativeMapProjection.lon(fit.x)),fit.zoom,0,0);
        if(cameraChanged!=null)cameraChanged.run();
    }
    void setZoom(double value){zoom=Math.max(2,Math.min(21,value));invalidate();if(cameraChanged!=null)cameraChanged.run();}
    double zoom(){return zoom;}
    void setNight(boolean value){night=value;changed();invalidate();}
    void setCamera(GeoMath.Point p,double z,double bearing,double tilt){if(p==null)return;if(flingVx!=0||flingVy!=0)stopFling();center=p;zoom=Math.max(2,Math.min(21,z));this.bearing=bearing;this.tilt=tilt;invalidate();}
    void setProgress(double value,GeoMath.Point vehicle,double turnOffset){progress=Math.max(0,value);this.vehicle=vehicle;turn=turnOffset;invalidate();}
    double bearing(){return bearing;}
    double[] limitMarkerOffsets(){return gpu!=null?gpu.shownLimits().clone():new double[0];}
    /** Where the GPU thread's driving camera is now (kept for gestures, tile loading and diagnostics); no redraw. */
    void syncFromGpu(double[] c){
        if(c==null||c.length<9)return;center=new GeoMath.Point(c[0],c[1]);zoom=c[2];bearing=c[3];tilt=c[4];
        vehicle=Double.isFinite(c[5])?new GeoMath.Point(c[5],c[6]):vehicle;vehicleBearing=c[7];setCarAlong(c[8]);
    }
    int roadsDrawn(){return gpu!=null?gpu.roadsDrawn():roadsDrawn;}int routeDrawn(){return routeDrawn;}int buildingsDrawn(){return buildingsDrawn;}
    private float dp(float n){return n*getResources().getDisplayMetrics().density;}
    private int color(int day,int dark){return night?dark:day;}
    private NativeMapProjection.Camera camera(){return new NativeMapProjection.Camera(center.lat,center.lon,zoom,bearing,tilt,getWidth(),getHeight());}
    private int contentVersion;private int labelTop,labelBottom;
    private void changed(){contentVersion++;}
    /** Rows of the screen covered by the search bar / panels; names are kept out of them. */
    void setLabelInsets(int top,int bottom){if(top!=labelTop||bottom!=labelBottom){labelTop=top;labelBottom=bottom;changed();invalidate();}}
    /** One frame for DriveMate's GPU engine: the whole map — areas, roads, route, names and every marker. */
    static final class GpuFrame{
        NativeMapProjection.Camera camera;List<NativeMapScene> scenes;double zoom,tilt,progress;boolean night,extrude;float density;
        List<GeoMath.Point> route;List<RouteIntelligence.TrafficSection> traffic;List<NativeBaseRenderer.Placed> labels;
        /** For placing names on the GPU thread. */
        NativeMapScene scene,background,previous;int width,height,labelTop,labelBottom;boolean showBuildings;
        Overlay overlay;
        /** The same frame seen from another camera (the GPU thread's driving camera). */
        GpuFrame with(NativeMapProjection.Camera c,double z,double t){
            GpuFrame g=new GpuFrame();g.camera=c;g.zoom=z;g.tilt=t;g.scenes=scenes;g.progress=progress;g.night=night;g.extrude=extrude;g.density=density;
            g.route=route;g.traffic=traffic;g.labels=labels;g.scene=scene;g.background=background;g.previous=previous;g.width=width;g.height=height;
            g.labelTop=labelTop;g.labelBottom=labelBottom;g.showBuildings=showBuildings;g.overlay=overlay;return g;
        }
    }
    /** Everything drawn over the map, as a snapshot the GPU thread can read while this view changes it. */
    static final class Overlay{
        RouteRenderGeometry route;double progress,turn,secondTurn;
        List<RouteIntelligence.SpeedSection> speeds;boolean metric;
        List<RouteIntelligence.LaneSection> lanes;
        /** Hazards on the road ahead (already filtered to the route). */
        List<int[]> roadside;
        List<GeoMath.Point> incidents;
        GeoMath.Point destination,entrance,parked;String destinationLabel;
        GeoMath.Point vehicle;double vehicleBearing;
    }
    /** The driving camera handed to the GPU thread: it asks for a frame at every screen refresh. */
    static final class Follow{
        final SmoothFollowCamera camera;final List<GeoMath.Point> junctionContext;final int top,bottom;
        /** Told (on the main thread, a few times a second) where the camera is: lat, lon, zoom, bearing, tilt, car lat, car lon, car bearing, car along. */
        final java.util.function.Consumer<double[]> sync;
        Follow(SmoothFollowCamera camera,List<GeoMath.Point> junctionContext,int top,int bottom,java.util.function.Consumer<double[]> sync){
            this.camera=camera;this.junctionContext=junctionContext;this.top=top;this.bottom=bottom;this.sync=sync;}
    }
    /** DriveMate's own GPU engine: the whole map, including markers and the car. This view keeps gestures and status text. */
    interface GpuBase{
        void frame(GpuFrame frame);
        int roadsDrawn();
        String stats();
        void prepare(List<List<NativeMapScene.Shape>> groups);
        /** Drive the camera on the GPU thread (null: this view drives it). */
        void follow(Follow follow);
        boolean following();
        /** Route distances of the speed-limit signs drawn in the last frame. */
        double[] shownLimits();
        /** The camera of the last frame drawn: lat, lon, zoom, bearing, tilt; or null. */
        double[] lastCamera();
    }
    private GpuBase gpu;
    private List<RouteIntelligence.TrafficSection> traffic=Collections.emptyList();
    void setTraffic(List<RouteIntelligence.TrafficSection> value){traffic=value==null?Collections.emptyList():value;invalidate();}
    private List<RouteIntelligence.LaneSection> lanes=Collections.emptyList();
    void setLanes(List<RouteIntelligence.LaneSection> value){lanes=value==null?Collections.emptyList():value;invalidate();}
    void setGpuBase(GpuBase base){gpu=base;changed();invalidate();}
    /** Snapshot of the markers for the GPU thread. */
    private Overlay overlay(){
        Overlay o=new Overlay();
        o.route=route;o.progress=progress;o.turn=turn;o.secondTurn=secondTurn;o.speeds=speeds;o.metric=metric;o.lanes=lanes;
        o.roadside=visibleHazards();
        List<GeoMath.Point> inc=new ArrayList<>();long now=System.currentTimeMillis();
        List<GeoMath.Point> track=hazardTrack();
        if(now-incidentAt>=0&&now-incidentAt<=LiveTrafficIncidents.MAX_AGE_MS)
            for(LiveTrafficIncidents.Event event:incidents)
                if(event.present(now)&&!event.points.isEmpty()&&RouteHazardVisibility.contains(track,event.points.get(0)))
                    inc.add(event.points.get(0));
        o.incidents=inc;
        o.destination=destination;o.entrance=entrance;o.parked=parked;o.destinationLabel=destinationLabel;
        o.vehicle=vehicle;o.vehicleBearing=vehicleBearing;
        return o;
    }
    // Route geometry and roadside rows are replaced, not edited, by the controller.
    // Reuse the exact same filtered snapshot across repeated UI draws at the same
    // confirmed progress; camera motion alone must not repeat the corridor scan.
    private RouteRenderGeometry hazardRoute;
    private List<int[]> hazardRows;
    private double hazardProgress=Double.NaN;
    private List<int[]> cachedHazards=Collections.emptyList();
    private List<int[]> visibleHazards(){
        if(!navigating)return Collections.emptyList();
        if(hazardRoute==route&&hazardRows==roadside&&Double.compare(hazardProgress,progress)==0)return cachedHazards;
        ArrayList<int[]> hazards=new ArrayList<>();
        List<GeoMath.Point> track=roadside.isEmpty()?null:hazardTrack();
        for(int[] row:roadside){
            if(row==null||row.length<2||!RouteHazardVisibility.contains(track,new GeoMath.Point(row[0]/1e7,row[1]/1e7)))continue;
            hazards.add(row);
        }
        hazardRoute=route;hazardRows=roadside;hazardProgress=progress;
        cachedHazards=Collections.unmodifiableList(hazards);
        return cachedHazards;
    }
    // Publish the same immutable list until a scene actually changes; no regrouping on every camera frame.
    private NativeMapScene layersPrevious,layersBackground,layersScene;
    private List<NativeMapScene> cachedLayers;
    private List<NativeMapScene> renderLayers(){
        if(cachedLayers==null||layersPrevious!=previous||layersBackground!=background||layersScene!=scene){
            ArrayList<NativeMapScene> layers=new ArrayList<>(3);
            if(previous!=null&&previous!=background)layers.add(previous);
            if(background!=null)layers.add(background);
            if(scene!=null&&scene!=background&&scene!=previous)layers.add(scene);
            cachedLayers=Collections.unmodifiableList(layers);
            layersPrevious=previous;layersBackground=background;layersScene=scene;
        }
        return cachedLayers;
    }
    GpuBase gpuBase(){return gpu;}
    private void drawBase(Canvas canvas,NativeMapProjection.Camera c){
        if(gpu!=null){
            List<NativeMapScene> layers=renderLayers();
            // Names are placed (priority, no overlaps, along roads, shields, fade) and drawn on the GPU thread.
            GpuFrame g=new GpuFrame();
            g.camera=c;g.scenes=layers;g.zoom=zoom;g.tilt=tilt;g.night=night;g.extrude=extrude&&showBuildings;g.density=getResources().getDisplayMetrics().density;
            g.route=route==null?null:route.full();g.progress=progress;g.traffic=traffic;
            g.scene=scene;g.background=background;g.previous=previous;g.width=getWidth();g.height=getHeight();g.labelTop=labelTop+(int)dp(24);g.labelBottom=labelBottom;g.showBuildings=showBuildings;
            g.overlay=overlay();
            gpu.frame(g);
            roadsDrawn=gpu.roadsDrawn();buildingsDrawn=0;
        }
    }
    private final ViewTreeObserver.OnGlobalLayoutListener insetWatcher=this::measureInsets;
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();getViewTreeObserver().addOnGlobalLayoutListener(insetWatcher);}
    @Override protected void onDetachedFromWindow(){getViewTreeObserver().removeOnGlobalLayoutListener(insetWatcher);super.onDetachedFromWindow();}
    /** Finds full-width overlays (search bar, panels) drawn over the map and keeps names clear of them. */
    private void measureInsets(){
        int[] me=new int[2],it=new int[2];getLocationOnScreen(me);int h=getHeight(),w=getWidth(),top=0,bottom=0;
        if(h==0||w==0)return;
        // The GPU wrapper adds an extra parent: actual instruction and trip panels
        // are siblings of mapHost, not siblings of the wrapper.
        View host=this;
        for(int depth=0;depth<3&&host.getParent() instanceof ViewGroup;depth++){
            ViewGroup root=(ViewGroup)host.getParent();
            for(int i=0;i<root.getChildCount();i++){View v=root.getChildAt(i);
                if(v==host||v.getVisibility()!=View.VISIBLE||v.getAlpha()<.1f||v.getWidth()<w*.6f||v.getHeight()==0)continue;
                v.getLocationOnScreen(it);int vt=it[1]-me[1],vb=vt+v.getHeight();
                if(vt<=h*.15f&&vb<h*.6f)top=Math.max(top,vb);
                else if(vb>=h*.85f&&vt>h*.4f)bottom=Math.max(bottom,h-vt);
            }
            host=root;
        }
        setLabelInsets(top,bottom);
    }
    @Override protected void onDraw(Canvas canvas){
        long frameStart=System.nanoTime();
        super.onDraw(canvas);routeDrawn=0;
        if(gpu==null){
            // DriveMate's GPU engine is the only renderer: say why there is no map rather than show a blank one.
            canvas.drawColor(color(0xffeef1e9,0xff132634));
            String t="This phone's graphics can't draw DriveMate's map (needs OpenGL ES 3)";
            paint.setTextSize(dp(13));paint.setStyle(Paint.Style.FILL);paint.setColor(color(0xff10202d,0xffffffff));
            canvas.drawText(t,Math.max(dp(8),getWidth()/2f-paint.measureText(t)/2),getHeight()*.5f,paint);
            return;
        }
        if(center==null||getWidth()==0)return;
        drawBase(canvas,camera());
        routeDrawn=route!=null&&route.full().size()>1?1:0;
        statusText(canvas,frameStart);
    }
    /** Loading chip, diagnostics line and map credits: screen text, not part of the map. */
    private void statusText(Canvas canvas,long frameStart){
        if(scene==null&&background==null||loading){
            // A small status chip, never a bare error line across the map.
            String t=loading?"Loading map…":"Map not available here yet";
            paint.setTextSize(dp(13));paint.setTypeface(Typeface.DEFAULT_BOLD);paint.setStyle(Paint.Style.FILL);float w=paint.measureText(t);
            RectF chip=new RectF(getWidth()/2f-w/2-dp(12),getHeight()*.5f-dp(16),getWidth()/2f+w/2+dp(12),getHeight()*.5f+dp(14));
            paint.setColor(color(0xee0f2236,0xee0f2236));canvas.drawRoundRect(chip,dp(15),dp(15),paint);
            paint.setColor(Color.WHITE);canvas.drawText(t,chip.left+dp(12),chip.bottom-dp(10),paint);paint.setTypeface(Typeface.DEFAULT);
        }
        if(debug!=null){
            String t=debug.get()+String.format(java.util.Locale.UK," · draw %.1f ms",(System.nanoTime()-frameStart)/1e6);
            paint.setTextSize(dp(10));paint.setTypeface(Typeface.MONOSPACE);paint.setStyle(Paint.Style.FILL);float w=paint.measureText(t);
            paint.setColor(0xcc000000);float dy=getHeight()*.42f;canvas.drawRect(0,dy-dp(13),Math.min(getWidth(),w+dp(12)),dy+dp(4),paint);
            paint.setColor(Color.WHITE);canvas.drawText(t,dp(6),dy,paint);paint.setTypeface(Typeface.DEFAULT);
        }
        long elapsed=System.nanoTime()-frameStart;frameCount++;drawTotalNanos+=elapsed;drawMaxNanos=Math.max(drawMaxNanos,elapsed);
        if(paintListener!=null)paintListener.run();
        drawAttribution(canvas);
    }
    /** Map credit required by the OpenStreetMap licence (ODbL). Drawn at the top right, just under the instruction
     *  card: at the bottom the trip panel hid it. DriveMate's own map uses OpenStreetMap data only. */
    static final String ATTRIBUTION="© OpenStreetMap contributors";
    private void drawAttribution(Canvas canvas){
        paint.setStyle(Paint.Style.FILL);paint.setTextSize(dp(10));paint.setTypeface(Typeface.DEFAULT);
        float w=paint.measureText(ATTRIBUTION),x=getWidth()-w-dp(10),y=labelTop+dp(16);
        paint.setColor(color(0xb3ffffff,0xb30d1b28));canvas.drawRect(x-dp(4),y-dp(11),x+w+dp(4),y+dp(4),paint);
        paint.setColor(color(0xff344451,0xfff1f4f5));canvas.drawText(ATTRIBUTION,x,y,paint);
    }
    static final double TURN_ARROW_BEFORE_METRES=35,TURN_ARROW_AFTER_METRES=30,TURN_ARROW_MERGE_METRES=110;
    private RouteRenderGeometry corridorRoute;
    private double corridorProgress=Double.NaN;
    private List<GeoMath.Point> corridor=Collections.emptyList();
    /** Only the remaining route ahead during active navigation; preview/browse has no corridor. */
    private List<GeoMath.Point> hazardTrack(){
        if(!navigating||route==null)return Collections.emptyList();
        if(corridorRoute!=route||Double.compare(corridorProgress,progress)!=0){
            corridor=RouteHazardVisibility.track(true,route.full(),progress);
            corridorRoute=route;corridorProgress=progress;
        }
        return corridor;
    }
    private VelocityTracker velocity;private float flingVx,flingVy;private long flingAt;
    private final Runnable flingStep=new Runnable(){@Override public void run(){
        long now=android.os.SystemClock.uptimeMillis();float dt=Math.min(.05f,(now-flingAt)/1000f);flingAt=now;
        float decay=(float)Math.exp(-4.2*dt);flingVx*=decay;flingVy*=decay;
        if(center==null||Math.hypot(flingVx,flingVy)<dp(40)){if(cameraChanged!=null)cameraChanged.run();return;}
        NativeMapProjection.Camera c=camera();center=c.unproject(c.anchorX-flingVx*dt,c.anchorY-flingVy*dt);invalidate();dragLoad();postOnAnimation(this);
    }};
    private long dragNotifiedAt;
    /** Loads tiles while dragging or flinging, not only when the finger lifts. */
    private void dragLoad(){long now=android.os.SystemClock.uptimeMillis();if(now-dragNotifiedAt>=MapLayers.DRAG_LOAD_INTERVAL_MS&&cameraChanged!=null){dragNotifiedAt=now;cameraChanged.run();}}
    private void stopFling(){removeCallbacks(flingStep);flingVx=flingVy=0;}
    @Override public boolean onTouchEvent(android.view.MotionEvent e){
        pinGesture.onTouchEvent(e);scale.onTouchEvent(e);if(center==null)return true;
        if(velocity==null)velocity=VelocityTracker.obtain();velocity.addMovement(e);
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            // The GPU thread has been moving the camera: start the gesture from where the map is on screen now.
            if(gpu!=null&&gpu.following()){double[] cam=gpu.lastCamera();if(cam!=null){center=new GeoMath.Point(cam[0],cam[1]);zoom=cam[2];bearing=cam[3];tilt=cam[4];}}
            stopFling();dragging=false;downX=lastX=e.getX();downY=lastY=e.getY();return true;}
        // A second finger (pinch) or lifting one of two: restart from the remaining finger so the map never jumps.
        if(e.getActionMasked()==MotionEvent.ACTION_POINTER_DOWN||e.getActionMasked()==MotionEvent.ACTION_POINTER_UP){
            int keep=e.getActionMasked()==MotionEvent.ACTION_POINTER_UP&&e.getActionIndex()==0?1:0;lastX=e.getX(keep);lastY=e.getY(keep);return true;}
        if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){
            boolean fling=false;
            if(dragging&&e.getActionMasked()==MotionEvent.ACTION_UP&&!scale.isInProgress()&&e.getPointerCount()==1){
                velocity.computeCurrentVelocity(1000);flingVx=velocity.getXVelocity();flingVy=velocity.getYVelocity();
                if(Math.hypot(flingVx,flingVy)>dp(350)&&tilt<.5){fling=true;flingAt=android.os.SystemClock.uptimeMillis();postOnAnimation(flingStep);}
            }
            velocity.recycle();velocity=null;
            if(dragging&&!fling&&cameraChanged!=null)cameraChanged.run();
            if(!dragging&&e.getActionMasked()==MotionEvent.ACTION_UP)performClick();
            dragging=false;return true;}
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
            float x=e.getX(),y=e.getY();
            if(!dragging&&MapFollowPolicy.deliberateDrag(Math.hypot(x-downX,y-downY),ViewConfiguration.get(getContext()).getScaledTouchSlop()))beginGesture();
            if(!dragging)return true;
            if(!scale.isInProgress()&&e.getPointerCount()==1){NativeMapProjection.Camera c=camera();center=c.unproject(c.anchorX+lastX-x,c.anchorY+lastY-y);invalidate();}
            lastX=x;lastY=y;dragLoad();return true;
        }
        return true;
    }
}
