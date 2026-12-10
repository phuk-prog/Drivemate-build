package com.drivemate.app;

import static com.drivemate.app.GlShaders.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.opengles.GL10;

/**
 * DriveMate's own GPU map engine (OpenGL ES 3).
 *
 * Each tile is tessellated once on a background thread ({@link GlTessellator}) and uploaded once; a frame is then a
 * camera matrix per tile. The projection is the same pinhole model as {@link NativeMapProjection}, so the classic
 * view on top (turn arrow, signs, pin, car, gestures) lines up exactly.
 *
 * Drawn here, in order: land and water, road casings, road fills, bridges, raised buildings (when tilted and
 * close), the route (grey behind the car, blue ahead, amber/red where traffic is slow or stopped), place and
 * road names (placed by {@link NativeBaseRenderer} on this thread: priority, no overlaps, along the road,
 * road-number shields, fade-in), then everything on top: the turn arrow, speed-limit signs, lane board, roadside
 * hazards, incidents, the destination pin, place markers and the car.
 *
 * Like Google Maps and Waze, the whole picture is made on this drawing thread. While driving, the camera is
 * worked out here at every screen refresh from {@link SmoothFollowCamera} (handed over with
 * {@link #follow}), so nothing on the app's main thread — a dialog, a search, a busy moment — can make the map
 * stutter. Names and markers use bounded texture pages with navigation symbols isolated from street-name churn. The frame
 * rate follows the road: 60 fps when the view is turning or zooming at a junction, 30 fps on a steady straight
 * road, and lower again, without 3D buildings or fades, when the phone reports it is getting hot.
 *
 * Road edges are anti-aliased in the shader on every phone; new tiles fade in; day and night colours cross-fade;
 * caches are sized to the phone; a lost GL context is rebuilt from the CPU copies.
 */
final class GlBaseView extends GLSurfaceView implements NativeMapView.GpuBase {
    private static final String TAG = "DriveMateGPU";
    private static final long TILE_FADE_MS = 280, NIGHT_FADE_MS = 1500, KEEP_DRAWING_MS = 450;
    /**
     * This round's engine improvements (periodic name placement, upload budget, real road widths, horizon haze,
     * distant detail). Always on in the app; the device benchmark turns them off and on in turn, in the same
     * process on the same machine, so before/after is measured fairly.
     */
    static volatile boolean improvements = true;
    /** Lane markings are laid on the road in the steep 3D view, from this tilt, for a turn within this many metres. */
    static final double LANE_ROAD_MIN_TILT = 48, LANE_ROAD_METRES = 260, LANE_WIDTH_METRES = 3.4;
    /** The 3D car replaces the flat arrow once the camera is tilted past this, and is about this long on screen. */
    /** How often the main thread is told where the driving camera is (gestures, tile loading). */
    private static final long SYNC_MS = 250;
    /** Frame rates while driving: steady road, turning/zooming, and when the phone is hot. */
    static final int FPS_CRUISE = 30, FPS_MOVING = 60, FPS_HOT = 30, FPS_VERY_HOT = 20;
    /** Android's battery saver is on: drawing the map is the biggest battery cost of navigation (Google Navigation
     *  SDK lowers its frame rate in power-saving mode too), so the driving map draws at most this often. */
    static final int FPS_BATTERY_SAVER = 20;
    private volatile boolean batterySaver;
    void setBatterySaver(boolean on) { batterySaver = on; requestRender(); }

    private final DriveResourceController resources;
    private final int maxMeshes, maxTextures;
    private final long maxMeshBytes;
    private final GpuMeshDiskCache diskMeshes;
    private final java.util.concurrent.atomic.AtomicLong diskMeshHits=new java.util.concurrent.atomic.AtomicLong(), diskMeshMisses=new java.util.concurrent.atomic.AtomicLong();
    private long cpuMeshBytes, readyMeshBytes;
    private Set<Object> activeGroups = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile long residentMeshBytes, droppedTileJobs;
    private volatile int tileJobs, peakTileJobs;
    int peakTileJobs() { return peakTileJobs; }
    private volatile boolean disposed; // writes guarded by lock
    private volatile NativeMapView.GpuFrame next;
    private volatile long lastFrameAt;
    private volatile int segmentsDrawn, meshesReady, meshesPending, labelsDrawn, texturesHeld;
    private volatile long gpuFrameNanos, worstFrameNanos;
    private volatile long routeMeshBuilds, uploadBytes;
    private volatile int roadDrawCalls, batchedRoadTiles;
    private volatile String graphicsDevice="unknown";
    private volatile float renderedRouteProgress = Float.NaN;
    float renderedRouteProgress() { return renderedRouteProgress; }
    long routeMeshBuilds() { return routeMeshBuilds; }
    long uploadBytes() { return uploadBytes; }
    private volatile float fps;
    private volatile NativeMapView.Follow follow;
    private volatile double[] shownLimits = new double[0];
    private volatile double[] lastCamera;
    /** PowerManager thermal status (0 none … 6 shutdown). */
    private volatile int thermal;
    private volatile int targetFps;
    private volatile float refreshRate;
    private volatile int visualQuality;
    int visualQuality() { return visualQuality; }
    /** Tiles on screen are prepared first, then the ones around it, then the route ahead (newest first within each). */
    private final java.util.concurrent.ThreadPoolExecutor tessellator = new java.util.concurrent.ThreadPoolExecutor(2, 2, 0,
            java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.PriorityBlockingQueue<>(), DriveWorkers.factory("dm-gpu-tessellate",DriveWorkers.NORMAL+2));
    static final int ON_SCREEN = 0, NEARBY = 1, AHEAD = 2;
    private final java.util.concurrent.atomic.AtomicLong jobs = new java.util.concurrent.atomic.AtomicLong();
    private final class Job implements Runnable, Comparable<Job> {
        final List<NativeMapScene.Shape> group; final int priority; final long seq = jobs.incrementAndGet();
        final GlTessellator.Mesh[] partial;
        Job(List<NativeMapScene.Shape> group, int priority, GlTessellator.Mesh[] partial) { this.group = group; this.priority = priority; this.partial=partial; }
        @Override public int compareTo(Job o) {
            if(priority!=o.priority)return Integer.compare(priority,o.priority);
            // Visible road work is queued nearest first; do not reverse it or starve older visible jobs.
            return priority==ON_SCREEN?Long.compare(seq,o.seq):Long.compare(o.seq,seq);
        }
        @Override public void run() {
            // Restore normal CPU priority only for the first visible road pass. Optional scenery and
            // prefetch keep the lower priority so they cannot compete unnecessarily with guidance.
            try { android.os.Process.setThreadPriority(priority==ON_SCREEN?DriveWorkers.NORMAL:DriveWorkers.NORMAL+2); }
            catch(RuntimeException ignored){}
            try { tessellate(this); }
            finally {
                try { android.os.Process.setThreadPriority(DriveWorkers.NORMAL+2); }
                catch(RuntimeException ignored){}
            }
        }
    }
    private final Object lock = new Object();
    // Persistent display meshes are optional: never make visible tessellation wait for disk writes.
    private final java.util.concurrent.ExecutorService meshWriter=DriveWorkers.latest("dm-mesh-write",DriveWorkers.BACKGROUND);
    private final java.util.concurrent.ExecutorService labelWorker = DriveWorkers.serial("dm-label-placement",DriveWorkers.BACKGROUND);
    private final java.util.concurrent.ExecutorService batchWorker=DriveWorkers.serial("dm-road-batch",DriveWorkers.BACKGROUND);
    /** Finished CPU meshes waiting for upload, and CPU meshes kept for re-upload after a context loss. */
    private final Map<Object, GlTessellator.Mesh[]> ready = new IdentityHashMap<>();
    private final LinkedHashMap<Object, GlTessellator.Mesh[]> cpu = new LinkedHashMap<>(64, .75f, true);
    /** Tiles queued for tessellation, with their best priority. */
    private final Map<Object, Job> pending = new IdentityHashMap<>();
    static final int MAX_TILE_JOBS = 128;
    /** Each tile's world bounds {w, n, e, s}, so it can be prioritised before it has a mesh (GL thread). */
    private final Map<Object, double[]> bounds = new IdentityHashMap<>();

    static boolean supported(Context context) {
        android.app.ActivityManager am = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        return am != null && am.getDeviceConfigurationInfo().reqGlEsVersion >= 0x30000;
    }

    GlBaseView(Context context) {
        super(context);
        Log.i(TAG, "DriveMate GPU engine starting");
        resources=DriveResourceController.get(context);
        int memory=resources.memoryClass;
        // Caches sized to the phone: fewer tiles kept on low-memory phones.
        maxMeshes = memory >= 384 ? 300 : memory >= 256 ? 240 : memory >= 192 ? 180 : 110;
        maxTextures = memory >= 256 ? 420 : 240;
        maxMeshBytes = (memory >= 384 ? 96L : memory >= 256 ? 64L : memory >= 192 ? 48L : 24L) * 1024 * 1024;
        float hz = 60;
        try {
            android.view.WindowManager wm = (android.view.WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) hz = wm.getDefaultDisplay().getRefreshRate();
        } catch (RuntimeException ignored) { }
        refreshRate = hz >= 30 && hz <= 240 ? hz : 60;
        diskMeshes=new GpuMeshDiskCache(new java.io.File(context.getCacheDir(),"gpu-x-mesh-v1"));
        setEGLContextClientVersion(3);
        setEGLConfigChooser(new Chooser());
        setPreserveEGLContextOnPause(true);
        setRenderer(new Renderer());
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }

    // ---------------------------------------------------------------- NativeMapView.GpuBase

    @Override public void frame(NativeMapView.GpuFrame f) {
        next = f;
        lastFrameAt = SystemClock.uptimeMillis();
        requestRender();
    }

    @Override public int roadsDrawn() { return segmentsDrawn; }

    @Override public String stats() {
        return String.format(java.util.Locale.UK, "GPU %.0f fps (target %d%s) · GL CPU %.1f ms (worst %.1f) · tiles %d, preparing %d · %,d road segments · %d names · %d cached pictures",
                fps, targetFps, thermal >= 2 ? ", hot" : "", gpuFrameNanos / 1e6, worstFrameNanos / 1e6, meshesReady, meshesPending, segmentsDrawn, labelsDrawn, texturesHeld) + String.format(java.util.Locale.UK, " · meshes %.1f MiB · jobs %d · cancelled/dropped %d · route builds %d · quality %d", residentMeshBytes / 1048576.0, tileJobs, droppedTileJobs, routeMeshBuilds, visualQuality) + " · disk meshes "+diskMeshHits.get()+" hit / "+diskMeshMisses.get()+" miss · road draws "+roadDrawCalls+" · batched tiles "+batchedRoadTiles+" · "+graphicsDevice;
    }

    /** Drive the camera on this thread at every screen refresh (null: the main thread sets it with frame()). */
    @Override public void follow(NativeMapView.Follow f) {
        boolean was = follow != null;
        follow = f;
        if (was != (f != null)) setRenderMode(f != null ? RENDERMODE_CONTINUOUSLY : RENDERMODE_WHEN_DIRTY);
        requestRender();
    }

    @Override public boolean following() { return follow != null; }

    @Override public double[] shownLimits() { return shownLimits; }

    @Override public double[] lastCamera() { double[] c = lastCamera; return c == null ? null : c.clone(); }

    /** The phone's thermal status (PowerManager): from MODERATE fewer frames, no 3D buildings and no fades. */
    void setThermal(int status) { thermal = status; requestRender(); }

    // ---- benchmark recorder: draw time and start time of each GPU frame (for the device benchmark)
    private static final int BENCH = 2048;
    private final long[] benchDraw = new long[BENCH], benchAt = new long[BENCH];
    private int benchCount;
    private final Object benchLock = new Object();
    void benchReset() { synchronized (benchLock) { benchCount = 0; } }
    /** GL-thread CPU submission times and start-to-start gaps, NOT GPU completion or presentation timestamps. */
    double[] benchStats() {
        int n; double[] draw, gap; double span;
        int over33 = 0, over50 = 0;
        synchronized (benchLock) {
            n = Math.min(benchCount, BENCH);
            if (n < 2) return new double[]{n, 0, 0, 0, 0, 0, 0, 0};
            draw = new double[n]; gap = new double[n - 1];
            for (int i = 0; i < n; i++) draw[i] = benchDraw[i] / 1e6;
            for (int i = 1; i < n; i++) { gap[i - 1] = (benchAt[i] - benchAt[i - 1]) / 1e6; if (gap[i - 1] > 33) over33++; if (gap[i - 1] > 50) over50++; }
            span = (benchAt[n - 1] - benchAt[0]) / 1e9;
        }
        java.util.Arrays.sort(draw); java.util.Arrays.sort(gap);
        return new double[]{n, span > 0 ? (n - 1) / span : 0, draw[n / 2], draw[(int) (n * .95)], draw[n - 1], gap[(int) ((n - 1) * .95)], over33, over50};
    }
    int labelsDrawn() { return labelsDrawn; }
    /** Why names are or are not on screen in the last frame (diagnostics for the display benchmark). */
    private volatile String labelState = "none";
    String labelState() { return labelState; }

    /** Tessellate tiles before they come on screen (the route ahead), so they never pop in. */
    @Override public void prepare(List<List<NativeMapScene.Shape>> groups) {
        if (groups == null) return;
        for (List<NativeMapScene.Shape> g : groups) request(g, AHEAD);
    }

    void dispose() {
        synchronized (lock) {
            disposed = true;
            tessellator.shutdownNow();
            labelWorker.shutdownNow();batchWorker.shutdownNow();meshWriter.shutdownNow();
            pending.clear(); ready.clear(); cpu.clear(); roadsOnly.clear();
            cpuMeshBytes = readyMeshBytes = 0; activeGroups.clear(); tileJobs = 0;
        }
    }

    private volatile boolean failed;
    private Runnable onFailure;
    private volatile long framesDrawn;
    long framesDrawn() { return framesDrawn; }
    void setOnFailure(Runnable r) { onFailure = r; }
    private void fail(Throwable e) {
        if (failed) return;
        failed = true;
        Log.e(TAG, "DriveMate GPU engine stopped", e);
        post(() -> { setVisibility(GONE); if (onFailure != null) onFailure.run(); });
    }

    private void request(List<NativeMapScene.Shape> group, int priority) {
        synchronized (lock) {
            if (disposed) return;
            GlTessellator.Mesh[] kept = cpu.get(group);
            if (kept != null) { putReadyLocked(group, kept); requestRender(); return; }
            GlTessellator.Mesh[] finished = ready.get(group);
            if (finished != null && finished[0].complete) return;
            if (roadsOnly.contains(group)) priority += FILLS_LATER;
            Job queued = pending.get(group);
            if (queued != null) {
                // A dequeued job owns this tile until it completes. Never duplicate a running build.
                if (queued.priority <= priority || !tessellator.remove(queued)) return;
                pending.remove(group);
            }
            enqueueLocked(group, priority, queued==null?null:queued.partial);
        }
    }

