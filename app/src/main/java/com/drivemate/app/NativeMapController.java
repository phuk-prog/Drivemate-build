package com.drivemate.app;
import android.app.Activity;
import android.graphics.*;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import java.util.*;
import java.util.concurrent.*;

/** Main map controller: native rendering and regional data, no external map SDK. */
final class NativeMapController implements DriveMap {
    private final Activity activity;private final NativeMapView view;private final Listener listener;
    private final ExecutorService worker=DriveWorkers.serial("dm-map-viewport",DriveWorkers.NORMAL);
    /** Road-detail and roadside loads run here, so a slow one never holds up the base map (which used to queue behind it). */
    private final ExecutorService overlayWorker=DriveWorkers.serial("dm-map-overlay",DriveWorkers.NORMAL);
    // Speculative route work never enters the foreground viewport queue. One running task,
    // one replaceable request; a reroute/stop invalidates old work before the next tile.
    private final ThreadPoolExecutor aheadWorker=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1),DriveWorkers.factory("dm-route-prefetch",DriveWorkers.BACKGROUND),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final DriveResourceController resources;
    private volatile int thermalStatus;
    private volatile boolean powerSaver;
    private void updateSpeculation(){if(!resources.optionalAllowed()){aheadGeneration.incrementAndGet();aheadWorker.getQueue().clear();}}
    private final java.util.concurrent.atomic.AtomicLong aheadGeneration=new java.util.concurrent.atomic.AtomicLong();
    private NativeMapScene current;
    private final NativeTileSource tileSource;
    private NativeMapScene verifiedRoute;
    private MappedRoadside roadside;
    private MappedSignals signals;

    private int viewportTop,viewportBottom;
    private List<GeoMath.Point> junctionContext=Collections.emptyList();
    private List<GeoMath.Point> route=Collections.emptyList();
    private GeoMath.Point destination,entrance,parked,center;
    private boolean night,traffic,busy;private volatile boolean disposed;
    // During active navigation the visible viewport and bounded route lookahead
    // replace broad speculative area warming, which competes for fetch/CPU time.
    private volatile boolean navigating;
    private int generation;
    private long requestedAt;

    private RoadDisplayHealth.State reported;
    /** At least one detail load has completed (successfully or not). */
    private volatile boolean loadFinished;
    private int detailRetries;
    /** Base map drawn underneath the verified route scene, so the screen is never blank around the route. */
    private NativeMapScene background;
    private GeoMath.Point backgroundAt;private double backgroundZoom=-1;
    /** Why the last detail load failed, or empty. Shown in diagnostics. */
    private volatile String lastDetailError="";
    /** DriveMate's GPU engine: OpenGL draws the whole map — areas, roads, route, names, markers and the car — and,
     *  while driving, runs the camera on its own thread. The view on top keeps gestures and status text. Null only on
     *  a phone without OpenGL ES 3 (the view then says the map cannot be drawn). */
    private final GlBaseView gl;
    private final View root;
    NativeMapController(Activity activity,Listener listener){
        this.activity=activity;this.listener=listener;resources=DriveResourceController.get(activity);view=new NativeMapView(activity);tileSource=new NativeTileSource(activity);
        if(GlBaseView.supported(activity)){
            gl=new GlBaseView(activity);
            android.widget.FrameLayout box=new android.widget.FrameLayout(activity);
            box.addView(gl,new android.widget.FrameLayout.LayoutParams(-1,-1));
            box.addView(view,new android.widget.FrameLayout.LayoutParams(-1,-1));
            view.setGpuBase(gl);root=box;
            // No other renderer: if the graphics chip fails, the view says so instead of showing a blank map.
            gl.setOnFailure(()->view.setGpuBase(null));
            watchHeat(activity);
        }else{gl=null;root=view;}
        view.setCameraChanged(()->prefetch(view.center()));
        view.setPaintListener(()->{
            // FAILED only after a detail load has finished with nothing drawn; never on the first frame.
            MapLoadHealth.Report report=MapLoadHealth.report(loadFinished,busy,view.roadsDrawn());
            if(report==MapLoadHealth.Report.NONE)return;
            RoadDisplayHealth.State state=report==MapLoadHealth.Report.READY?RoadDisplayHealth.State.READY:RoadDisplayHealth.State.FAILED;
            if(state!=reported){reported=state;view.post(()->{if(!disposed)listener.status(state,view.roadsDrawn());});}
        });
    }
    public View view(){return root;}
    /** The map view inside (gestures, camera, screen text); the GPU engine draws underneath it. */
    NativeMapView mapView(){return view;}
    /** The GPU engine (device benchmark), or null. */
    GlBaseView gpu(){return gl;}
    public double[] limitMarkerOffsets(){return view.limitMarkerOffsets();}
    public String engineName(){return "DriveMate (GPU)";}
    public void setOnUserGesture(Runnable r){view.setGesture(r);}
    public void setOnPinDrop(java.util.function.Consumer<GeoMath.Point> listener){view.setPinDrop(listener);}
    /** Pre-fetch map tiles around a place (Home, Work) in the background. */
    public void warmArea(GeoMath.Point p){
        if(disposed||p==null||navigating||!resources.optionalAllowed())return;
        final long ticket=aheadGeneration.get();
        aheadWorker.execute(()->{if(!disposed&&!navigating&&resources.optionalAllowed()&&ticket==aheadGeneration.get())tileSource.warm(p);});
    }
    public boolean nightMode(){return night;}
    public boolean hasRenderedRoads(){return view.roadsDrawn()>0;}
    public double currentZoom(){return view.zoom();}
    public void setVisible(boolean v){root.setVisibility(v?View.VISIBLE:View.INVISIBLE);}
    String debugStats(){return (gl!=null?gl.stats()+" · ":"")+tileSource.lastStats()+" · overlay "+(current==null?"none":current==verifiedRoute?"route":"box")+" · zoom "+String.format(java.util.Locale.UK,"%.1f",view.zoom());}
    public void setDebug(boolean on){view.setDebug(on?this::debugStats:null);}
        public String geometryDescription(){return current==null?"DriveMate native · regional detail unavailable"+(lastDetailError.isEmpty()?"":" ("+lastDetailError+")"):current.checkedEdges>0?"DriveMate native · verified route roads":"DriveMate native · regional roads";}
    public String routeAlignmentDiagnostic(){return current!=null&&current.checkedEdges>0?current.checkedEdges+" exact source edges":"unverified";}
    public void setHighDetailEnabled(boolean enabled){}
    public void setBuildings3D(boolean enabled){view.setBuildings(enabled);}
    public void setNavigationDetail(boolean value){
        if(navigating==value)return;
        navigating=value;
        view.setNavigating(value);
        // Invalidate queued preview warming before the first driving frame.
        aheadGeneration.incrementAndGet();aheadWorker.getQueue().clear();
    }
    public void setNightMode(boolean v){night=v;view.setNight(v);}
    public void setCamera(GeoMath.Point p,double z,double bearing){center=p;view.setCamera(p,z,bearing,0);prefetch(p);}
    public void setBrowseCamera(GeoMath.Point p,double z,double bearing,double pitch,double vehicleBearing){center=p;view.setCamera(p,z,bearing,pitch);prefetch(p);}
    public void setVehicle(GeoMath.Point p){view.setVehicle(p,Double.NaN);}
    public void setUnsnappedVehicle(GeoMath.Point p,double bearing){view.setVehicle(p,bearing);}
    public void followFrame(SmoothFollowCamera.Frame f){center=f.center;
        double zoom=junctionContext.isEmpty()?f.zoom:JunctionFraming.fitZoom(f.zoom,f.center,f.vehicle,junctionContext,f.bearing,f.tilt,view.getWidth(),view.getHeight(),viewportTop,viewportBottom,20);
        view.setCarAlong(f.along);view.setCamera(f.center,zoom,f.bearing,f.tilt);view.setVehicle(f.vehicle,f.travelBearing);prefetch(f.center);}
    public void setFollowViewport(int top,int bottom,GeoMath.Point junction,List<GeoMath.Point> context){viewportTop=top;viewportBottom=bottom;junctionContext=context==null?Collections.emptyList():new ArrayList<>(context);if(junction!=null){junctionContext=new ArrayList<>(junctionContext);junctionContext.add(junction);}pushFollow();}
    /** The driving camera the GPU thread is following, or null. */
    private SmoothFollowCamera renderFollow;
    @Override public boolean followOnRenderThread(SmoothFollowCamera camera){
        if(gl==null||view.gpuBase()==null)return false;
        if(camera!=renderFollow){renderFollow=camera;pushFollow();}
        return true;
    }
    private void pushFollow(){
        if(gl==null)return;
        gl.follow(renderFollow==null?null:new NativeMapView.Follow(renderFollow,Collections.unmodifiableList(new ArrayList<>(junctionContext)),viewportTop,viewportBottom,this::fromRenderThread));
    }
    /** A few times a second: where the GPU thread's camera is, for gestures, tile loading and the route ahead. */
    private void fromRenderThread(double[] at){
        if(disposed)return;
        view.syncFromGpu(at);center=view.center();
        prefetch(center);
    }
    private RouteRenderGeometry preparedRoute;
    public void previewRoute(List<GeoMath.Point> p,int top,int bottom,int side){if(p==route&&preparedRoute!=null)view.fitPrepared(preparedRoute,top,bottom,side);else view.fit(p,top,bottom,side);prefetch(view.center());}
    public void setConfirmedRouteProgress(double p){view.setProgressOnly(p);}
    public void setManeuverOffsets(double a,double b){view.setTurns(a,b);}
    public void setManeuverOffset(double a){view.setTurns(a,Double.NaN);}
    public void clearJunctionFraming(){junctionContext=Collections.emptyList();pushFollow();}
    public void updateCurrentRoad(GeoMath.Point p){}
    public void clearCurrentRoad(){}
    public void setBuildingContext(String endpoint,String source){}
    public void setDestination(GeoMath.Point p){destination=p;markers();}
    public void setDestinationLabel(String label){view.setDestinationLabel(label);}
    public void setEntrance(GeoMath.Point p){entrance=p;markers();}
    public void setParkedCar(GeoMath.Point p){parked=p;markers();}
    private void markers(){view.setMarkers(destination,entrance,parked);}
    public void setRouteEvents(List<RouteIntelligence.SpeedSection> speeds,List<RouteIntelligence.TrafficSection> traffic,boolean metric,long fetchedAt){view.setEvents(speeds,metric);view.setTraffic(traffic);}
    public void setLanes(List<RouteIntelligence.LaneSection> lanes){view.setLanes(lanes);}
    public void setTraffic(boolean v){traffic=v;if(!v)setLiveIncidents(null,0);}
    public boolean supportsLiveIncidents(){return traffic;}
    public void setLiveIncidents(List<LiveTrafficIncidents.Event> rows,long at){view.setIncidents(rows,at);}
    public void setSharedRoute(NativeMapScene scene,List<GeoMath.Point> path){setSharedRoute(scene,path,"");}
    public void setSharedRoute(NativeMapScene scene,List<GeoMath.Point> path,String provider){
        installRoute(scene,path,new RouteRenderGeometry(path));
    }
    @Override public void setPreparedRoute(TomTomApi.Route calculated){
        installRoute(calculated.nativeScene,calculated.points,calculated.renderGeometry);
    }
    private void installRoute(NativeMapScene scene,List<GeoMath.Point> path,RouteRenderGeometry geometry){
        generation++;aheadGeneration.incrementAndGet();aheadWorker.getQueue().clear();verifiedRoute=scene;current=scene;route=path==null?Collections.emptyList():path;preparedRoute=geometry;view.setSceneOnly(scene);view.setPreparedRoute(geometry);view.setRoadside(Collections.emptyList());if(scene!=null)roadFurniture(scene);
        // The base map is independent of the route and stays; only the overlay changes.
        overlayAt=null;prefetch(center!=null?center:view.center());
    }
    public void setBrowseGeometry(NativeMapScene scene){if(!route.isEmpty())return;current=scene;view.setSceneOnly(scene);if(scene!=null)roadFurniture(scene);}
    private void roadFurniture(NativeMapScene s){
        int gen=generation;overlayWorker.execute(()->{try{
            if(roadside==null)roadside=MappedRoadside.load(activity);if(signals==null)signals=MappedSignals.load(activity);
            double[] b=s.bounds;List<int[]> rows=roadside.nativePoints(b[1],b[0],b[3],b[2]);Set<String> seen=new HashSet<>();
            for(int[] row:rows)if(row[2]==4)seen.add(row[0]+":"+row[1]);
            for(int[] row:signals.nearby(b[1],b[0],b[3],b[2],1000))if(seen.add(row[0]+":"+row[1]))rows.add(new int[]{row[0],row[1],4});
            activity.runOnUiThread(()->{if(!disposed&&gen==generation&&current==s)view.setRoadside(rows);});
        }catch(Exception ignored){android.util.Log.w("DriveMateMap","NativeMapController:145 failed",ignored);}});
    }
    /**
     * Two layers, the same at every zoom:
     * 1. base map: the UK vector tiles (overzoomed past their top zoom), always drawn, never blank;
     * 2. overlay: Drivemate's exact road data on top, the verified route corridor while a native route
     *    is shown, otherwise the local road box at street zoom. The overlay never replaces the base.
     */
    public void prefetch(GeoMath.Point p){
        if(disposed||p==null)return;
        prefetchBase(p);
        prefetchOverlay(p);
    }
    private GeoMath.Point overlayAt;private boolean overlayBusy;
    private void prefetchOverlay(GeoMath.Point p){
        if(verifiedRoute!=null){if(current!=verifiedRoute){current=verifiedRoute;view.setSceneOnly(current);roadFurniture(current);}return;}
        // Browsing: the base map alone, identical at every zoom. Drivemate's exact road data is drawn
        // only along a route (above) and used for free-drive speed limits (setBrowseGeometry).
        if(!route.isEmpty()||!MapLayers.BROWSE_OVERLAY||view.zoom()<MapLayers.OVERLAY_MIN_ZOOM||overlayBusy)return;
        if(current!=null&&current.covers(p)&&overlayAt!=null&&GeoMath.distance(overlayAt,p)<MapLayers.OVERLAY_RELOAD_METRES)return;
        overlayBusy=true;overlayAt=p;int gen=generation;
        overlayWorker.execute(()->{
            NativeMapScene loaded=null;
            try{loaded=new NativeRegionalRouter(activity).roadContext(p).map;}catch(Exception ignored){android.util.Log.w("DriveMateMap","NativeMapController:168 failed",ignored);}
            final NativeMapScene result=loaded;
            activity.runOnUiThread(()->{overlayBusy=false;
                if(disposed||gen!=generation||result==null||!route.isEmpty())return;
                current=result;view.setSceneOnly(result);roadFurniture(result);});
        });
    }
    private boolean basePending,baseDeferred;
    private void prefetchBase(GeoMath.Point p){
        double zoom=view.zoom();
        if(background!=null&&background.covers(p)&&backgroundAt!=null&&Math.abs(backgroundZoom-zoom)<1
                &&GeoMath.distance(backgroundAt,p)<MapLayers.baseReloadMetres(zoom))return;
        long now=SystemClock.elapsedRealtime();
        // Never drop a request: a busy or too-soon load is re-run as soon as it can be, for wherever the map is then.
        if(busy){basePending=true;return;}
        if(requestedAt>0&&now-requestedAt<MapLayers.BASE_MIN_INTERVAL_MS){
            if(!baseDeferred){baseDeferred=true;view.postDelayed(()->{baseDeferred=false;if(!disposed)prefetch(view.center());},MapLayers.BASE_MIN_INTERVAL_MS-(now-requestedAt));}
            return;}
        requestedAt=now;busy=true;backgroundAt=p;backgroundZoom=zoom;int w=view.getWidth(),h=view.getHeight();
        worker.execute(()->{
            NativeMapScene loaded=null;boolean detailFailed=false;String detailError="";
            try{loaded=tileSource.load(p,zoom,w,h);
                // Show what loaded, and keep filling in the missing tiles.
                if(tileSource.missingTiles()>0){detailFailed=true;detailError=MapLoadHealth.partialReason(tileSource.missingTiles());}
                else if(resources.optionalAllowed())warmArea(p); // never delay visible-road delivery for speculative warming
            }catch(Exception failure){
                // Fall back to the coarse world overview, but remember why and retry the detail load.
                detailFailed=true;detailError=MapLoadHealth.reason(failure);
                try{loaded=tileSource.load(p,Math.min(6,zoom),w,h);}catch(Exception unavailable){android.util.Log.w("DriveMateMap","NativeMapController:196 failed",unavailable);}
            }
            final NativeMapScene result=loaded;final boolean failedDetail=detailFailed;final String failedReason=detailError;
            activity.runOnUiThread(()->{busy=false;loadFinished=true;
                if(basePending&&!disposed){basePending=false;view.post(()->prefetch(view.center()));}
               lastDetailError=failedDetail?failedReason:"";
                if(failedDetail&&!disposed){
                    long delay=MapLoadHealth.retryDelayMs(++detailRetries);
                    if(delay>0)view.postDelayed(()->{if(!disposed){backgroundAt=null;prefetch(view.center());}},delay);
                }else if(!failedDetail)detailRetries=0;
                view.setLoading(false);
                if(disposed||result==null)return;
                GeoMath.Point c=view.center();
                // Never replace useful current coverage with a superseded off-screen result.
                if(c!=null&&!result.covers(c)&&background!=null&&background.covers(c)){
                    backgroundAt=null;view.post(()->prefetch(view.center()));return;
                }
                // Keep useful old coverage under newly arrived partial tiles. Complete scenes
                // retire the old layer only after the GL renderer has their replacement meshes.
                if(!failedDetail||background==null||!background.covers(c)||result.covers(c)){
                    background=result;view.setBackgroundScene(result,failedDetail);
                }
                if(c!=null&&!result.covers(c)){backgroundAt=null;view.post(()->prefetch(view.center()));}
            });
        });
        if(background==null)view.setLoading(true);
    }
    /** Speculatively decode a bounded set of actual upcoming route tiles and prepare their GPU meshes. */
    public void prefetchRoute(List<GeoMath.Point> ahead){
        if(disposed||ahead==null||ahead.isEmpty()||view.center()==null)return;
        prefetch(view.center());
        if(!resources.optionalAllowed())return;
        final long ticket=aheadGeneration.incrementAndGet();
        final double z=view.zoom();
        final List<GeoMath.Point> targets=new ArrayList<>(ahead.subList(0,Math.min(ahead.size(),GpuXPolicy.MAX_PREFETCH_POINTS)));
        aheadWorker.execute(()->{
            try{
                List<List<NativeMapScene.Shape>> groups=tileSource.prefetchRoute(targets,z,()->!disposed&&ticket==aheadGeneration.get());
                if(gl!=null&&!disposed&&ticket==aheadGeneration.get())gl.prepare(groups);
            }catch(Exception ignored){android.util.Log.d("DriveMateMap","Route prefetch unavailable",ignored);}
        });
    }
    public String cacheStats(){return (gl!=null?gl.stats()+" · GL frames "+gl.framesDrawn()+" · ":"")+"DriveMate regional + GitHub vector cache · frames "+view.frameCount()+" · mean CPU draw "+String.format(java.util.Locale.ROOT,"%.1f ms",view.meanDrawNanos()/1e6)+" · max "+String.format(java.util.Locale.ROOT,"%.1f ms",view.maxDrawNanos()/1e6);}
    // The GPU map keeps drawing while a dialog (permissions, settings) covers part of the screen: it pauses on stop, not pause.
    public void onStart(){if(gl!=null)gl.onResume();}public void onPause(){}public void onStop(){aheadGeneration.incrementAndGet();aheadWorker.getQueue().clear();if(gl!=null)gl.onPause();}
    /** Coming back to the app: re-request tiles, since nothing else may move the camera. */
    public void onResume(){if(disposed)return;requestedAt=0;backgroundAt=null;overlayAt=null;GeoMath.Point c=view.center();if(c==null)c=center;if(c!=null)prefetch(c);view.invalidate();}
    public void onLowMemory(){
        resources.pressure();
        aheadGeneration.incrementAndGet();aheadWorker.getQueue().clear();tileSource.trimDecoded();
        // Drop the base map (it reloads); keep the route corridor, which is not re-fetchable here.
        background=null;backgroundAt=null;view.setBackgroundScene(null);
        if(route.isEmpty()){current=null;view.setSceneOnly(null);overlayAt=null;}
        GeoMath.Point c=view.center();if(c!=null)view.post(()->prefetch(c));
    }
    public void onSaveInstanceState(Bundle state){}
    public void onDestroy(){disposed=true;if(heatWatcher!=null&&Build.VERSION.SDK_INT>=29){try{((android.os.PowerManager)activity.getSystemService(android.content.Context.POWER_SERVICE)).removeThermalStatusListener(heatWatcher);}catch(RuntimeException ignored){}}if(gl!=null)gl.dispose();generation++;aheadGeneration.incrementAndGet();aheadWorker.shutdownNow();worker.execute(()->{try{aheadWorker.awaitTermination(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}tileSource.close();});worker.shutdown();overlayWorker.shutdown();if(saverWatcher!=null){try{activity.unregisterReceiver(saverWatcher);}catch(RuntimeException ignored){}saverWatcher=null;}}
    private android.os.PowerManager.OnThermalStatusChangedListener heatWatcher;
    /** The phone's heat (Android 10+): the GPU engine draws fewer frames, without 3D buildings or fades, when hot. */
    private android.content.BroadcastReceiver saverWatcher;
    private void watchHeat(Activity a){
        try{
            android.os.PowerManager pm=(android.os.PowerManager)a.getSystemService(android.content.Context.POWER_SERVICE);
            if(pm==null)return;
            resources.refreshPower();powerSaver=pm.isPowerSaveMode();gl.setBatterySaver(powerSaver);
            if(Build.VERSION.SDK_INT>=29){
                thermalStatus=pm.getCurrentThermalStatus();gl.setThermal(thermalStatus);
                heatWatcher=status->{resources.refreshPower();thermalStatus=status;if(gl!=null)gl.setThermal(status);updateSpeculation();};
                pm.addThermalStatusListener(a.getMainExecutor(),heatWatcher);
            }
            saverWatcher=new android.content.BroadcastReceiver(){@Override public void onReceive(android.content.Context c,android.content.Intent i){resources.refreshPower();powerSaver=pm.isPowerSaveMode();if(gl!=null)gl.setBatterySaver(powerSaver);updateSpeculation();}};
            a.registerReceiver(saverWatcher,new android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
        }catch(RuntimeException ignored){}
    }
    static Bitmap makeVehicleArrow(){Bitmap b=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);Path path=new Path();path.moveTo(50,6);path.lineTo(84,87);path.lineTo(50,68);path.lineTo(16,87);path.close();p.setColor(0xff007ac9);c.drawPath(path,p);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(6);p.setColor(Color.WHITE);c.drawPath(path,p);return b;}
}