    /** All submissions/removals share lock. The executor has at most MAX_TILE_JOBS owned jobs,
     * including the two running workers. Visible work can displace less urgent queued work. */
    private void enqueueLocked(List<NativeMapScene.Shape> group, int priority, GlTessellator.Mesh[] partial) {
        if (disposed) return;
        if (pending.size() >= MAX_TILE_JOBS) {
            Job worst = null;
            for (Runnable runnable : tessellator.getQueue()) {
                Job candidate = (Job) runnable;
                if (candidate.priority > priority && (worst == null || candidate.compareTo(worst) > 0)) worst = candidate;
            }
            if (worst == null || !cancelQueuedLocked(worst)) {
                roadsOnly.remove(group);
                droppedTileJobs++;
                return;
            }
        }
        Job job = new Job(group, priority, partial);
        pending.put(group, job);
        try { tessellator.execute(job); }
        catch (java.util.concurrent.RejectedExecutionException e) { pending.remove(group); roadsOnly.remove(group); }
        tileJobs = pending.size();
        peakTileJobs = Math.max(peakTileJobs, tileJobs);
    }

    private boolean cancelQueuedLocked(Job job) {
        if (pending.get(job.group) != job || !tessellator.remove(job)) return false;
        pending.remove(job.group); roadsOnly.remove(job.group);
        droppedTileJobs++;
        tileJobs = pending.size();
        return true;
    }

    /** Cancel old viewport work, preserving explicit route-ahead prefetch and running jobs. */
    private void pruneViewportJobs(List<List<NativeMapScene.Shape>> groups) {
        Set<Object> active = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        active.addAll(groups);
        synchronized (lock) {
            activeGroups = active;
            for (Runnable runnable : tessellator.getQueue().toArray(new Runnable[0])) {
                Job job = (Job) runnable;
                if (job.priority % FILLS_LATER != AHEAD && !active.contains(job.group)) cancelQueuedLocked(job);
            }
        }
    }

    /** Fills (land, water, buildings) come this much later in the queue than the same tile's roads. */
    static final int FILLS_LATER = 3;
    /** Tiles whose roads are on screen and whose fills are still to come. */
    private final Set<Object> roadsOnly = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    private static long meshBytes(GlTessellator.Mesh[] meshes) {
        return (long) meshes[0].bytes() + meshes[1].bytes();
    }

    /** Completed work is also budgeted; active viewport geometry may temporarily exceed the
     * budget to preserve coverage. A discarded complete mesh can be recovered from the CPU cache. */
    private void putReadyLocked(Object key, GlTessellator.Mesh[] value) {
        GlTessellator.Mesh[] old = ready.get(key);
        if (old != null && old[0].complete && !value[0].complete) return;
        ready.put(key, value);
        readyMeshBytes += meshBytes(value) - (old == null ? 0 : meshBytes(old));
        int limit=resources.cacheCount(maxMeshes);long budget=resources.cacheBytes(maxMeshBytes);
        if (ready.size() <= limit && readyMeshBytes <= budget) return;
        Iterator<Map.Entry<Object, GlTessellator.Mesh[]>> it = ready.entrySet().iterator();
        while ((ready.size() > limit || readyMeshBytes > budget) && it.hasNext()) {
            Map.Entry<Object, GlTessellator.Mesh[]> entry = it.next();
            if (activeGroups.contains(entry.getKey())) continue;
            readyMeshBytes -= meshBytes(entry.getValue()); it.remove();
        }
    }

    private void tessellate(Job job) {
        List<NativeMapScene.Shape> group=job.group;
        synchronized(lock){if(disposed||pending.get(group)!=job)return;}
        String key=group instanceof NativeTileSource.TileGroup?((NativeTileSource.TileGroup)group).meshKey:null;
        GlTessellator.Mesh[] built=null;
        if(job.partial==null&&key!=null){
            built=diskMeshes.get(key);
            if(built!=null){diskMeshHits.incrementAndGet();publishBuilt(job,built);return;}
            diskMeshMisses.incrementAndGet();
        }
        try{
            if(job.partial==null){
                GlTessellator.Mesh[] roads={GlTessellator.build(group,false,false),GlTessellator.build(group,true)};
                if(!roads[0].complete){
                    synchronized(lock){
                        if(disposed||pending.get(group)!=job)return;
                        putReadyLocked(group,roads);
                        roadsOnly.add(group);pending.remove(group);
                        enqueueLocked(group,Math.min(job.priority,AHEAD)+FILLS_LATER,roads);
                    }
                    requestRender();return;
                }
                built=roads;
            }else built=new GlTessellator.Mesh[]{GlTessellator.finish(group,job.partial[0]),job.partial[1]};
        }catch(RuntimeException e){
            Log.w(TAG,"tile tessellation failed",e);
            synchronized(lock){if(pending.get(group)==job){pending.remove(group);roadsOnly.remove(group);tileJobs=pending.size();}}
            return;
        }
        if(publishBuilt(job,built)&&key!=null&&built[0].scale>0&&built[1].scale>0){
            final GlTessellator.Mesh[] snapshot=built;
            // The bounded latest-only queue may discard a cache write; it never drops live geometry.
            try{meshWriter.execute(()->diskMeshes.put(key,snapshot));}
            catch(java.util.concurrent.RejectedExecutionException ignored){/* view disposed */}
        }
    }

    private boolean publishBuilt(Job job,GlTessellator.Mesh[] built){
        List<NativeMapScene.Shape> group=job.group;
        synchronized(lock){
            if(disposed||pending.get(group)!=job)return false;
            pending.remove(group);roadsOnly.remove(group);tileJobs=pending.size();
            long bytes=meshBytes(built);
            long budget=resources.cacheBytes(maxMeshBytes);
            if(bytes<=budget){
                GlTessellator.Mesh[] old=cpu.put(group,built);
                cpuMeshBytes+=bytes-(old==null?0:meshBytes(old));
                Iterator<Map.Entry<Object,GlTessellator.Mesh[]>> it=cpu.entrySet().iterator();
                while((cpu.size()>resources.cacheCount(maxMeshes+60)||cpuMeshBytes>budget)&&it.hasNext()){
                    cpuMeshBytes-=meshBytes(it.next().getValue());it.remove();
                }
            }
            putReadyLocked(group,built);
        }
        requestRender();return true;
    }

    // ---------------------------------------------------------------- renderer

    private static final class Gpu {
        final GlTessellator.Mesh mesh;
        int areaBuf, lineBuf, indexBuf, jointBuf, buildingBuf;
        int areaVao,lineVao,jointVao,buildingVao;
        long uploadedAt;
        Gpu(GlTessellator.Mesh mesh) { this.mesh = mesh; }
    }

    /** The route as float vertices (long routes need more precision than a tile's shorts). */
    private static final class RouteMesh {
        double originX, originY, scale;
        float[] lines = new float[0]; int[] index = new int[0]; float[] joints = new float[0];
        float[] ends = new float[0];
        int lineBuf, indexBuf, jointBuf;
    }

    private final class Renderer implements GLSurfaceView.Renderer {
        private final LinkedHashMap<Object, Gpu[]> meshes = new LinkedHashMap<>(64, .75f, true);
        /** Tiles drawn in the last frame; kept on screen (and in GPU memory) until their replacements are ready. */
        private List<Object> shownKeys = new ArrayList<>();
        private List<NativeMapScene> groupsFor;
        private List<List<NativeMapScene.Shape>> currentGroups = java.util.Collections.emptyList();
        private int areaProgram, lineProgram, jointProgram, buildingProgram, atlasProgram, flatProgram, hazeProgram;
        private int routeLineProgram, routeJointProgram;
        private List<Gpu[]> batchKey=java.util.Collections.emptyList();
        private long batchStableAt;
        private volatile boolean batchBusy;
        private volatile BatchResult preparedBatch;
        private BatchResult uploadedBatch;
        private final BatchGpu[] roadBatchGpu=new BatchGpu[2];
        private final HashMap<Integer, HashMap<String,Integer>> uniforms = new HashMap<>();
        private int width, height;
        private final float[] matrix = new float[16];
        private float nightAmount = -1;
        private long lastDrawAt, fpsWindowStart; private int fpsFrames;
        private List<GeoMath.Point> routeFor; private Object trafficFor;
        private RouteMesh persistentRoute;
        private final float[] routeWidths = new float[16], routeColours = new float[64];
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        /** The label worker owns these objects; it publishes immutable placement snapshots. */
        private final NativeBaseRenderer labeler = new NativeBaseRenderer();
        private final SdfLabelCache sdfLabels=new SdfLabelCache();
        private final Canvas scratch = new Canvas();
        // Page zero is reserved for navigation symbols. Road-name churn cannot evict the car or signs.
        private final class AtlasPage {
            int texture, size, x, y, rowHeight;
            long touched;
            boolean fits(int w, int h) {
                return w+2<=size && h+2<=size && (x+w+2<=size ? y+h+2<=size : y+rowHeight+h+2<=size);
            }
        }
        private final AtlasPage[] pages = new AtlasPage[3];
        private int atlasResets, atlasLimit, batchPage = -1;
        private long atlasClock, lastQualityAt, lastRefreshAt;
        private final HashMap<String, float[]> regions = new HashMap<>();
        private final FloatList batch = new FloatList(), flat = new FloatList();
        private FloatBuffer client = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        private long lastSyncAt;
        private int swapInterval = 1;
        private double prevBearing = Double.NaN, prevZoom = Double.NaN, prevTilt = Double.NaN;
        private long prevCameraAt, movingUntil;
        private boolean noFades;

        @Override public void onSurfaceCreated(GL10 unused, EGLConfig config) {
            try { create(); } catch (Throwable e) { fail(e); }
        }

        private void create() {
            Log.i(TAG, "GPU surface created: " + GLES30.glGetString(GLES30.GL_RENDERER) + " · " + GLES30.glGetString(GLES30.GL_VERSION));
            graphicsDevice=GLES30.glGetString(GLES30.GL_RENDERER)+" / "+GLES30.glGetString(GLES30.GL_VERSION);
            batchKey=java.util.Collections.emptyList();preparedBatch=null;uploadedBatch=null;java.util.Arrays.fill(roadBatchGpu,null);
            // A new context has none of the old buffers or textures: rebuild them from the CPU copies.
            meshes.clear(); residentMeshBytes = 0; shownKeys.clear(); groupsFor = null; regions.clear(); uniforms.clear(); persistentRoute = null; routeFor = null; trafficFor = null; swapInterval = 1;
            synchronized (lock) { for (Map.Entry<Object, GlTessellator.Mesh[]> e : cpu.entrySet()) putReadyLocked(e.getKey(), e.getValue()); }
            areaProgram = program(AREA_VS, FILL_FS);
            lineProgram = program(LINE_VS, LINE_FS);
            jointProgram = program(JOINT_VS, JOINT_FS);
            routeLineProgram = program(ROUTE_LINE_VS, ROUTE_LINE_FS);
            routeJointProgram = program(ROUTE_JOINT_VS, ROUTE_JOINT_FS);
            buildingProgram = program(BUILDING_VS, FILL_FS);
            atlasProgram = program(ATLAS_VS, ATLAS_FS);
            flatProgram = program(FLAT_VS, FLAT_FS);
            hazeProgram = program(HAZE_VS, HAZE_FS);
            int[] max = new int[1];
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0);
            atlasLimit = Math.min(max[0] > 0 ? max[0] : 1024, maxTextures >= 420 ? 2048 : 1024);
            java.util.Arrays.fill(pages, null); batchPage = -1; batch.n = 0;
            text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            halo.setTypeface(text.getTypeface()); halo.setStyle(Paint.Style.STROKE); halo.setStrokeJoin(Paint.Join.ROUND);
        }

        private int u(int program, String name) {
            HashMap<String,Integer> locations=uniforms.get(program);
            if(locations==null){locations=new HashMap<>();uniforms.put(program,locations);}
            Integer v=locations.get(name);
            if(v==null){v=GLES30.glGetUniformLocation(program,name);locations.put(name,v);}
            return v;
        }

        @Override public void onSurfaceChanged(GL10 unused, int w, int h) { width = w; height = h; GLES30.glViewport(0, 0, w, h); }

        @Override public void onDrawFrame(GL10 unused) {
            if (failed) return;
            android.os.Trace.beginSection("DriveMate GPU submit");
            try { draw(); framesDrawn++; } catch (Throwable e) { fail(e); } finally {android.os.Trace.endSection();}
        }

        private void draw() {
            long start = System.nanoTime(), now = SystemClock.uptimeMillis();
            NativeMapView.GpuFrame base = next;
            int heat = thermal;
            updateQuality(now, heat);
            noFades = heat >= 2 || visualQuality >= 2;
            // Day/night cross-fade instead of a sudden switch.
            float wantNight = base != null && base.night ? 1 : 0;
            if (nightAmount < 0) nightAmount = wantNight;
            boolean animating = false;
            if (nightAmount != wantNight) {
                float step = lastDrawAt == 0 || noFades ? 1 : (now - lastDrawAt) / (float) NIGHT_FADE_MS;
                nightAmount = wantNight > nightAmount ? Math.min(wantNight, nightAmount + step) : Math.max(wantNight, nightAmount - step);
                animating = true;
            }
            lastDrawAt = now;
            float[] bg = mix(0xffeef1e9, 0xff132634);
            GLES30.glClearColor(bg[0], bg[1], bg[2], 1);
            GLES30.glClearDepthf(1);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT | GLES30.GL_STENCIL_BUFFER_BIT);
            if (base == null || width == 0) return;
            // ---- the camera: the driving camera is worked out here, every frame; otherwise the view's camera
            NativeMapView.Follow fo = follow;
            SmoothFollowCamera.Frame fr = fo != null && fo.camera.initialized() ? fo.camera.frame(SystemClock.elapsedRealtime()) : null;
            NativeMapView.GpuFrame f;
            GeoMath.Point car; double carBearing, carAlong = Double.NaN, camBearing;
            if (fr != null) {
                double zoom = fo.junctionContext.isEmpty() ? fr.zoom
                        : JunctionFraming.fitZoom(fr.zoom, fr.center, fr.vehicle, fo.junctionContext, fr.bearing, fr.tilt, width, height, fo.top, fo.bottom, 20);
                f = base.with(new NativeMapProjection.Camera(fr.center.lat, fr.center.lon, zoom, fr.bearing, fr.tilt, width, height), zoom, fr.tilt);
                car = fr.vehicle; carBearing = fr.travelBearing; carAlong = fr.along; camBearing = fr.bearing;
                lastCamera = new double[]{fr.center.lat, fr.center.lon, zoom, fr.bearing, fr.tilt};
                if (now - lastSyncAt >= SYNC_MS) {
                    lastSyncAt = now;
                    final double[] at = {fr.center.lat, fr.center.lon, zoom, fr.bearing, fr.tilt,
                            car == null ? Double.NaN : car.lat, car == null ? Double.NaN : car.lon, carBearing, carAlong};
                    post(() -> { if (follow == fo) fo.sync.accept(at); });
                }
                pace(fo, fr.bearing, zoom, fr.tilt, now, heat);
            } else {
                if (base.camera == null) return;
                f = base.with(base.camera, base.zoom, base.tilt);
                NativeMapView.Overlay o = base.overlay;
                car = o == null ? null : o.vehicle; carBearing = o == null ? Double.NaN : o.vehicleBearing;
                camBearing = Math.toDegrees(Math.atan2(base.camera.sin, base.camera.cos));
                lastCamera = new double[]{NativeMapProjection.lat(base.camera.cy), NativeMapProjection.lon(base.camera.cx), base.zoom, camBearing, base.tilt};
                applyPacing(true, heat);
            }
            GLES30.glDisable(GLES30.GL_DEPTH_TEST);
            GLES30.glDisable(GLES30.GL_CULL_FACE);
            GLES30.glEnable(GLES30.GL_BLEND);
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
            if (groupsFor != f.scenes) {
                groupsFor = f.scenes;
                currentGroups = groups(f.scenes);
                pruneViewportJobs(currentGroups);
            }
            List<List<NativeMapScene.Shape>> groups = currentGroups;
            uploadFinished(now, f.camera, groups);
            List<Gpu[]> visible = new ArrayList<>();
            List<Object> visibleKeys = new ArrayList<>();
            // Submit visible missing road meshes before any optional work. A priority queue alone
            // cannot prevent its idle workers from immediately starting off-screen jobs.
            List<List<NativeMapScene.Shape>> missingVisible = new ArrayList<>();
            List<List<NativeMapScene.Shape>> missingNearby = new ArrayList<>();
            List<List<NativeMapScene.Shape>> unfinished = new ArrayList<>();
            // Exact (routing pack) scene: its groups, and whether all of them on screen have meshes yet.
            Set<Object> exactGroups = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            double[] exactArea = exactArea(f.scene);
            if (exactArea != null) exactGroups.addAll(f.scene.groups != null ? f.scene.groups : chunks(f.scene));
            boolean exactReady = exactArea != null;
            for (List<NativeMapScene.Shape> g : groups) {
                Gpu[] m = meshes.get(g);
                if (m == null) {
                    if (exactGroups.contains(g) && tileWhere(f.camera, g) == ON_SCREEN) exactReady = false;
                    if(tileWhere(f.camera,g)==ON_SCREEN)missingVisible.add(g);
                    else missingNearby.add(g);
                    continue;
                }
                if(!m[0].mesh.complete)unfinished.add(g);
                if (onScreen(f.camera, m[0].mesh)) { visible.add(m); visibleKeys.add(g); }
            }
            int waiting=missingVisible.size();
            if(waiting>1)missingVisible.sort(java.util.Comparator.comparingDouble(g->distanceToGroup(f.camera,g)));
            for(List<NativeMapScene.Shape> g:missingVisible)request(g,ON_SCREEN);
            for(List<NativeMapScene.Shape> g:missingNearby)request(g,NEARBY);
            for(List<NativeMapScene.Shape> g:unfinished)request(g,tileWhere(f.camera,g));
            meshesPending = waiting;
            // While new tiles on screen are still being prepared (panning, zooming, a new map load), keep drawing the
            // tiles shown last frame underneath them, like Mapbox's fallback tiles: the map never blanks or fades out
            // (owner videos, 29 Nov 2026: side roads and buildings vanished for up to 1.6 s while panning).
            boolean newFading = false;
            if (!noFades) for (Gpu[] m : visible) if (now - m[0].uploadedAt < TILE_FADE_MS) { newFading = true; break; }
            // ...and until the new tiles have finished fading in, or the map would flash pale for a moment.
            if ((waiting > 0 || newFading) && !shownKeys.isEmpty()) {
                Set<Object> now2 = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                now2.addAll(visibleKeys);
                List<Gpu[]> under = new ArrayList<>(); List<Object> underKeys = new ArrayList<>();
                for (Object k : shownKeys) {
                    if (now2.contains(k)) continue;
                    Gpu[] m = meshes.get(k);
                    if (m != null && onScreen(f.camera, m[0].mesh)) { under.add(m); underKeys.add(k); }
                }
                under.addAll(visible); underKeys.addAll(visibleKeys);
                visible = under; visibleKeys = underKeys;
            }
            shownKeys = visibleKeys;
            boolean fadingTiles = false;
            if (!noFades) for (Gpu[] m : visible) if (now - m[0].uploadedAt < TILE_FADE_MS) fadingTiles = true;
            roadDrawCalls=0;batchedRoadTiles=0;
            // Tile meshes may be batched; exact meshes are always drawn on their own (never hidden).
            exactGpu.clear();
            List<Gpu[]> tileVisible = visible, exactVisible = java.util.Collections.emptyList();
            if (!exactGroups.isEmpty()) {
                tileVisible = new ArrayList<>(); exactVisible = new ArrayList<>();
                for (int i = 0; i < visible.size(); i++) {
                    Gpu[] m = visible.get(i);
                    if (exactGroups.contains(visibleKeys.get(i))) { exactVisible.add(m); for (Gpu one : m) if (one != null) exactGpu.add(one); }
                    else tileVisible.add(m);
                }
            }
            hideWorld = exactReady ? exactArea : null;
            boolean useBatch=prepareRoadBatch(f,tileVisible,now,waiting>0||fadingTiles);
            if(useBatch)batchedRoadTiles=tileVisible.size();
            // 1 areas
            GLES30.glUseProgram(areaProgram);
            float[] land = mix(MapLayers.DAY_LAND, MapLayers.NIGHT_LAND), water = mix(0xffa6d5e9, 0xff254d6b), building = mix(0xffd7cbb9, 0xff334654),
                    green = mix(MapLayers.DAY_GREEN, MapLayers.NIGHT_GREEN);
            GLES30.glUniform4fv(u(areaProgram, "u_area"), 4, new float[]{land[0], land[1], land[2], 1, water[0], water[1], water[2], 1,
                    building[0], building[1], building[2], f.showBuildings?MapLayers.buildingDetail(MapLayers.visualZoom(f.zoom,f.density)):0,
                    green[0], green[1], green[2], 1}, 0);
            if(useBatch){drawBatchAreas(f,roadBatchGpu[0]);for (Gpu[] m : exactVisible) drawAreas(f, m[0], now);}
            else for (Gpu[] m : visible) drawAreas(f, m[0], now);
            // 2 roads: all casings, then all fills (lines, then round joints); then bridges the same way
            int segments = 0;
            for (int layer = 0; layer < 2; layer++)
                for (int pass = 0; pass < 2; pass++) {
                    boolean casing = pass == 0;
                    GLES30.glUseProgram(lineProgram); lineStyle(f, lineProgram, casing);
                    if(useBatch){segments+=drawBatchLines(f,roadBatchGpu[layer]);for (Gpu[] m : exactVisible) segments += drawLines(f, m[layer], now);}
                    else for (Gpu[] m : visible) segments += drawLines(f, m[layer], now);
                    GLES30.glUseProgram(jointProgram); lineStyle(f, jointProgram, casing);
                    if(useBatch){drawBatchJoints(f,roadBatchGpu[layer]);for (Gpu[] m : exactVisible) drawJoints(f, m[layer], now);}
                    else for (Gpu[] m : visible) drawJoints(f, m[layer], now);
                }
            segmentsDrawn = segments / 2;
            // 3 raised buildings when tilted and close (not when the phone is hot)
            if (f.extrude && heat < 2 && visualQuality < 2 && f.tilt > 10 && f.zoom >= GpuXPolicy.buildingMinZoom(visualQuality)) drawBuildings(f, visible);
            // Haze towards the horizon when tilted: far tiles fade into the sky colour instead of popping in.
            if (improvements && f.tilt > 15) drawHaze(f);
            // 4 route, 5 names (placed here), 6 turn arrow, signs, markers and the car
            drawRoute(f);
            animating |= drawLabels(f, car);
            drawOverlay(f, car, carBearing, carAlong, camBearing);
            meshesReady = meshes.size();
            texturesHeld = regions.size();
            evict(groups);
            long took = System.nanoTime() - start;
            gpuFrameNanos = (gpuFrameNanos * 7 + took) / 8;
            if (now - fpsWindowStart >= 1000) {
                fps = fpsFrames * 1000f / Math.max(1, now - fpsWindowStart); fpsFrames = 0; fpsWindowStart = now; worstFrameNanos = took;
            } else worstFrameNanos = Math.max(worstFrameNanos, took);
            fpsFrames++;
            synchronized (benchLock) {
                int bi = benchCount;
                if (bi < BENCH) { benchDraw[bi] = took; benchAt[bi] = start; benchCount = bi + 1; }
            }
            // Steady frame clock while the map moves, tiles fade in or colours change (continuous while driving).
            if (animating || fadingTiles || now - lastFrameAt < KEEP_DRAWING_MS) requestRender();
        }

        /**
         * Frame rate for the driving camera: 60 fps while the view turns, zooms or tilts (and for a moment after),
         * or when a close junction is framed; 30 fps on a steady road; fewer when the phone is hot.
         */
        private void pace(NativeMapView.Follow fo, double bearing, double zoom, double tilt, long now, int heat) {
            double dt = prevCameraAt == 0 ? 0 : (now - prevCameraAt) / 1000.0;
            if (dt > 0 && dt < 0.5) {
                double turn = Math.abs(((bearing - prevBearing) % 360 + 540) % 360 - 180) / dt;
                double zooming = Math.abs(zoom - prevZoom) / dt, tilting = Math.abs(tilt - prevTilt) / dt;
                if (turn > 4 || zooming > 0.08 || tilting > 2) movingUntil = now + 600;
            }
            prevBearing = bearing; prevZoom = zoom; prevTilt = tilt; prevCameraAt = now;
            applyPacing(now < movingUntil || !fo.junctionContext.isEmpty(), heat);
        }

        private void updateQuality(long now, int heat) {
            if (now - lastRefreshAt >= 1000) {
                lastRefreshAt=now;
                post(()->{android.view.Display display=getDisplay();if(display!=null){
                    float hz=display.getRefreshRate();if(hz>=30&&hz<=240)refreshRate=hz;
                }});
            }
            if (heat>=3) visualQuality=2;
            if (now-lastQualityAt<2000) return;
            lastQualityAt=now;
            visualQuality=GpuXPolicy.quality(visualQuality,gpuFrameNanos/1e6,1000.0/Math.max(20,targetFps),heat);
        }

        private void applyPacing(boolean moving,int heat) {
            int cap=GpuXPolicy.frameCap(refreshRate,moving,heat,batterySaver,visualQuality);
            int interval=GpuXPolicy.swapInterval(refreshRate,cap);
            targetFps=Math.round(refreshRate/interval);
            if(interval!=swapInterval)setSwapInterval(interval);
        }

        private void setSwapInterval(int interval) {
            try {
                android.opengl.EGLDisplay d = android.opengl.EGL14.eglGetCurrentDisplay();
                if (d == android.opengl.EGL14.EGL_NO_DISPLAY || !android.opengl.EGL14.eglSwapInterval(d, interval)) return;
            } catch (RuntimeException ignored) {
                // Not supported here: the screen's own rate is used.
                return;
            }
            swapInterval = interval;
        }

        private List<List<NativeMapScene.Shape>> groups(List<NativeMapScene> scenes) {
            List<List<NativeMapScene.Shape>> out = new ArrayList<>();
            Set<Object> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            if (scenes != null) for (NativeMapScene s : scenes) {
                if (s == null) continue;
                List<List<NativeMapScene.Shape>> g = s.groups != null ? s.groups : chunks(s);
                for (List<NativeMapScene.Shape> one : g) if (seen.add(one)) out.add(one);
            }
            return out;
        }

        /** A scene without tiles (the route corridor) in grid pieces, so what is on screen is ready first. */
        private final LinkedHashMap<NativeMapScene, List<List<NativeMapScene.Shape>>> chunked = new LinkedHashMap<NativeMapScene, List<List<NativeMapScene.Shape>>>(16, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<NativeMapScene, List<List<NativeMapScene.Shape>>> e) { return size() > 24; }
        };
        static final int CHUNK_SHAPES = 600;

        private List<List<NativeMapScene.Shape>> chunks(NativeMapScene s) {
            List<List<NativeMapScene.Shape>> c = chunked.get(s);
            if (c != null) return c;
            List<NativeMapScene.Shape> all = s.shapes;
            if (all == null || all.size() <= CHUNK_SHAPES) c = java.util.Collections.singletonList(all == null ? new ArrayList<>() : all);
            else {
                double w = Double.POSITIVE_INFINITY, n = w, e = Double.NEGATIVE_INFINITY, so = e;
                for (NativeMapScene.Shape sh : all) { w = Math.min(w, sh.w); e = Math.max(e, sh.e); n = Math.min(n, Math.min(sh.s, sh.n)); so = Math.max(so, Math.max(sh.s, sh.n)); }
                int k = (int) Math.ceil(Math.sqrt(all.size() / (double) CHUNK_SHAPES));
                List<List<NativeMapScene.Shape>> cells = new ArrayList<>(k * k);
                for (int i = 0; i < k * k; i++) cells.add(new ArrayList<>());
                double cw = Math.max(1e-12, (e - w) / k), ch = Math.max(1e-12, (so - n) / k);
                for (NativeMapScene.Shape sh : all) {
                    int cx = (int) Math.min(k - 1, Math.max(0, ((sh.w + sh.e) / 2 - w) / cw));
                    int cy = (int) Math.min(k - 1, Math.max(0, ((sh.s + sh.n) / 2 - n) / ch));
                    cells.get(cy * k + cx).add(sh);
                }
                c = new ArrayList<>();
                for (List<NativeMapScene.Shape> cell : cells) if (!cell.isEmpty()) c.add(cell);
            }
            chunked.put(s, c);
            return c;
        }

        // The same few day/night colour pairs are mixed for every tile and layer on every frame; remembering each
        // result until the day/night blend changes saves hundreds of small allocations per frame. The arrays are
        // shared, so callers only read them (they copy into uniforms or colour tables).
        private final HashMap<Long, float[]> mixed = new HashMap<>();
        private float mixedAt = Float.NaN;

        private float[] mix(int day, int night) {
            float t = Math.max(0, Math.min(1, nightAmount));
            if (t != mixedAt) { mixed.clear(); mixedAt = t; }
            long key = ((long) day << 32) | (night & 0xffffffffL);
            float[] result = mixed.get(key);
            if (result == null) {
                float[] a = rgba(day), b = rgba(night);
                result = new float[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t, a[3] + (b[3] - a[3]) * t};
                if (mixed.size() > 256) mixed.clear();          // bounded, whatever colours are asked for
                mixed.put(key, result);
            }
            return result;
        }

        // ----- mesh lifecycle

        /**
         * Most time one frame spends uploading new tiles; the rest wait for the next frame (no long frames).
         * 6 ms (was 4): zooming out brings in many tiles at once and filled in visibly slowly (owner report).
         */
        static final long UPLOAD_BUDGET_NS = 6_000_000L;

        private void uploadFinished(long now, NativeMapProjection.Camera camera, List<List<NativeMapScene.Shape>> groups) {
            List<Map.Entry<Object, GlTessellator.Mesh[]>> done;
            synchronized (lock) {
                if (ready.isEmpty()) return;
                // IdentityHashMap entry views are invalid after clear: copy keys and values first.
                done = new ArrayList<>(ready.size());
                for (Map.Entry<Object, GlTessellator.Mesh[]> e : ready.entrySet())
                    done.add(new java.util.AbstractMap.SimpleImmutableEntry<>(e));
                ready.clear(); readyMeshBytes = 0;
            }
            // Identity keys are tile/chunk lists. Sort once, before upload, with visible roads first.
            IdentityHashMap<Object, Integer> priorities = new IdentityHashMap<>();
            for (List<NativeMapScene.Shape> group : groups) priorities.put(group, tileWhere(camera, group));
            done.sort(java.util.Comparator.comparingInt(e -> priorities.getOrDefault(e.getKey(), AHEAD)
                    + (e.getValue()[0].complete && meshes.containsKey(e.getKey()) ? FILLS_LATER : 0)));
            long started = System.nanoTime();
            for (int i = 0; i < done.size(); i++) {
                if (improvements && i > 0 && System.nanoTime() - started > UPLOAD_BUDGET_NS) {
                    synchronized (lock) {
                        if (!disposed) for (int k = i; k < done.size(); k++) {
                            Map.Entry<Object, GlTessellator.Mesh[]> e = done.get(k);
                            if (!ready.containsKey(e.getKey()) || e.getValue()[0].complete) putReadyLocked(e.getKey(), e.getValue());
                        }
                    }
                    requestRender();
                    break;
                }
                Map.Entry<Object, GlTessellator.Mesh[]> e = done.get(i);
                Gpu[] old = meshes.get(e.getKey());
                // A tile already drawn is replaced only by its finished version (roads first, then fills).
                if (old != null && (old[0].mesh.complete || !e.getValue()[0].complete)) continue;
                Gpu[] g = {upload(e.getValue()[0]), upload(e.getValue()[1])};
                g[0].uploadedAt = g[1].uploadedAt = old != null ? old[0].uploadedAt : now;
                if (old != null) {
                    residentMeshBytes -= (long) old[0].mesh.bytes() + old[1].mesh.bytes();
                    release(old[0]); release(old[1]);
                }
                residentMeshBytes += meshBytes(e.getValue());
                meshes.put(e.getKey(), g);
            }
        }

        private void evict(List<List<NativeMapScene.Shape>> inUseList) {
            int limit=resources.cacheCount(maxMeshes);long budget=resources.cacheBytes(maxMeshBytes);
            if (meshes.size() <= limit && residentMeshBytes <= budget) return;
            Set<Object> inUse = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            inUse.addAll(inUseList);
            inUse.addAll(shownKeys);
            Iterator<Map.Entry<Object, Gpu[]>> it = meshes.entrySet().iterator();
            // Visible/current tiles are protected: this is a soft residency budget, not a hard cap.
            while ((meshes.size() > limit || residentMeshBytes > budget) && it.hasNext()) {
                Map.Entry<Object, Gpu[]> e = it.next();
                if (inUse.contains(e.getKey())) continue;
                for (Gpu g : e.getValue()) { residentMeshBytes -= g.mesh.bytes(); release(g); }
                it.remove();
            }
        }

        private Gpu upload(GlTessellator.Mesh m) {
            Gpu g = new Gpu(m);
            int[] ids = new int[5];
            GLES30.glGenBuffers(5, ids, 0);
            g.areaBuf = ids[0]; g.lineBuf = ids[1]; g.indexBuf = ids[2]; g.jointBuf = ids[3]; g.buildingBuf = ids[4];
            shorts(g.areaBuf, m.areas); shorts(g.lineBuf, m.lines); shorts(g.jointBuf, m.joints); shorts(g.buildingBuf, m.buildings3d);
            ints(g.indexBuf, m.lineIndex);
            // Immutable per-mesh vertex layouts: bind once per draw, not each individual attribute.
            int[] vao=new int[4];GLES30.glGenVertexArrays(4,vao,0);
            g.areaVao=vao[0];g.lineVao=vao[1];g.jointVao=vao[2];g.buildingVao=vao[3];
            singleVao(g.areaVao,g.areaBuf,3,6);
            GLES30.glBindVertexArray(g.lineVao);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,g.lineBuf);
            for(int i=0;i<3;i++){
                GLES30.glEnableVertexAttribArray(i);
                GLES30.glVertexAttribPointer(i,2,GLES30.GL_SHORT,false,12,i*4);
            }
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER,g.indexBuf);
            singleVao(g.jointVao,g.jointBuf,3,6);
            singleVao(g.buildingVao,g.buildingBuf,4,8);
            GLES30.glBindVertexArray(0);GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,0);
            return g;
        }

        private void singleVao(int vao,int buffer,int size,int stride){
            GLES30.glBindVertexArray(vao);GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,buffer);
            GLES30.glEnableVertexAttribArray(0);
            GLES30.glVertexAttribPointer(0,size,GLES30.GL_SHORT,false,stride,0);
        }

        // glBufferData consumes client memory before returning. Reuse a bounded staging buffer
        // on this GL thread instead of allocating a new direct buffer for every attribute upload.
        private static final int MAX_STAGING_BYTES = 4 * 1024 * 1024;
        private ByteBuffer staging = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder());
        private ByteBuffer staging(int bytes) {
            int needed = Math.max(4, bytes);
            uploadBytes += bytes;
            if (needed > MAX_STAGING_BYTES) return ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder());
            if (staging.capacity() < needed) {
                int capacity = Integer.highestOneBit(needed - 1) << 1;
                staging = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
            }
            staging.clear();
            return staging;
        }

        private void shorts(int id, short[] data) {
            ShortBuffer sb = staging(data.length * 2).asShortBuffer();
            sb.put(data).position(0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id);
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.length * 2, sb, GLES30.GL_STATIC_DRAW);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        }

        private void floats(int id, float[] data) {
            FloatBuffer fb = staging(data.length * 4).asFloatBuffer();
            fb.put(data).position(0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id);
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.length * 4, fb, GLES30.GL_DYNAMIC_DRAW);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        }

        private void ints(int id, int[] data) {
            IntBuffer ib = staging(data.length * 4).asIntBuffer();
            ib.put(data).position(0);
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, id);
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, data.length * 4, ib, GLES30.GL_STATIC_DRAW);
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
        }

        private void release(Gpu g) {
            GLES30.glDeleteVertexArrays(4,new int[]{g.areaVao,g.lineVao,g.jointVao,g.buildingVao},0);
            GLES30.glDeleteBuffers(5, new int[]{g.areaBuf, g.lineBuf, g.indexBuf, g.jointBuf, g.buildingBuf}, 0);
        }

        /** ON_SCREEN or NEARBY for a tile without a mesh yet, from its shapes' bounds. */
        private double distanceToGroup(NativeMapProjection.Camera c,List<NativeMapScene.Shape> g){
            double[] b=bounds.get(g);
            if(b==null)return Double.POSITIVE_INFINITY;
            // Prefer groups containing the camera, then the nearest group boundary.
            double dx=Math.max(0,Math.max(b[0]-c.cx,c.cx-b[2]));
            double dy=Math.max(0,Math.max(b[1]-c.cy,c.cy-b[3]));
            return dx*dx+dy*dy;
        }

        private int tileWhere(NativeMapProjection.Camera c, List<NativeMapScene.Shape> g) {
            double[] b = bounds.get(g);
            if (b == null) {
                b = new double[]{Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
                for (NativeMapScene.Shape sh : g) { b[0] = Math.min(b[0], sh.w); b[1] = Math.min(b[1], Math.min(sh.s, sh.n)); b[2] = Math.max(b[2], sh.e); b[3] = Math.max(b[3], Math.max(sh.s, sh.n)); }
                if (bounds.size() > 4000) bounds.clear();
                bounds.put(g, b);
            }
            if (!(b[0] <= b[2])) return NEARBY;
            float[] p = new float[2];
            float minX = Float.POSITIVE_INFINITY, minY = minX, maxX = Float.NEGATIVE_INFINITY, maxY = maxX;
            for (int i = 0; i < 4; i++) {
                c.screen((i & 1) == 0 ? b[0] : b[2], (i & 2) == 0 ? b[1] : b[3], p);
                if (!Float.isFinite(p[0]) || !Float.isFinite(p[1])) return ON_SCREEN;
                minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]); minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]);
            }
            return maxX >= -80 && minX <= width + 80 && maxY >= -80 && minY <= height + 80 ? ON_SCREEN : NEARBY;
        }

        // ----- projection: identical to NativeMapProjection.Camera.screen, as a matrix per mesh

        private boolean onScreen(NativeMapProjection.Camera c, GlTessellator.Mesh m) {
            if (!(m.w <= m.e)) return false;
            float[] p = new float[2];
            float minX = Float.POSITIVE_INFINITY, minY = minX, maxX = Float.NEGATIVE_INFINITY, maxY = maxX;
            for (int i = 0; i < 4; i++) {
                c.screen((i & 1) == 0 ? m.w : m.e, (i & 2) == 0 ? m.s : m.n, p);
                if (!Float.isFinite(p[0]) || !Float.isFinite(p[1])) return true;
                minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]); minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]);
            }
            return maxX >= -80 && minX <= width + 80 && maxY >= -80 && minY <= height + 80;
        }

        private void matrix(NativeMapProjection.Camera c, double originX, double originY, double meshScale) {
            double a = c.scale / meshScale, bx = (originX - c.cx) * c.scale, by = (originY - c.cy) * c.scale;
            double Lu = a * c.cos, Lv = a * c.sin, L0 = c.cos * bx + c.sin * by;
            double Fu = -a * c.sin, Fv = a * c.cos, F0 = -c.sin * bx + c.cos * by;
            double t = c.tiltSin / c.focal;
            double Wu = -t * Fu, Wv = -t * Fv, W0 = 1 - t * F0;
            double Xu = c.anchorX * Wu + Lu, Xv = c.anchorX * Wv + Lv, X0 = c.anchorX * W0 + L0;
            double Yu = c.anchorY * Wu + c.pitch * Fu, Yv = c.anchorY * Wv + c.pitch * Fv, Y0 = c.anchorY * W0 + c.pitch * F0;
            double kx = 2.0 / width, ky = 2.0 / height;
            matrix[0] = (float) (kx * Xu - Wu); matrix[1] = (float) (Wu - ky * Yu); matrix[2] = (float) Wu; matrix[3] = (float) Wu;
            matrix[4] = (float) (kx * Xv - Wv); matrix[5] = (float) (Wv - ky * Yv); matrix[6] = (float) Wv; matrix[7] = (float) Wv;
            matrix[8] = 0; matrix[9] = 0; matrix[10] = 0; matrix[11] = 0;
            matrix[12] = (float) (kx * X0 - W0); matrix[13] = (float) (W0 - ky * Y0); matrix[14] = (float) (W0 - 0.1); matrix[15] = (float) W0;
        }

        private float fade(Gpu g, long now) { return noFades ? 1f : Math.min(1f, (now - g.uploadedAt) / (float) TILE_FADE_MS); }

        // ----- drawing

        private void drawAreas(NativeMapView.GpuFrame f, Gpu g, long now) {
            if (g.mesh.areas.length == 0) return;
            matrix(f.camera, g.mesh.originX, g.mesh.originY, g.mesh.scale);
            GLES30.glUniformMatrix4fv(u(areaProgram, "u_m"), 1, false, matrix, 0);
            GLES30.glUniform1f(u(areaProgram, "u_alpha"), fade(g, now));
            GLES30.glBindVertexArray(g.areaVao);
            int areaVerts = g.mesh.areas.length / 3;
            // Far away in a tilted view: land and water only, no building footprints.
            if (far(f.camera, g.mesh) && g.mesh.buildingAreaStart >= 0) areaVerts = g.mesh.buildingAreaStart;
            if (areaVerts > 0) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, areaVerts);
            GLES30.glBindVertexArray(0);
        }

        /** Detail falls away with distance, like Google's map: a tile this much smaller on screen (tilted view)
         *  shows only main roads and motorways, and no building footprints. */
        static final double FAR_DEPTH = 1.7;

        private boolean far(NativeMapProjection.Camera c, GlTessellator.Mesh m) {
            return improvements && c.tiltSin > .3 && c.depth(m.originX, m.originY) > FAR_DEPTH;
        }

        /** Width (px) and colour of every line slot, set once per pass (not per tile). UK-style colours:
         *  blue motorways, amber main roads, white streets with grey edges, grey tunnels. */
        // Line widths and colours, worked out once per change of zoom, day/night or place (not 8 times a frame).
        private final float[][] styleW = {new float[16], new float[16]}, styleC = {new float[64], new float[64]};
        private double styleZoom = Double.NaN, styleMetre; private float styleNight = -1, styleDensity; private boolean styleImproved;

        private void lineStyle(NativeMapView.GpuFrame f, int program, boolean casing) {
            double lat = NativeMapProjection.lat(f.camera.cy);
            // Physical pixels per metre on the ground here (256-pixel tiles in screen pixels).
            double pxPerMetre = f.camera.scale / (40075016.7 * Math.max(.15, Math.cos(Math.toRadians(lat))));
            if (styleImproved != improvements || f.zoom != styleZoom || nightAmount != styleNight || f.density != styleDensity || Math.abs(pxPerMetre - styleMetre) > styleMetre * .01) {
                styleImproved = improvements; styleZoom = f.zoom; styleNight = nightAmount; styleDensity = f.density; styleMetre = pxPerMetre;
                buildStyle(f, true, pxPerMetre); buildStyle(f, false, pxPerMetre);
            }
            int k = casing ? 0 : 1;
            GLES30.glUniform1fv(u(program, "u_w"), 16, styleW[k], 0);
            GLES30.glUniform4fv(u(program, "u_col"), 16, styleC[k], 0);
            GLES30.glUniform2f(u(program, "u_view"), width, height);
        }

        /** Real road widths on the ground (metres): close in, roads are drawn about as wide as they really are, like
         *  Google. The motorway class also holds trunk roads (often single carriageway), so it is not 24 m. */
        /** Typical width of one mapped road line in metres. Motorways and dual carriageways are mapped one
         *  carriageway per line, so these are per carriageway (about 3 lanes, 2 lanes plus edge, a street). */
        static final float MOTORWAY_M = 12, MAIN_M = 9, LOCAL_M = 6.5f, PATH_M = 2.5f;
        /** Close in, a road is never drawn wider than this many times its map width: at street zoom the real width
         *  made main roads wider than rivers and covered the buildings beside them (owner report, Kendal). */
        static final float REAL_WIDTH_CAP = 2.2f;   // the cap at zoom 15 and below; see MapLayers.realWidthCap

        private void buildStyle(NativeMapView.GpuFrame f, boolean casing, double pxPerMetre) {
            float[] widths = styleW[casing ? 0 : 1], colours = styleC[casing ? 0 : 1];
            float px = f.density;
            double z=MapLayers.visualZoom(f.zoom,px);
            for (int slot = 0; slot < 16; slot++) {
                int kind = slot & 7; boolean tunnel = slot >= GlTessellator.LINE_TUNNEL;
                // Trunk roads share the motorway's width; only their colour differs (green, like UK primary-route signs).
                boolean trunk = kind == GlTessellator.TRUNK_SLOT;
                if (trunk) kind = NativeMapScene.MOTORWAY;
                float w; float[] col;
                if (slot == 1) { w = casing ? 0 : 2 * px; col = mix(0xff8bc6e2, 0xff376989); }
                else if (slot == 2) { w = casing ? 0 : 1.1f * px * MapLayers.detail(z,12,14); col = mix(0xff969c9e, 0xff687782); }
                else if (kind >= NativeMapScene.PATH && kind <= NativeMapScene.MOTORWAY) {
                    float real = (float) (pxPerMetre * (kind == NativeMapScene.MOTORWAY ? MOTORWAY_M : kind == NativeMapScene.MAIN ? MAIN_M
                            : kind == NativeMapScene.LOCAL ? LOCAL_M : PATH_M));
                    float drawn = MapLayers.roadWidth(kind,z) * px;
                    float base = improvements && z>=15 ? Math.max(drawn, Math.min(real, drawn * MapLayers.realWidthCap(z))) : drawn;
                    boolean cased = base>0 && MapLayers.casing(kind,z);
                    if (casing) {
                        w = cased ? base + 1.2f * px : 0;
                        col = trunk ? mix(0xff9eaaa0, 0xff0d1b28) : kind == NativeMapScene.MOTORWAY ? mix(0xff9ba8b3, 0xff0d1b28) : kind == NativeMapScene.MAIN ? mix(0xffc4b99a, 0xff0d1b28) : mix(0xffa9b1b3, 0xff0d1b28);
                    } else {
                        w = base;
                        col = tunnel ? mix(0xffd6d8d6, 0xff465461)
                                : trunk ? mix(MapLayers.dayRoadFill(kind, true, cased), 0xff50665e)
                                : kind == NativeMapScene.MOTORWAY ? mix(MapLayers.dayRoadFill(kind, false, cased), 0xff526779)
                                : kind == NativeMapScene.MAIN ? mix(MapLayers.dayRoadFill(kind, false, cased), 0xff777260)
                                : !cased ? mix(MapLayers.dayRoadFill(kind, false, false), 0xff50616d) : mix(0xffffffff, 0xff586a77);
                    }
                } else { w = 0; col = new float[4]; }
                widths[slot] = w;
                System.arraycopy(col, 0, colours, slot * 4, 4);
            }
        }

        /**
         * Where tile roads are left out this frame (world coordinates: x0,y0,x1,y1), or null: the area of the exact
         * scene built from the routing pack, once its on-screen roads are ready. Exact meshes are never hidden.
         */
        private double[] hideWorld;
        private final Set<Gpu> exactGpu = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        /** Road style slots hidden (paths, local, main, motorway, trunk; and the same in tunnels), not water or rail. */
        static final int HIDDEN_ROAD_SLOTS = 0xF8F8;
        private void hide(int program, boolean tileRoads, double originX, double originY, double scale) {
            double[] h = hideWorld;
            if (!tileRoads || h == null) { GLES30.glUniform1i(u(program, "u_hideMask"), 0); return; }
            GLES30.glUniform1i(u(program, "u_hideMask"), HIDDEN_ROAD_SLOTS);
            GLES30.glUniform4f(u(program, "u_hide"), (float) ((h[0] - originX) * scale), (float) ((h[1] - originY) * scale),
                    (float) ((h[2] - originX) * scale), (float) ((h[3] - originY) * scale));
        }
        /** World rectangle of an exact scene's bounds (lon/lat west,south,east,north), or null. */
        static double[] exactArea(NativeMapScene s) {
            if (s == null || !s.exact || s.bounds == null || s.bounds.length != 4) return null;
            double x0 = NativeMapProjection.x(s.bounds[0]), x1 = NativeMapProjection.x(s.bounds[2]);
            double y0 = NativeMapProjection.y(s.bounds[1]), y1 = NativeMapProjection.y(s.bounds[3]);
            if (!(Double.isFinite(x0) && Double.isFinite(x1) && Double.isFinite(y0) && Double.isFinite(y1))) return null;
            return new double[]{Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1)};
        }

        private int drawLines(NativeMapView.GpuFrame f, Gpu g, long now) {
            GlTessellator.Mesh m = g.mesh;
            if (m.lineIndex.length == 0) return 0;
            matrix(f.camera, m.originX, m.originY, m.scale);
            GLES30.glUniformMatrix4fv(u(lineProgram, "u_m"), 1, false, matrix, 0);
            hide(lineProgram, !exactGpu.contains(g), m.originX, m.originY, m.scale);
            GLES30.glUniform1f(u(lineProgram, "u_alpha"), fade(g, now));
            GLES30.glBindVertexArray(g.lineVao);
            int first = 0;
            if (far(f.camera, m)) first = m.mainIndexStart >= 0 ? m.mainIndexStart : m.lineIndex.length;
            if (first < m.lineIndex.length) {GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.lineIndex.length - first, GLES30.GL_UNSIGNED_INT, first * 4);roadDrawCalls++;}
            GLES30.glBindVertexArray(0);
            return (m.lineIndex.length-first)/6;
        }

        private void drawJoints(NativeMapView.GpuFrame f, Gpu g, long now) {
            GlTessellator.Mesh m = g.mesh;
            if (m.joints.length == 0) return;
            matrix(f.camera, m.originX, m.originY, m.scale);
            GLES30.glUniformMatrix4fv(u(jointProgram, "u_m"), 1, false, matrix, 0);
            hide(jointProgram, !exactGpu.contains(g), m.originX, m.originY, m.scale);
            GLES30.glUniform1f(u(jointProgram, "u_alpha"), fade(g, now));
            GLES30.glBindVertexArray(g.jointVao);
            int total = m.joints.length / 3, first = 0;
            if (far(f.camera, m)) first = m.mainJointStart >= 0 ? m.mainJointStart : total;
            if (first < total) {GLES30.glDrawArrays(GLES30.GL_POINTS, first, total - first);roadDrawCalls++;}
            GLES30.glBindVertexArray(0);
        }

        private final class BatchResult {
            final List<Gpu[]> key;final RoadGeometryBatch[] layers;
            BatchResult(List<Gpu[]> key,RoadGeometryBatch[] layers){this.key=key;this.layers=layers;}
        }
        private final class BatchGpu {
            final RoadGeometryBatch mesh;
            final int[] buffers=new int[4],vaos=new int[3];
            BatchGpu(RoadGeometryBatch mesh){this.mesh=mesh;}
        }
        private void dropRoadBatch(){
            for(int i=0;i<2;i++){
                BatchGpu g=roadBatchGpu[i];
                if(g!=null){GLES30.glDeleteVertexArrays(g.vaos.length,g.vaos,0);GLES30.glDeleteBuffers(g.buffers.length,g.buffers,0);roadBatchGpu[i]=null;}
            }
            uploadedBatch=null;
        }
        private boolean prepareRoadBatch(NativeMapView.GpuFrame f,List<Gpu[]> visible,long now,boolean transition){
            if(!improvements||transition||thermal>=2||batterySaver||visualQuality>0||visible.size()<2||visible.size()>32){
                if(uploadedBatch!=null)dropRoadBatch();
                batchKey=java.util.Collections.emptyList();preparedBatch=null;return false;
            }
            for(Gpu[] pair:visible)for(Gpu g:pair)if(far(f.camera,g.mesh)){
                if(uploadedBatch!=null)dropRoadBatch();
                batchKey=java.util.Collections.emptyList();preparedBatch=null;return false;
            }
            if(!batchKey.equals(visible)){
                dropRoadBatch();batchKey=new ArrayList<>(visible);batchStableAt=now;preparedBatch=null;
            }
            if(uploadedBatch!=null&&uploadedBatch.key==batchKey)return true;
            BatchResult result=preparedBatch;
            if(result!=null&&result.key==batchKey){
                if(result.layers==null)return false;
                try{
                    for(int i=0;i<2;i++)if(result.layers[i]!=null)roadBatchGpu[i]=uploadRoadBatch(result.layers[i]);
                    uploadedBatch=result;return true;
                }catch(RuntimeException e){dropRoadBatch();preparedBatch=new BatchResult(batchKey,null);Log.w(TAG,"optional road batch unavailable",e);return false;}
            }
            if(batchBusy)return false;
            if(now-batchStableAt<350){requestRender();return false;}
            final List<Gpu[]> key=batchKey;
            batchBusy=true;
            try{batchWorker.execute(()->{
                try{
                    List<GlTessellator.Mesh> ground=new ArrayList<>(),bridges=new ArrayList<>();
                    for(Gpu[] pair:key){ground.add(pair[0].mesh);bridges.add(pair[1].mesh);}
                    long a=RoadGeometryBatch.bytes(ground),b=RoadGeometryBatch.bytes(bridges);
                    RoadGeometryBatch[] layers=null;
                    if(a+b<=RoadGeometryBatch.MAX_BYTES){
                        RoadGeometryBatch g=RoadGeometryBatch.build(ground,RoadGeometryBatch.MAX_BYTES);
                        RoadGeometryBatch h=RoadGeometryBatch.build(bridges,RoadGeometryBatch.MAX_BYTES);
                        if((a==0||g!=null)&&(b==0||h!=null)&&(g!=null||h!=null))layers=new RoadGeometryBatch[]{g,h};
                    }
                    if(!disposed)preparedBatch=new BatchResult(key,layers);
                }catch(RuntimeException e){if(!disposed)preparedBatch=new BatchResult(key,null);}
                finally{batchBusy=false;if(!disposed)requestRender();}
            });}catch(java.util.concurrent.RejectedExecutionException e){batchBusy=false;}
            return false;
        }
        private BatchGpu uploadRoadBatch(RoadGeometryBatch mesh){
            BatchGpu g=new BatchGpu(mesh);
            GLES30.glGenBuffers(g.buffers.length,g.buffers,0);GLES30.glGenVertexArrays(g.vaos.length,g.vaos,0);
            floats(g.buffers[0],mesh.lines);floats(g.buffers[2],mesh.joints);
            GLES30.glBindVertexArray(g.vaos[0]);
            ints(g.buffers[1],mesh.indices);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,g.buffers[0]);
            for(int i=0;i<3;i++){GLES30.glEnableVertexAttribArray(i);GLES30.glVertexAttribPointer(i,2,GLES30.GL_FLOAT,false,24,i*8);}
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER,g.buffers[1]);
            GLES30.glBindVertexArray(g.vaos[1]);GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,g.buffers[2]);
            GLES30.glEnableVertexAttribArray(0);GLES30.glVertexAttribPointer(0,3,GLES30.GL_FLOAT,false,12,0);
            floats(g.buffers[3],mesh.areas);
            GLES30.glBindVertexArray(g.vaos[2]);GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,g.buffers[3]);
            GLES30.glEnableVertexAttribArray(0);GLES30.glVertexAttribPointer(0,3,GLES30.GL_FLOAT,false,12,0);
            GLES30.glBindVertexArray(0);GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,0);
            int error=GLES30.glGetError();
            if(error!=GLES30.GL_NO_ERROR){
                GLES30.glDeleteVertexArrays(g.vaos.length,g.vaos,0);GLES30.glDeleteBuffers(g.buffers.length,g.buffers,0);
                throw new IllegalStateException("Batch upload GL error "+error);
            }
            return g;
        }
        private void drawBatchAreas(NativeMapView.GpuFrame f,BatchGpu g){
            if(g==null||g.mesh.areas.length==0)return;
            matrix(f.camera,g.mesh.x,g.mesh.y,g.mesh.scale);
            GLES30.glUniformMatrix4fv(u(areaProgram,"u_m"),1,false,matrix,0);
            GLES30.glUniform1f(u(areaProgram,"u_alpha"),1);
            GLES30.glBindVertexArray(g.vaos[2]);GLES30.glDrawArrays(GLES30.GL_TRIANGLES,0,g.mesh.areas.length/3);
            GLES30.glBindVertexArray(0);
        }
        private int drawBatchLines(NativeMapView.GpuFrame f,BatchGpu g){
            if(g==null||g.mesh.indices.length==0)return 0;
            matrix(f.camera,g.mesh.x,g.mesh.y,g.mesh.scale);
            GLES30.glUniformMatrix4fv(u(lineProgram,"u_m"),1,false,matrix,0);
            hide(lineProgram,true,g.mesh.x,g.mesh.y,g.mesh.scale);
            GLES30.glUniform1f(u(lineProgram,"u_alpha"),1);
            GLES30.glBindVertexArray(g.vaos[0]);GLES30.glDrawElements(GLES30.GL_TRIANGLES,g.mesh.indices.length,GLES30.GL_UNSIGNED_INT,0);
            GLES30.glBindVertexArray(0);roadDrawCalls++;return g.mesh.indices.length/6;
        }
        private void drawBatchJoints(NativeMapView.GpuFrame f,BatchGpu g){
            if(g==null||g.mesh.joints.length==0)return;
            matrix(f.camera,g.mesh.x,g.mesh.y,g.mesh.scale);
            GLES30.glUniformMatrix4fv(u(jointProgram,"u_m"),1,false,matrix,0);
            hide(jointProgram,true,g.mesh.x,g.mesh.y,g.mesh.scale);
            GLES30.glUniform1f(u(jointProgram,"u_alpha"),1);
            GLES30.glBindVertexArray(g.vaos[1]);GLES30.glDrawArrays(GLES30.GL_POINTS,0,g.mesh.joints.length/3);
            GLES30.glBindVertexArray(0);roadDrawCalls++;
        }

        private void drawBuildings(NativeMapView.GpuFrame f, List<Gpu[]> visible) {
            NativeMapProjection.Camera c = f.camera;
            double metresPerUnit = 40075016.7 * Math.max(.15, Math.cos(Math.toRadians(NativeMapProjection.lat(c.cy))));
            float pxPerMetre = (float) (c.scale / metresPerUnit);
            GLES30.glUseProgram(buildingProgram);
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
            GLES30.glDepthFunc(GLES30.GL_LESS); // smaller positive clip w is nearer the tilted camera
            GLES30.glUniform1f(u(buildingProgram,"u_lift"),(float)(2*pxPerMetre*c.tiltSin/height*.1));
            GLES30.glUniform1f(u(buildingProgram,"u_depth"),(float)(-pxPerMetre*c.pitch/c.focal*.1));
            GLES30.glUniform1f(u(buildingProgram,"u_anchorY"),1f-2f*c.anchorY/height);
            float[] wall = mix(0xffcbbca7, 0xff3a4f60);
            GLES30.glUniform4f(u(buildingProgram, "u_col"), wall[0], wall[1], wall[2], 1);
            for (Gpu[] gm : visible) {
                Gpu g = gm[0];
                if (g.mesh.buildings3d.length == 0 || (visualQuality > 0 && c.depth(g.mesh.originX,g.mesh.originY)>1.5)) continue;
                matrix(c, g.mesh.originX, g.mesh.originY, g.mesh.scale);
                GLES30.glUniformMatrix4fv(u(buildingProgram, "u_m"), 1, false, matrix, 0);
                GLES30.glBindVertexArray(g.buildingVao);
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, g.mesh.buildings3d.length / 4);
                GLES30.glBindVertexArray(0);
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
            GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        }

        // ----- route: grey behind the car, blue ahead, amber/red where traffic is slow or stopped

        /** The route ribbon and turn arrow grow up to 30% as the view tilts into the steep driver's-eye view. */
        private float routeBoost(double tilt) {
            return (float) (1 + .3 * Math.max(0, Math.min(1, (tilt - 30) / 25)));
        }

        private void drawRoute(NativeMapView.GpuFrame f) {
            if (f.route == null || f.route.size() < 2) {
                releaseRoute(persistentRoute);
                persistentRoute = null; routeFor = null; trafficFor = null;
                renderedRouteProgress = Float.NaN;
                return;
            }
            // Route identity or traffic classification may change the vertices; confirmed progress never does.
            if (persistentRoute == null || f.route != routeFor || f.traffic != trafficFor) {
                releaseRoute(persistentRoute);
                persistentRoute = routeMesh(f.route, f.traffic);
                routeFor = f.route; trafficFor = f.traffic;
                routeMeshBuilds++;
            }
            float progress = GpuRoutePolicy.progress(f.progress);
            float px = f.density * routeBoost(f.tilt);
            double routeZoom=MapLayers.visualZoom(f.zoom,px);
            float[] w=routeWidths,col=routeColours;
            float[] grey=mix(0xffaeb9bb,0xff516270),blue=mix(0xff0879ff,0xff4a9dff),amber=mix(0xffeaa326,0xfff8b745),red=mix(0xffd7352b,0xffff6557),edge=mix(0xff153e86,0xff102e68),halo=mix(0xfffcffff,0xffc9dcf0);
            // The travelled route is a single muted underlay. The remaining route is
            // drawn as three complete layers, so overlapping segments cannot obscure its casing.
            for(int s=0;s<4;s++){w[s]=GpuRoutePolicy.widthDp(routeZoom,1)*px;System.arraycopy(grey,0,col,s*4,4);}
            drawRouteMesh(persistentRoute,w,col,f,-1f);
            for(int pass=0;pass<3;pass++){
                for(int s=0;s<4;s++){
                    w[s]=GpuRoutePolicy.widthDp(routeZoom,pass)*px;
                    float[] colour=pass==0?halo:pass==1?edge:s==2?amber:s==3?red:blue;
                    System.arraycopy(colour,0,col,s*4,4);
                }
                drawRouteMesh(persistentRoute,w,col,f,progress);
            }
            renderedRouteProgress = progress;
        }

        private void drawRouteMesh(RouteMesh r, float[] w, float[] col, NativeMapView.GpuFrame f, float progress) {
            if (r == null || r.index.length == 0) return;
            int first = progress < 0 ? 0 : GpuRoutePolicy.firstSegment(r.ends, progress);
            if (first >= r.ends.length || (progress >= 0 && progress >= r.ends[r.ends.length-1])) return;
            if (r.lineBuf == 0) {
                int[] ids = new int[3]; GLES30.glGenBuffers(3, ids, 0);
                r.lineBuf = ids[0]; r.indexBuf = ids[1]; r.jointBuf = ids[2];
                floats(r.lineBuf, r.lines); ints(r.indexBuf, r.index); floats(r.jointBuf, r.joints);
            }
            matrix(f.camera, r.originX, r.originY, r.scale);
            GLES30.glUseProgram(routeLineProgram);
            GLES30.glUniform1fv(u(routeLineProgram, "u_w"), 16, w, 0);
            GLES30.glUniform4fv(u(routeLineProgram, "u_col"), 16, col, 0);
            GLES30.glUniform2f(u(routeLineProgram, "u_view"), width, height);
            GLES30.glUniformMatrix4fv(u(routeLineProgram, "u_m"), 1, false, matrix, 0);
            GLES30.glUniform1f(u(routeLineProgram, "u_alpha"), 1);
            GLES30.glUniform1f(u(routeLineProgram, "u_progress"), progress);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, r.lineBuf);
            for (int i = 0; i < 4; i++) GLES30.glEnableVertexAttribArray(i);
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 28, 0);
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 28, 8);
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 28, 16);
            GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 28, 24);
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, r.indexBuf);
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, r.index.length - first * 6, GLES30.GL_UNSIGNED_INT, first * 24);
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
            for (int i = 0; i < 4; i++) GLES30.glDisableVertexAttribArray(i);
            GLES30.glUseProgram(routeJointProgram);
            GLES30.glUniform1fv(u(routeJointProgram, "u_w"), 16, w, 0);
            GLES30.glUniform4fv(u(routeJointProgram, "u_col"), 16, col, 0);
            GLES30.glUniform2f(u(routeJointProgram, "u_view"), width, height);
            GLES30.glUniformMatrix4fv(u(routeJointProgram, "u_m"), 1, false, matrix, 0);
            GLES30.glUniform1f(u(routeJointProgram, "u_alpha"), 1);
            GLES30.glUniform1f(u(routeJointProgram, "u_progress"), progress);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, r.jointBuf);
            GLES30.glEnableVertexAttribArray(0);
            GLES30.glEnableVertexAttribArray(1);
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, 0);
            GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 16, 12);
            GLES30.glDrawArrays(GLES30.GL_POINTS, first, r.ends.length - first);
            GLES30.glDisableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        }

        private void releaseRoute(RouteMesh r) {
            if (r != null && r.lineBuf != 0) GLES30.glDeleteBuffers(3, new int[]{r.lineBuf, r.indexBuf, r.jointBuf}, 0);
        }

        /** Persistent full route: each vertex also carries cumulative route metres. */
        private RouteMesh routeMesh(List<GeoMath.Point> pts, List<RouteIntelligence.TrafficSection> traffic) {
            RouteMesh r = new RouteMesh();
            r.scale = 1 << 24;
            GeoMath.Point o = pts.get(0);
            r.originX = NativeMapProjection.x(o.lon); r.originY = NativeMapProjection.y(o.lat);
            FloatList lines = new FloatList(), joints = new FloatList(), ends = new FloatList();
            IntListG index = new IntListG();
            double run = 0; float px = 0, py = 0; boolean have = false;
            for (int i = 0; i < pts.size(); i++) {
                GeoMath.Point p = pts.get(i);
                double seg = i == 0 ? 0 : GeoMath.distance(pts.get(i - 1), p);
                double segStart = run; run += seg;
                float x = (float) ((NativeMapProjection.x(p.lon) - r.originX) * r.scale), y = (float) ((NativeMapProjection.y(p.lat) - r.originY) * r.scale);
                int slot = trafficSlot(traffic, (segStart + run) / 2);
                if (have && (x != px || y != py)) {
                    int base = lines.n / 7;
                    float from = (float) segStart, to = (float) run;
                    lines.add(px, py, x, y, 1, slot, from); lines.add(px, py, x, y, -1, slot, from);
                    lines.add(x, y, px, py, 1, slot, to); lines.add(x, y, px, py, -1, slot, to);
                    index.add(base); index.add(base + 1); index.add(base + 2); index.add(base); index.add(base + 2); index.add(base + 3);
                    joints.add(x, y, slot, to);
                    ends.add(to);
                }
                px = x; py = y; have = true;
            }
            r.lines = lines.done(); r.joints = joints.done(); r.index = index.done(); r.ends = ends.done();
            return r;
        }

        private int trafficSlot(List<RouteIntelligence.TrafficSection> traffic, double along) {
            if (traffic != null) for (RouteIntelligence.TrafficSection t : traffic)
                if (along >= t.start && along <= t.end) {
                    String c = t.category == null ? "" : t.category.toUpperCase(java.util.Locale.ROOT);
                    return c.contains("JAM") || c.contains("STATIONARY") || c.contains("CLOSED") || t.delaySeconds >= 180 ? 3 : 2;
                }
            return 1;
        }

        // ----- one texture sheet (atlas) for every name and marker

        /** Clears the sheet: everything on it is painted again as it is next needed. */
        private AtlasPage page(int index) {
            AtlasPage p = pages[index];
            if (p != null) return p;
            p = new AtlasPage();
            p.size = index == 0 ? Math.min(1024, atlasLimit) : atlasLimit;
            int[] id = new int[1];
            GLES30.glGenTextures(1, id, 0); p.texture = id[0];
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, p.texture);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D,0,GLES30.GL_RGBA,p.size,p.size,0,GLES30.GL_RGBA,GLES30.GL_UNSIGNED_BYTE,null);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,0);
            pages[index] = p;
            clearPage(index);
            return p;
        }

        private void clearPage(int index) {
            // Finish any queued quads before replacing the texture they refer to.
            flushBatch();
            AtlasPage p = pages[index];
            regions.entrySet().removeIf(e -> (int)e.getValue()[8] == index);
            p.x = p.y = p.rowHeight = 0;
            atlasResets++;
            int[] fb = new int[1];
            GLES30.glGenFramebuffers(1,fb,0);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,fb[0]);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER,GLES30.GL_COLOR_ATTACHMENT0,GLES30.GL_TEXTURE_2D,p.texture,0);
            GLES30.glViewport(0,0,p.size,p.size);
            GLES30.glClearColor(0,0,0,0); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,0); GLES30.glDeleteFramebuffers(1,fb,0);
            GLES30.glViewport(0,0,width,height);
        }

        /** Region coordinates, size, anchor and page index. Only the least-recently-used label page resets. */
        private float[] region(String key, java.util.function.Supplier<OverlaySprites> painter){return region(key,painter,0);}
        private float[] region(String key, java.util.function.Supplier<OverlaySprites> painter,int mode) {
            float[] r = regions.get(key);
            if (r != null) { pages[(int)r[8]].touched = ++atlasClock; return r; }
            OverlaySprites sprite;
            try { sprite = painter.get(); } catch (RuntimeException ex) { Log.w(TAG,"marker picture failed",ex); return null; }
            if (sprite == null) return null;
            Bitmap bitmap = sprite.bitmap;
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            boolean label = key.startsWith("label|");
            int first = label ? 1 : 0, last = label ? pages.length - 1 : 0;
            int limit = label ? atlasLimit : Math.min(1024,atlasLimit);
            if (w+2>limit || h+2>limit) { bitmap.recycle(); return null; }
            int chosen = -1;
            for (int i=first;i<=last;i++) if (pages[i]!=null && pages[i].fits(w,h)) { chosen=i; break; }
            if (chosen<0) for (int i=first;i<=last;i++) if (pages[i]==null) { chosen=i; page(i); break; }
            if (chosen<0) {
                chosen=first;
                for (int i=first+1;i<=last;i++) if (pages[i].touched<pages[chosen].touched) chosen=i;
                clearPage(chosen);
            }
            AtlasPage p=pages[chosen];
            if(p.x+w+2>p.size){p.x=0;p.y+=p.rowHeight;p.rowHeight=0;}
            int x=p.x+1,y=p.y+1;
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,p.texture);
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D,0,x,y,bitmap);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,0); bitmap.recycle();
            p.x+=w+2;p.rowHeight=Math.max(p.rowHeight,h+2);p.touched=++atlasClock;
            float k=1f/p.size;
            r=new float[]{x*k,y*k,(x+w)*k,(y+h)*k,w,h,sprite.anchorX,sprite.anchorY,chosen,mode};
            regions.put(key,r);return r;
        }

        private void quad(float[] r, float sx, float sy, float angle, float alpha) {
            if (r == null) return;
            int page=(int)r[8];
            if(batchPage!=page){flushBatch();batchPage=page;}
            double rad=Math.toRadians(angle);float cs=(float)Math.cos(rad),sn=(float)Math.sin(rad);
            float x0=-r[6],y0=-r[7],x1=r[4]-r[6],y1=r[5]-r[7];
            corner(sx,sy,x0,y0,cs,sn,r[0],r[1],alpha,r[9]);
            corner(sx,sy,x1,y0,cs,sn,r[2],r[1],alpha,r[9]);
            corner(sx,sy,x1,y1,cs,sn,r[2],r[3],alpha,r[9]);
            corner(sx,sy,x0,y0,cs,sn,r[0],r[1],alpha,r[9]);
            corner(sx,sy,x1,y1,cs,sn,r[2],r[3],alpha,r[9]);
            corner(sx,sy,x0,y1,cs,sn,r[0],r[3],alpha,r[9]);
        }
        private void corner(float sx,float sy,float x,float y,float cs,float sn,float u,float v,float alpha,float mode){
            batch.add(2f*(sx+x*cs-y*sn)/width-1f,1f-2f*(sy+x*sn+y*cs)/height,u,v,alpha,mode);
        }
        private void drawBatch(Runnable build) {
            batch.n=0;batchPage=-1;build.run();flushBatch();batchPage=-1;
        }

        private void flushBatch() {
            int floats = batch.n;
            if (floats == 0 || batchPage < 0) return;
            FloatBuffer fb = buffer(floats);
            fb.put(batch.a, 0, floats).position(0);
            GLES30.glUseProgram(atlasProgram);
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA);   // bitmaps are premultiplied
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pages[batchPage].texture);
            GLES30.glUniform1i(u(atlasProgram, "u_tex"), 0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
            for (int i = 0; i < 4; i++) GLES30.glEnableVertexAttribArray(i);
            fb.position(0); GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, fb);
            fb.position(2); GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 24, fb);
            fb.position(4); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 24, fb);
            fb.position(5); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 24, fb);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, floats / 6);
            for (int i = 0; i < 4; i++) GLES30.glDisableVertexAttribArray(i);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
            batch.n = 0;
        }

        private FloatBuffer buffer(int floats) {
            if (client.capacity() < floats)
                client = ByteBuffer.allocateDirect(Integer.highestOneBit(floats) * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            client.clear();
            return client;
        }

        // ----- names: placed on this thread, drawn from the sheet in one call

        // Names are placed (collision, priority) a few times a second, like MapLibre's periodic placement; between
        // placements each placed name moves with the camera (its world anchor re-projected), which is cheap.
        static final long PLACE_EVERY_MS = 120;
        private final class LabelResult {
            final NativeBaseRenderer.Frame frame;
            final long at;
            final boolean fading;
            LabelResult(NativeBaseRenderer.Frame frame,long at,boolean fading){this.frame=frame;this.at=at;this.fading=fading;}
        }
        private volatile LabelResult labelResult;
        private volatile boolean labelBusy;
        private long labelRequestedAt;
        private final float[] lp = new float[2], la = new float[2], labelCar = new float[2], labelTurn = new float[2];
        private final float[] labelBoxes=new float[120*4];

        private boolean compatible(LabelResult result,NativeMapView.GpuFrame f) { return incompatibility(result,f)==null; }
        /** Null when placed names still fit this frame, otherwise the first reason they do not. */
        private String incompatibility(LabelResult result,NativeMapView.GpuFrame f) {
            if(result==null)return "no placement yet";
            NativeBaseRenderer.Frame old=result.frame;
            // A new base map or scene object (tiles arriving, even with a still camera) does not move any name:
            // names are anchored in world coordinates and re-projected and collision-checked every frame. Hiding
            // them until a fresh placement finished made names blink off whenever tiles arrived; on a phone-sized
            // screen (more tiles, slower placement) they were often missing (benchmark, 1 Dec 2026). Keep drawing
            // the placed names; drawLabels() requests a fresh placement for the new map at once.
            if(old.labelTop!=f.labelTop||old.labelBottom!=f.labelBottom)return "insets "+old.labelTop+"/"+old.labelBottom+" -> "+f.labelTop+"/"+f.labelBottom;
            if(old.width!=width||old.height!=height)return "size changed";
            if(Math.abs(old.zoom-f.zoom)>.6)return "zoom changed";
            if(Math.abs(old.tilt-f.tilt)>12)return "tilt changed";
            double oldBearing=Math.atan2(old.camera.sin,old.camera.cos), bearing=Math.atan2(f.camera.sin,f.camera.cos);
            if(Math.abs(Math.atan2(Math.sin(bearing-oldBearing),Math.cos(bearing-oldBearing)))>Math.toRadians(25))return "bearing changed";
            f.camera.screen(old.camera.cx,old.camera.cy,lp);
            if(!(Float.isFinite(lp[0])&&Float.isFinite(lp[1])
                    &&Math.hypot(lp[0]-f.camera.anchorX,lp[1]-f.camera.anchorY)<Math.min(width,height)*.35))return "camera moved";
            return null;
        }

        /** A single outstanding job; a moving camera never creates a backlog of stale label frames. */
        private void requestLabels(NativeMapView.GpuFrame f,long now,GeoMath.Point car,GeoMath.Point turn) {
            if(disposed||labelBusy||now-labelRequestedAt<PLACE_EVERY_MS)return;
            NativeBaseRenderer.Frame lf=new NativeBaseRenderer.Frame();
            lf.camera=f.camera;lf.scene=f.scene;lf.background=f.background;lf.previous=f.previous;
            lf.zoom=f.zoom;lf.tilt=f.tilt;lf.width=width;lf.height=height;lf.density=f.density;lf.night=f.night;
            lf.showBuildings=f.showBuildings;lf.extrude=f.extrude;lf.labelTop=f.labelTop;lf.labelBottom=f.labelBottom;
            lf.labelsOnly=true;lf.collect=new ArrayList<>();lf.carAt=car;lf.turnAt=turn;
            labelRequestedAt=now;labelBusy=true;
            try{labelWorker.execute(()->{
                try{
                    labeler.render(scratch,lf);
                    if(!disposed&&ArchitecturePolicy.speculativeAllowed(thermal,batterySaver)){
                        try{sdfLabels.prepare(lf.collect,lf.density);}catch(RuntimeException ex){Log.w(TAG,"optional distance masks unavailable",ex);}
                    }
                    if(!disposed)labelResult=new LabelResult(lf,SystemClock.uptimeMillis(),labeler.fading());
                }catch(RuntimeException ex){Log.w(TAG,"name placement failed",ex);}
                finally{labelBusy=false;if(!disposed)requestRender();}
            });}catch(java.util.concurrent.RejectedExecutionException ignored){labelBusy=false;}
        }

        private void markerScreen(NativeMapProjection.Camera camera,GeoMath.Point point,float[] target){
            target[0]=target[1]=Float.NaN;
            if(point!=null)camera.screen(NativeMapProjection.x(point.lon),NativeMapProjection.y(point.lat),target);
        }

        private boolean drawLabels(NativeMapView.GpuFrame f,GeoMath.Point car) {
            long now=SystemClock.uptimeMillis();
            NativeMapProjection.Camera camera=f.camera;
            NativeMapView.Overlay overlay=f.overlay;
            GeoMath.Point turn=overlay!=null&&overlay.route!=null&&Double.isFinite(overlay.turn)&&overlay.turn>f.progress
                    ?overlay.route.at(overlay.turn):null;
            LabelResult result=labelResult;
            String why=incompatibility(result,f);
            boolean usable=why==null;
            boolean newMap=result!=null&&(result.frame.scene!=f.scene||result.frame.background!=f.background);
            boolean refresh=!usable||newMap||now-result.at>=(visualQuality>0?240:PLACE_EVERY_MS);
            if(refresh)requestLabels(f,now,car,turn);
            if(!usable){labelsDrawn=0;labelState="hidden: "+why+(labelBusy?" (placing)":" (idle)");return labelBusy;}
            labelState="placed "+result.frame.collect.size()+(newMap?" (map updated)":"")+(labelBusy?" (placing)":"");
            markerScreen(camera,car,labelCar);markerScreen(camera,turn,labelTurn);
            final float density=f.density;
            final boolean night=nightAmount>=.5f;
            final float since=(now-result.at)/(float)NativeBaseRenderer.FADE_MS;
            labelsDrawn=0;
            drawBatch(()->{
                for(NativeBaseRenderer.Placed p:result.frame.collect){
                    if(!Double.isFinite(p.wx))continue;
                    // Tile road names and one-way arrows sit on tile geometry: left out where exact roads are drawn.
                    double[] h=hideWorld;
                    if(!p.exact&&h!=null&&p.wx>=h[0]&&p.wx<=h[2]&&p.wy>=h[1]&&p.wy<=h[3])continue;
                    camera.screen(p.wx,p.wy,lp);
                    if(!Float.isFinite(lp[0])||!Float.isFinite(lp[1]))continue;
                    boolean arrow=p.style==NativeBaseRenderer.ONEWAY_STYLE;
                    float x=lp[0],y=arrow?lp[1]:lp[1]-p.size/2f+density,angle=p.angle;
                    if(p.follow){
                        camera.screen(p.ax,p.ay,la);float ax=la[0],ay=la[1];
                        camera.screen(p.bx,p.by,la);
                        if(Float.isFinite(ax)&&Float.isFinite(la[0])){
                            angle=(float)Math.toDegrees(Math.atan2(la[1]-ay,la[0]-ax));
                            // Names stay upright; one-way arrows keep their true direction.
                            if(!arrow){if(angle>90)angle-=180;else if(angle<-90)angle+=180;}
                        }
                    }
                    // Reproject and recheck safety-critical marker/inset clearance on the current camera.
                    float[] r=labelRegion(p,night,density);
                    if(r==null)continue;
                    double rad=Math.toRadians(angle),cs=Math.abs(Math.cos(rad)),sn=Math.abs(Math.sin(rad));
                    double hw=(r[4]*cs+r[5]*sn)/2,hh=(r[4]*sn+r[5]*cs)/2;
                    if(x-hw<0||x+hw>width||y-hh<f.labelTop||y+hh>height-f.labelBottom)continue;
                    if(Math.abs(x-labelCar[0])<hw+34*density&&Math.abs(y-labelCar[1])<hh+34*density)continue;
                    if(Math.abs(x-labelTurn[0])<hw+48*density&&Math.abs(y-labelTurn[1])<hh+48*density)continue;
                    // Existing priority order stays intact; projected labels can collide after camera movement.
                    float left=(float)(x-hw),right=(float)(x+hw),top=(float)(y-hh),bottom=(float)(y+hh);
                    boolean overlaps=false;
                    for(int i=0;i<labelsDrawn*4;i+=4)
                        if(left<labelBoxes[i+2]&&right>labelBoxes[i]&&top<labelBoxes[i+3]&&bottom>labelBoxes[i+1]){overlaps=true;break;}
                    if(overlaps||labelsDrawn>=MapLayers.labelBudget(MapLayers.visualZoom(f.zoom,density)))continue;
                    int k=labelsDrawn*4;labelBoxes[k]=left;labelBoxes[k+1]=top;labelBoxes[k+2]=right;labelBoxes[k+3]=bottom;
                    quad(r,x,y,angle,Math.min(1f,p.alpha+since));labelsDrawn++;
                }
            });
            return labelBusy||(result.fading&&since<1);
        }

        private float[] labelRegion(NativeBaseRenderer.Placed p,boolean night,float density){
            String key=SdfLabelCache.key(p.text,p.size,density);
            SdfLabelCache.Mask mask=p.style>=0&&p.style<2?sdfLabels.get(key):null;
            if(mask!=null){
                int mode=1+p.style+(night?2:0);
                float[] r=region("label|sdf|"+mode+"|"+key,()->new OverlaySprites(Bitmap.createBitmap(mask.pixels,mask.width,mask.height,Bitmap.Config.ARGB_8888),mask.width/2f,mask.height/2f),mode);
                if(r!=null)return r;
            }
            return region("label|"+p.style+"|"+night+"|"+key,()->labelSprite(p,night,density));
        }

        /** A name drawn once, with a halo, or as a road-number shield. */
        private OverlaySprites labelSprite(NativeBaseRenderer.Placed p, boolean night, float density) {
            text.setTextSize(p.size); halo.setTextSize(p.size); halo.setStrokeWidth(3 * density);
            float w = text.measureText(p.text);
            int pad = Math.round((p.style >= 2 ? 5 : 3) * density);
            int bw = Math.max(2, Math.round(w) + 2 * pad), bh = Math.max(2, Math.round(p.size + 8 * density));
            if (p.style == NativeBaseRenderer.ONEWAY_STYLE) {
                int s = Math.max(4, Math.round(p.size));
                Bitmap a = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
                NativeBaseRenderer.drawOnewayArrow(new Canvas(a), s / 2f, s / 2f, s, night, fill);
                return new OverlaySprites(a, s / 2f, s / 2f);
            }
            Bitmap b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            float base = bh / 2f + p.size * .36f;
            if (p.style >= 2) {
                int bg = p.style == 2 ? 0xff2a64b7 : p.style == 3 ? 0xff1f6b3a : 0xffffffff, fg = p.style == 2 ? 0xffffffff : p.style == 3 ? 0xffffd34d : 0xff1d1d1d;
                fill.setStyle(Paint.Style.FILL); fill.setColor(bg);
                RectF r = new RectF(1, 2 * density, bw - 1, bh - 2 * density);
                c.drawRoundRect(r, 3 * density, 3 * density, fill);
                if (p.style == 4) { fill.setStyle(Paint.Style.STROKE); fill.setStrokeWidth(density); fill.setColor(0xff1d1d1d); c.drawRoundRect(r, 3 * density, 3 * density, fill); }
                text.setColor(fg); c.drawText(p.text, pad, base, text);
            } else {
                halo.setColor(night ? 0xf2142737 : 0xf2f8faf7); c.drawText(p.text, pad, base, halo);
                text.setColor(p.style == 0 ? (night ? 0xffeef4f8 : 0xff1f2d38) : (night ? 0xffc9d6de : 0xff4a5862));
                c.drawText(p.text, pad, base, text);
            }
            return new OverlaySprites(b, bw / 2f, bh / 2f);
        }

        // ----- on top of the map: turn arrow, signs, lane board, hazards, incidents, pin, markers, car

        private final float[] pt = new float[2];
        private final java.util.ArrayList<float[]> roadsideBoxes=new java.util.ArrayList<>();

        private boolean project(NativeMapProjection.Camera c, GeoMath.Point p) {
            if (p == null) return false;
            c.screen(NativeMapProjection.x(p.lon), NativeMapProjection.y(p.lat), pt);
            return Float.isFinite(pt[0]) && Float.isFinite(pt[1]);
        }

        private boolean onScreen(float margin) { return pt[0] >= -margin && pt[0] <= width + margin && pt[1] >= -margin && pt[1] <= height + margin; }

        private void drawOverlay(NativeMapView.GpuFrame f, GeoMath.Point car, double carBearing, double carAlong, double camBearing) {
            final NativeMapView.Overlay o = f.overlay;
            final NativeMapProjection.Camera c = f.camera;
            final float d = f.density;
            final boolean night = nightAmount >= .5f;
            final RouteRenderGeometry route = o == null ? null : o.route;
            final double progress = o == null ? 0 : Double.isFinite(carAlong) ? Math.max(o.progress, carAlong) : o.progress;
            final double detailZoom=MapLayers.visualZoom(f.zoom,d);
            markerScreen(c,car,labelCar);
            markerScreen(c,route!=null&&o!=null&&Double.isFinite(o.turn)?route.at(o.turn):null,labelTurn);
            roadsideBoxes.clear();
            if (o != null && route != null && route.length > 0 && MapLayers.mapTurnArrows(detailZoom)) {
                boolean merged = Double.isFinite(o.secondTurn) && Double.isFinite(o.turn) && o.secondTurn > o.turn
                        && o.secondTurn - o.turn <= NativeMapView.TURN_ARROW_MERGE_METRES;
                routeDirectionArrows(c,route,progress,o.turn,o.secondTurn,d);
                if (f.tilt >= LANE_ROAD_MIN_TILT) laneRoad(c, route, o.lanes, progress, o.turn);
                turnArrow(c, route, progress, o.turn, NativeMapView.TURN_ARROW_AFTER_METRES, d * routeBoost(f.tilt));
                if (!merged) smallArrow(c, route, progress, o.secondTurn, d);
            }
            final double[] limits = new double[o == null || o.speeds == null ? 0 : o.speeds.size()];
            final int[] shown = {0};
            drawBatch(() -> {
                shown[0] = 0;
                if (o != null && route != null && route.length > 0 && o.speeds != null && MapLayers.mapSpeedMarkers(detailZoom)) {
                    int previousKmh = -1; double lastShown = Double.NaN;
                    for (RouteIntelligence.SpeedSection section : o.speeds) {
                        int prev = previousKmh; previousKmh = section.kmh;
                        if (section.start > progress + 700 || section.start >= route.length) continue;
                        // No sign at or behind the car (the speed cluster shows it), for a repeat, or stacked on another.
                        if (!MapLayers.showLimitMarker(section.kmh, prev, section.start, lastShown, progress)) continue;
                        if (MapLayers.nearManeuver(section.start, o.turn) || MapLayers.nearManeuver(section.start, o.secondTurn)) continue;
                        if (!project(c, route.at(section.start)) || !onScreen(0)) continue;
                        if(!MapLayers.markerClear(pt[0],pt[1],labelCar[0],labelCar[1],d))continue;
                        lastShown = section.start; limits[shown[0]++] = section.start;
                        final String t = String.valueOf(o.metric ? section.kmh : (int) Math.round(section.kmh / 1.609344));
                        quad(region("limit|" + t, () -> OverlaySprites.limit(t, d)), pt[0], pt[1], 0, 1);
                    }
                }
                // No separate lane board on the map: lanes are shown once, on the instruction card; the map has the
                // big arrow at the junction instead.
                // Roadside symbols from street zoom down to a wider view (cameras and lights furthest out).
                if (o != null && detailZoom >= 13.5 && o.roadside != null)
                    for (int[] row : o.roadside) {
                        if (f.zoom < 14.5 && row[2] != 4 && row[2] != 1) continue;
                        if (!project(c, new GeoMath.Point(row[0] / 1e7, row[1] / 1e7)) || !onScreen(0)) continue;
                        if(!MapLayers.markerClear(pt[0],pt[1],labelCar[0],labelCar[1],d)
                                || !MapLayers.markerClear(pt[0],pt[1],labelTurn[0],labelTurn[1],d))continue;
                        boolean overlaps=false;
                        for(float[] box:roadsideBoxes)if(Math.hypot(pt[0]-box[0],pt[1]-box[1])<34*d){overlaps=true;break;}
                        if(overlaps)continue;
                        roadsideBoxes.add(new float[]{pt[0],pt[1]});
                        final int kind = row[2];
                        quad(region("road2|" + kind, () -> OverlaySprites.roadside(kind, d)), pt[0], pt[1], 0, 1);
                    }
                if (o != null && o.incidents != null)
                    for (GeoMath.Point p : o.incidents) if (project(c, p) && onScreen(30)) quad(region("mk|incident", () -> OverlaySprites.marker(0xffbd5426, "T!", d)), pt[0], pt[1], 0, 1);
                if (o != null && o.destination != null && project(c, o.destination) && onScreen(200)) {
                    final String label = o.destinationLabel == null ? "" : o.destinationLabel;
                    quad(region("pin|" + night + "|" + label, () -> OverlaySprites.pin(label, night, d)), pt[0], pt[1], 0, 1);
                }
                if (o != null && o.entrance != null) {
                    // An entrance on top of the pin is drawn beside it, linked by a short line.
                    if (o.destination != null && GeoMath.distance(o.entrance, o.destination) < MapLayers.MARKER_OVERLAP_METRES) {
                        if (project(c, o.destination)) quad(region("entrance-beside", () -> OverlaySprites.entranceBeside(d)), pt[0], pt[1], 0, 1);
                    } else if (project(c, o.entrance)) quad(region("mk|entrance", () -> OverlaySprites.marker(0xff267a58, "E", d)), pt[0], pt[1], 0, 1);
                }
                if (o != null && o.parked != null && project(c, o.parked)) quad(region("mk|parked", () -> OverlaySprites.marker(0xff426987, "P", d)), pt[0], pt[1], 0, 1);
                if (car != null && project(c, car))
                    quad(region("car", () -> OverlaySprites.car(d)), pt[0], pt[1], Double.isFinite(carBearing) ? (float) (carBearing - camBearing) : 0, 1);
            });
            shownLimits = java.util.Arrays.copyOf(limits, shown[0]);
        }

        /** Lane board at the next turn, where the route data has trusted lanes: one arrow per lane, the ones to use lit. */
        /** The manoeuvre arrow: a white band along the route through the junction, with a dark edge, ending in a head. */
        private void turnArrow(NativeMapProjection.Camera c, RouteRenderGeometry route, double progress, double offset, double after, float d) {
            if (!Double.isFinite(offset) || offset <= progress || offset >= route.length) return;
            double start = Math.max(progress, offset - NativeMapView.TURN_ARROW_BEFORE_METRES), end = Math.min(route.length, offset + after);
            if (end - start < 10) return;
            FloatList line = new FloatList();
            for (double dist = start; dist <= end + .01; dist += Math.max(2, (end - start) / 40)) {
                if (!project(c, route.at(Math.min(dist, end)))) return;
                line.add(pt[0], pt[1]);
            }
            int n = line.n / 2;
            if (n < 3) return;
            float lx = line.a[line.n - 2], ly = line.a[line.n - 1], px = line.a[line.n - 4], py = line.a[line.n - 3];
            float dx = lx - px, dy = ly - py, len = (float) Math.hypot(dx, dy);
            if (!Float.isFinite(len) || len < .5f) return;
            dx /= len; dy /= len;
            // A bold arrow drawn on the road at the junction (like Waze/Google): a white band following the route
            // through the turn with a dark edge, ending in a large head, so the way to go reads at a glance.
            float size = 11f * d, half = size * .9f, e = 1.8f * d;
            flat.n = 0;
            thickLine(line, 4.2f * d + e);
            triangle(lx + dx * (size + 2.2f * e), ly + dy * (size + 2.2f * e),
                    lx - dx * e - dy * (half + 1.8f * e), ly - dy * e + dx * (half + 1.8f * e),
                    lx - dx * e + dy * (half + 1.8f * e), ly - dy * e - dx * (half + 1.8f * e));
            drawFlat(0xff10202d);
            flat.n = 0;
            thickLine(line, 4.2f * d);
            triangle(lx + dx * size, ly + dy * size, lx - dy * half, ly + dx * half, lx + dy * half, ly - dx * half);
            drawFlat(0xffffffff);
        }

        /** Ground point `right` metres to the right of, and `fwd` metres ahead of, p, for a travel bearing (radians). */
        private static GeoMath.Point onGround(GeoMath.Point p, double bearing, double right, double fwd) {
            double dn = fwd * Math.cos(bearing) - right * Math.sin(bearing);
            double de = fwd * Math.sin(bearing) + right * Math.cos(bearing);
            return new GeoMath.Point(p.lat + dn / 111320.0,
                    p.lon + de / (111320.0 * Math.max(.2, Math.cos(Math.toRadians(p.lat)))));
        }

        /**
         * Lane guidance painted on the road itself, in the tilted view: ahead of the turn, one lane-wide cell per
         * lane with its arrow, the lanes to take lit and the others dim. It is laid on the ground and projected,
         * so it foreshortens with the road like the real markings (TomTom's junction view).
         */
        private void laneRoad(NativeMapProjection.Camera c, RouteRenderGeometry route,
                              List<RouteIntelligence.LaneSection> sections, double progress, double turn) {
            if (sections == null || !Double.isFinite(turn) || turn <= progress + 15 || turn > progress + LANE_ROAD_METRES) return;
            RouteIntelligence.LaneSection s = RouteIntelligence.lanesForManeuver(sections, progress, LANE_ROAD_METRES, turn);
            if (s == null || !s.trusted()) return;
            int n = s.lanes.size();
            if (n < 2 || n > 8) return;
            double sum = 0; int lit = 0;
            for (int i = 0; i < n; i++) if (s.lanes.get(i).recommended) { sum += i; lit++; }
            if (lit == 0) return;
            double centre = sum / lit;                      // the route runs over the middle of the lit lanes
            float[] quad = new float[8];
            for (double at : new double[]{turn - 38, turn - 80}) {
                if (at < progress + 6 || at + 8 > route.length) continue;
                GeoMath.Point p = route.at(at);
                double bearing = Math.toRadians(GeoMath.bearingDegrees(p, route.at(at + 8)));
                for (int i = 0; i < n; i++) {
                    RouteIntelligence.Lane lane = s.lanes.get(i);
                    double x = (i - centre) * LANE_WIDTH_METRES, h = LANE_WIDTH_METRES * .46;
                    double[][] corners = {{x - h, 0}, {x + h, 0}, {x + h, 7.5}, {x - h, 7.5}};
                    boolean ok = true;
                    for (int k = 0; k < 4 && ok; k++) {
                        ok = project(c, onGround(p, bearing, corners[k][0], corners[k][1]));
                        quad[2 * k] = pt[0]; quad[2 * k + 1] = pt[1];
                    }
                    if (!ok) continue;
                    flat.n = 0;
                    triangle(quad[0], quad[1], quad[2], quad[3], quad[4], quad[5]);
                    triangle(quad[0], quad[1], quad[4], quad[5], quad[6], quad[7]);
                    drawFlat(lane.recommended ? (lane.preferred ? 0xb83aa0ff : 0x9a2f8fff) : 0x66242e3a);
                    laneArrow(c, p, bearing, x, lane.symbol(), lane.recommended ? 0xffffffff : 0xb0b4c0cc);
                }
            }
        }

        private void laneArrow(NativeMapProjection.Camera c, GeoMath.Point p, double bearing, double x, String symbol, int colour) {
            double[][] shape;
            switch (symbol) {
                case "↑": shape = new double[][]{{0, 1.0}, {0, 5.8}}; break;
                case "↰": shape = new double[][]{{0, 1.0}, {0, 3.4}, {-1.1, 4.5}}; break;
                case "↱": shape = new double[][]{{0, 1.0}, {0, 3.4}, {1.1, 4.5}}; break;
                case "↖": shape = new double[][]{{0, 1.0}, {0, 2.8}, {-.8, 5.4}}; break;
                case "↗": shape = new double[][]{{0, 1.0}, {0, 2.8}, {.8, 5.4}}; break;
                default: return;
            }
            FloatList line = new FloatList();
            for (double[] v : shape) {
                if (!project(c, onGround(p, bearing, x + v[0], v[1]))) return;
                line.add(pt[0], pt[1]);
            }
            if (!project(c, onGround(p, bearing, x - .22, 3.0))) return;
            float ax = pt[0], ay = pt[1];
            if (!project(c, onGround(p, bearing, x + .22, 3.0))) return;
            float hw = (float) Math.hypot(pt[0] - ax, pt[1] - ay) * .5f;
            int n = line.n;
            float lx = line.a[n - 2], ly = line.a[n - 1], px = line.a[n - 4], py = line.a[n - 3];
            float dx = lx - px, dy = ly - py, len = (float) Math.hypot(dx, dy);
            if (!Float.isFinite(len) || len < .5f || !(hw > .3f)) return;
            dx /= len; dy /= len;
            flat.n = 0;
            thickLine(line, hw);
            float head = hw * 2.6f;
            triangle(lx + dx * head, ly + dy * head, lx - dy * head * .8f, ly + dx * head * .8f, lx + dy * head * .8f, ly - dx * head * .8f);
            drawFlat(colour);
        }

        /** Small direction chevrons only on the remaining route. Bounded sampling
         * keeps the cost predictable, and manoeuvre arrows retain priority. */
        private void routeDirectionArrows(NativeMapProjection.Camera c,RouteRenderGeometry route,double progress,double turn,double second,float density){
            if(!(route.length>progress)||c.scale<=0)return;
            double metresPerPixel=40075016.7*Math.max(.15,Math.cos(Math.toRadians(NativeMapProjection.lat(c.cy))))/c.scale;
            double interval=Math.max(35,Math.max(100*density*metresPerPixel,(route.length-progress)/240));
            float size=4.6f*density;flat.n=0;
            for(double at=progress+interval*.5;at<route.length-12;at+=interval){
                if(Math.abs(at-turn)<45||Math.abs(at-second)<45)continue;
                if(!project(c,route.at(at))||!onScreen(12*density))continue;
                float ax=pt[0],ay=pt[1];
                if(!project(c,route.at(Math.min(route.length,at+Math.max(5,metresPerPixel*8)))))continue;
                float dx=pt[0]-ax,dy=pt[1]-ay,len=(float)Math.hypot(dx,dy);
                if(!Float.isFinite(len)||len<1)continue;dx/=len;dy/=len;
                triangle(ax+dx*size,ay+dy*size,ax-dx*size-dy*size*.8f,ay-dy*size+dx*size*.8f,ax-dx*size+dy*size*.8f,ay-dy*size-dx*size*.8f);
            }
            if(flat.n>0)drawFlat(0xffffffff);
        }

        /** A small white arrowhead for a second turn further on. */
        private void smallArrow(NativeMapProjection.Camera c, RouteRenderGeometry route, double progress, double offset, float d) {
            if (!Double.isFinite(offset) || offset <= progress || offset >= route.length) return;
            if (!project(c, route.at(offset))) return;
            float ax = pt[0], ay = pt[1];
            if (!project(c, route.at(Math.min(route.length, offset + 18)))) return;
            float dx = pt[0] - ax, dy = pt[1] - ay, len = (float) Math.hypot(dx, dy);
            if (!Float.isFinite(len) || len <= 1) return;
            dx /= len; dy /= len;
            float size = 5.5f * d;
            flat.n = 0;
            triangle(ax + dx * size, ay + dy * size, ax - dx * size * .6f - dy * size * .65f, ay - dy * size * .6f + dx * size * .65f,
                    ax - dx * size * .6f + dy * size * .65f, ay - dy * size * .6f - dx * size * .65f);
            drawFlat(0xffffffff);
        }

        private void triangle(float ax, float ay, float bx, float by, float cx, float cy) { flat.add(ax, ay, bx, by, cx, cy); }

        /** A band at the top of a tilted view, from the background colour (top) to clear, stronger with more tilt. */
        private void drawHaze(NativeMapView.GpuFrame f) {
            float strength = (float) Math.min(1, (f.tilt - 15) / 35.0) * .85f;
            float band = (float) (height * (.18 + .14 * Math.min(1, (f.tilt - 15) / 35.0)));
            float[] bg = mix(0xffeef1e9, 0xff132634);
            float yb = 1f - 2f * band / height;
            float[] v = {-1, 1, strength, 1, 1, strength, 1, yb, 0, -1, 1, strength, 1, yb, 0, -1, yb, 0};
            FloatBuffer fb = buffer(v.length);
            fb.put(v).position(0);
            GLES30.glUseProgram(hazeProgram);
            GLES30.glUniform3f(u(hazeProgram, "u_col"), bg[0], bg[1], bg[2]);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
            GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1);
            fb.position(0); GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 12, fb);
            fb.position(2); GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 12, fb);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6);
            GLES30.glDisableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1);
        }

        /** A wide line in screen pixels with round joins and ends (like Canvas with round caps). */
        private void thickLine(FloatList line, float hw) {
            int n = line.n / 2;
            for (int i = 1; i < n; i++) {
                float ax = line.a[2 * i - 2], ay = line.a[2 * i - 1], bx = line.a[2 * i], by = line.a[2 * i + 1];
                float dx = bx - ax, dy = by - ay, len = (float) Math.hypot(dx, dy);
                if (len < .01f) continue;
                float nx = -dy / len * hw, ny = dx / len * hw;
                triangle(ax + nx, ay + ny, bx + nx, by + ny, bx - nx, by - ny);
                triangle(ax + nx, ay + ny, bx - nx, by - ny, ax - nx, ay - ny);
            }
            for (int i = 0; i < n; i++) {
                float x = line.a[2 * i], y = line.a[2 * i + 1];
                for (int k = 0; k < 12; k++) {
                    double t0 = Math.PI * 2 * k / 12, t1 = Math.PI * 2 * (k + 1) / 12;
                    triangle(x, y, x + (float) Math.cos(t0) * hw, y + (float) Math.sin(t0) * hw, x + (float) Math.cos(t1) * hw, y + (float) Math.sin(t1) * hw);
                }
            }
        }

        private void drawFlat(int colour) {
            if (flat.n == 0) return;
            FloatBuffer fb = buffer(flat.n);
            fb.put(flat.a, 0, flat.n).position(0);
            float[] col = rgba(colour);
            GLES30.glUseProgram(flatProgram);
            GLES30.glUniform2f(u(flatProgram, "u_view"), width, height);
            GLES30.glUniform4f(u(flatProgram, "u_col"), col[0], col[1], col[2], col[3]);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
            GLES30.glEnableVertexAttribArray(0);
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, fb);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, flat.n / 2);
            GLES30.glDisableVertexAttribArray(0);
        }
    }

    private static final class FloatList {
        float[] a = new float[1024]; int n;
        void add(float... v) { if (n + v.length > a.length) a = java.util.Arrays.copyOf(a, Math.max(a.length * 2, n + v.length)); for (float x : v) a[n++] = x; }
        private void room(int k) { if (n + k > a.length) a = java.util.Arrays.copyOf(a, Math.max(a.length * 2, n + k)); }
        // Fixed-size adds for per-frame use (no varargs array per call).
        void add(float x, float y) { room(2); a[n++] = x; a[n++] = y; }
        void add(float x, float y, float u, float v, float w) { room(5); a[n++] = x; a[n++] = y; a[n++] = u; a[n++] = v; a[n++] = w; }
        void add(float ax, float ay, float bx, float by, float cx, float cy) { room(6); a[n++] = ax; a[n++] = ay; a[n++] = bx; a[n++] = by; a[n++] = cx; a[n++] = cy; }
        float[] done() { return java.util.Arrays.copyOf(a, n); }
    }

    private static final class IntListG {
        int[] a = new int[1024]; int n;
        void add(int v) { if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2); a[n++] = v; }
        int[] done() { return java.util.Arrays.copyOf(a, n); }
    }

    private static float[] rgba(int c) {
        return new float[]{((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f, ((c >>> 24) & 255) / 255f};
    }

    // ---------------------------------------------------------------- shaders

    // Shader sources live in GlShaders (plain Java, so CI can compile them with glslangValidator).

    private static int shader(int type, String source) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, source);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("GPU map shader: " + GLES30.glGetShaderInfoLog(s));
        return s;
    }

    private static int program(String vs, String fs) {
        int p = GLES30.glCreateProgram();
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs));
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs));
        GLES30.glLinkProgram(p);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("GPU map program: " + GLES30.glGetProgramInfoLog(p));
        return p;
    }

    /** RGBA8 with a depth buffer (raised buildings); 4x multisampling on real phones for area edges. */
    private static final class Chooser implements GLSurfaceView.EGLConfigChooser {
        private static final int EGL_OPENGL_ES3_BIT = 0x40;
        @Override public EGLConfig chooseConfig(EGL10 egl, EGLDisplay display) {
            boolean msaa = !android.os.Build.FINGERPRINT.contains("generic") && !android.os.Build.HARDWARE.contains("ranchu")
                    && !android.os.Build.HARDWARE.contains("goldfish");
            int[] common = {EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT};
            List<int[]> attempts = new ArrayList<>();
            if (msaa) attempts.add(concat(common, new int[]{EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 4, EGL10.EGL_NONE}));
            attempts.add(concat(common, new int[]{EGL10.EGL_NONE}));
            for (int[] spec : attempts) {
                int[] count = new int[1];
                EGLConfig[] configs = new EGLConfig[1];
                if (egl.eglChooseConfig(display, spec, configs, 1, count) && count[0] > 0) return configs[0];
            }
            int[] count = new int[1];
            EGLConfig[] configs = new EGLConfig[1];
            egl.eglChooseConfig(display, new int[]{EGL10.EGL_NONE}, configs, 1, count);
            return configs[0];
        }
        private static int[] concat(int[] a, int[] b) { int[] c = new int[a.length + b.length]; System.arraycopy(a, 0, c, 0, a.length); System.arraycopy(b, 0, c, a.length, b.length); return c; }
    }
}
