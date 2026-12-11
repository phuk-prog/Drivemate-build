package com.drivemate.app;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * DriveMate GPU engine benchmark, same place and camera moves every run, so rounds can be compared.
 *
 * Scenarios: cold start (time to first roads), pan + zoom, tilt + rotate (driving-like), zoom sweep 12→20.
 * For each: graphics-thread frames (fps, draw time p50/p95/worst, gaps over 33/50 ms) and main-thread pacing
 * (mean, worst, frames over 33 ms). At fixed zooms: road segments and names drawn, plus a screenshot.
 * One "GpuBench: RESULT {...}" line in logcat; JSON and screenshots in files/gpu-bench.
 */
public class GpuEngineBenchmarkTest {
    private static final String TAG = "GpuBench";

    interface Move { void at(DriveMap map, double t); }

    @Test public void benchmark() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        String fixture = InstrumentationRegistry.getArguments().getString("displayFixture","stockport");
        assertTrue("Unknown fixture", fixture.equals("stockport") || fixture.equals("five-ways"));
        boolean fiveWays = fixture.equals("five-ways");
        DmUnifiedRegion region;
        DmTileEngine.Route sample;
        GeoMath.Point c;
        String fixtureHash = "";
        if (fiveWays) {
            // Test APK assets only: never included in the signed production app.
            android.content.res.AssetManager assets = ins.getContext().getAssets();
            String folder = "dmtiles-five-ways/";
            byte[] raw = DmTileEngine.read(assets.open(folder+"manifest.json"),2_000_000);
            String hash = new String(DmTileEngine.read(assets.open(folder+"manifest.sha256"),128),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            JSONObject manifest = new JSONObject(new String(raw,java.nio.charset.StandardCharsets.UTF_8));
            assertTrue("Wrong reference region", "five-ways-birmingham".equals(manifest.getString("region_id")));
            assertTrue("Wrong geometry contract", "way-node-segments-v1".equals(manifest.getString("geometry_contract")));
            fixtureHash = manifest.getString("source_sha256");
            region = new DmUnifiedRegion(raw,hash,n->assets.open(folder+n+".bin"),
                    new double[]{-1.945,52.455,-1.890,52.490});
            c = new GeoMath.Point(52.473216,-1.919025);
            // Fixed candidate endpoints around the junction; choose the first connected source-backed route.
            sample = null;
            Exception last = null;
            for (double[] pair : new double[][]{
                    {52.4733,-1.9240,52.4713,-1.9129},
                    {52.4760,-1.9190,52.4708,-1.9193},
                    {52.4708,-1.9193,52.4733,-1.9240}}) {
                try {
                    DmTileEngine.Route candidate = region.engine.route(new GeoMath.Point(pair[0],pair[1]),new GeoMath.Point(pair[2],pair[3]));
                    if(candidate.metres>=200 && candidate.points.size()>=5){sample=candidate;break;}
                } catch(Exception e){last=e;}
            }
            if(sample==null)throw new java.io.IOException("No connected Five Ways route",last);
            assertTrue("Fixture does not cover fixed centre",region.covers(c));
        } else {
            region = new DmUnifiedRegion(app, true);
            sample = region.sample(true);
            c = GeoMath.pointAtDistance(sample.points, sample.metres * .4);
        }
        final DmTileEngine.Route route = sample;
        NativeMapScene scene = region.nativeScene(route);
        assertTrue("Route context does not cover benchmark centre",scene.covers(c));
        // No system permission dialog may cover the map in the captures (it did in every capture until 30 Nov 2026).
        for (String permission : new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION})
            ins.getUiAutomation().grantRuntimePermission(app.getPackageName(), permission);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            ins.getUiAutomation().grantRuntimePermission(app.getPackageName(), android.Manifest.permission.POST_NOTIFICATIONS);
        File dir = new File(app.getExternalFilesDir(null), fiveWays?"gpu-bench-five-ways":"gpu-bench");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        // The one-time "Download your area's map?" prompt (shown on Wi-Fi with no map area installed) covered every
        // capture on a fresh emulator. Mark it as already offered: the benchmark measures the map, not onboarding.
        // Previous acceptance stages deliberately save a trip. This fixture measures an idle map,
        // so persisted trip recovery must not cover the renderer with its legitimate resume dialog.
        new DriveSettingsRepository(app).forgetTrip();
        TripSession.clear();
        app.getSharedPreferences("drivemate_settings", Context.MODE_PRIVATE).edit().putBoolean("map_pack_offered", true).commit();
        MainActivity a = (MainActivity) ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        JSONObject r = new JSONObject();
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("vectorMap");
            field.setAccessible(true);
            NativeMapController map = (NativeMapController) field.get(a);
            assertNotNull(map);
            GlBaseView gl = map.gpu();
            assertNotNull("GPU engine not running", gl);
            // Cold start: time to first roads.
            long start = SystemClock.elapsedRealtime();
            ins.runOnMainSync(() -> { map.setSharedRoute(scene, route.points, NativeRegionalRouter.PROVIDER); map.setCamera(c, 17, 0); });
            AtomicBoolean roads = new AtomicBoolean();
            while (SystemClock.elapsedRealtime() - start < 90000) {
                ins.runOnMainSync(() -> roads.set(map.hasRenderedRoads()));
                if (roads.get()) break;
                SystemClock.sleep(100);
            }
            assertTrue("no roads", roads.get());
            r.put("roadsAfterMs", SystemClock.elapsedRealtime() - start);
            SystemClock.sleep(4000);
            r.put("timingScope", "GL-thread CPU draw submission/start intervals; not GPU execution or presented frames");
            r.put("comparisonScope", "GPU X enabled; compare the same fixed-duration replay on the same device and pinned map against the baseline commit");
            r.put("device", android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL);
            r.put("fixture", fiveWays?"five-ways-pinned-v1":"stockport-pinned-v1");
            if(fiveWays)r.put("fixtureSha256",fixtureHash);
            r.put("sourceSha256", region.parentSource);
            r.put("centerLat", c.lat);
            r.put("centerLon", c.lon);
            r.put("checkedEdges", scene.checkedEdges);
            r.put("sourceShapes", scene.shapes.size());
            assertTrue("No source edge proof", scene.checkedEdges > 0);
            assertTrue("Missing map source identity", region.parentSource.matches("[0-9a-fA-F]{64}"));
            r.put("sdk", android.os.Build.VERSION.SDK_INT);
            r.put("graphics", graphicsInfo(gl));
            r.put("persistentRoute", verifyRouteProgress(ins, map, gl, route.metres));
            // A busy shared test machine slows everything: a fixed piece of work, timed, says how busy it was.
            r.put("machineMs", machineMs());
            Move panZoom = (m, t) -> m.setCamera(
                    new GeoMath.Point(c.lat + .004 * Math.sin(t * Math.PI * 2), c.lon + .008 * t), 17 - 2 * Math.sin(t * Math.PI), 0);
            Move tiltRotate = (m, t) -> m.setBrowseCamera(
                    new GeoMath.Point(c.lat + .001 * t, c.lon), 17.5, 360 * t, 55 * Math.sin(t * Math.PI), 360 * t);
            Move zoomSweep = (m, t) -> m.setCamera(c, 12 + 8 * t, 0);
            r.put("panZoom", median(ins, map, gl, panZoom));
            r.put("tiltRotate", median(ins, map, gl, tiltRotate));
            r.put("zoomSweep", median(ins, map, gl, zoomSweep));
            JSONObject ab = new JSONObject();
            ab.put("panZoom", pairedAB(ins, map, gl, panZoom));
            ab.put("tiltRotate", pairedAB(ins, map, gl, tiltRotate));
            ab.put("zoomSweep", pairedAB(ins, map, gl, zoomSweep));
            r.put("pairedAB", ab);
            r.put("machineMsAfter", machineMs());
            // Fixed camera matrix on the actual renderer. Regional fixture is not national coverage.
            JSONArray detail = new JSONArray();
            for (boolean night : new boolean[]{false, true}) {
                ins.runOnMainSync(() -> map.setNightMode(night));
                for (double z : new double[]{12, 14, 16, 18, 20}) for (double tilt : new double[]{0, 45}) {
                    double pitch = Math.min(tilt, NativeMapProjection.maxTilt(z));
                    ins.runOnMainSync(() -> map.setBrowseCamera(c, z, 0, pitch, 0));
                    long deadline = SystemClock.elapsedRealtime() + 15000;
                    boolean matched = false;
                    while (SystemClock.elapsedRealtime() < deadline) {
                        double[] actual = gl.lastCamera();
                        if (actual != null && Math.abs(actual[0]-c.lat)<1e-7
                                && Math.abs(actual[1]-c.lon)<1e-7 && Math.abs(actual[2]-z)<.001
                                && Math.abs(actual[3])<.001 && Math.abs(actual[4]-pitch)<.001) {
                            matched = true; break;
                        }
                        SystemClock.sleep(100);
                    }
                    assertTrue("Renderer did not reach requested camera", matched);
                    SystemClock.sleep(3500);
                    AtomicReference<int[]> counts = new AtomicReference<>();
                    // The home panel covers the lower ~55% of the map; the benchmark measures the map itself.
                    ins.runOnMainSync(() -> hideHomePanel(a));
                    ins.waitForIdleSync(); SystemClock.sleep(600);
                    ins.runOnMainSync(() -> {
                        int[] at = new int[2]; map.mapView().getLocationOnScreen(at);
                        android.view.WindowInsets insets = a.getWindow().getDecorView().getRootWindowInsets();
                        int statusBar = insets == null ? 0 : insets.getSystemWindowInsetTop();
                        counts.set(new int[]{map.mapView().roadsDrawn(), gl.labelsDrawn(),
                            map.mapView().getWidth(), map.mapView().getHeight(), at[0], at[1], statusBar});
                    });
                    int[] v = counts.get();
                    assertTrue("No rendered roads at zoom "+z, v[0]>0);
                    assertTrue("Empty viewport",v[2]>0 && v[3]>0);
                    String name = (night?"night":"day")+"-z"+(int)z+"-t"+(int)tilt+".png";
                    // A dialog or another window in front takes focus from the map: the capture would not show the map.
                    assertMapInFront(ins, a, name);
                    Bitmap shot = NativeScreenshot.capture(ins, a);
                    assertNotNull("Missing frame "+name, shot);
                    JSONObject signature;
                    try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
                        assertTrue("Screenshot encode failed", shot.compress(Bitmap.CompressFormat.PNG, 100, out));
                        signature = mapSignature(shot, v[4], Math.max(v[5], v[6]), v[4] + v[2], v[5] + v[3]);
                    } finally { shot.recycle(); }
                    double widthMetres = 2*Math.PI*6378137*Math.cos(Math.toRadians(c.lat))*v[2]/(256*Math.pow(2,z));
                    detail.put(new JSONObject().put("zoom",z).put("tilt",tilt).put("actualTilt",pitch)
                            .put("night",night).put("segments",v[0]).put("names",v[1])
                            .put("width",v[2]).put("height",v[3]).put("nominalWidthMetres",widthMetres)
                            .put("image",name).put("quality",gl.visualQuality()).put("labelState",gl.labelState()).put("mapSignature",signature));
                }
            }
            r.put("detail", detail);
            r.put("framing", "home panel hidden for captures (since 30 Nov 2026); map view below the status bar");
            AtomicReference<String> stats = new AtomicReference<>();
            ins.runOnMainSync(() -> stats.set(map.cacheStats()));
            r.put("state", stats.get());
            r.put("peakTileJobs", gl.peakTileJobs());
            r.put("finalVisualQuality", gl.visualQuality());
            r.put("endGraphics", graphicsInfo(gl));
            assertTrue("GL errors at start",r.getJSONObject("graphics").getJSONArray("glErrors").length()==0);
            assertTrue("GL errors at end",r.getJSONObject("endGraphics").getJSONArray("glErrors").length()==0);
            assertTrue("tile job queue exceeded its bound", gl.peakTileJobs() <= GlBaseView.MAX_TILE_JOBS);
            try (FileOutputStream out = new FileOutputStream(new File(dir, "result.json"))) { out.write(r.toString(2).getBytes("UTF-8")); }
            Log.i(TAG, "RESULT " + r);
        } finally {
            ins.runOnMainSync(a::finish);
            SystemClock.sleep(1000);
        }
    }

    /**
     * The map's window must have focus before a capture. A fresh phone-profile emulator can show a system dialog
     * (for example "System UI isn't responding"): close system dialogs and wait up to 10 s; if something still
     * covers the map, fail naming the window in front.
     */
    static void assertMapInFront(Instrumentation ins, MainActivity a, String name) throws Exception {
        AtomicBoolean focused = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (true) {
            // The activity's own focus, not the system's focused window: an in-app dialog belongs to DriveMate's
            // window token, so the system reports DriveMate in front while the dialog covers the map (seen on the
            // phone-sized run, 1 Dec 2026: "Download your area's map?").
            ins.runOnMainSync(() -> focused.set(a.hasWindowFocus()));
            if (focused.get() || SystemClock.elapsedRealtime() > deadline) break;
            shell(ins, "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS");
            SystemClock.sleep(1000);
        }
        if (!focused.get()) {
            // Recreated activity: the test would drive one map while a new instance is on screen.
            AtomicReference<String> recreated = new AtomicReference<>();
            ins.runOnMainSync(() -> {
                for (android.app.Activity r : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED))
                    if (r != a && r instanceof MainActivity)
                        recreated.set("MainActivity was recreated (test holds a "
                                + (a.isDestroyed() ? "destroyed" : "live") + " instance); configuration change: "
                                + a.getResources().getConfiguration().diff(r.getResources().getConfiguration())
                                + " (old " + a.getResources().getConfiguration() + " / new " + r.getResources().getConfiguration() + ")");
            });
            String windows = shell(ins, "dumpsys window displays");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("mCurrentFocus=[^\\n]*").matcher(windows);
            fail("Map window not in front before " + name + ": " + (recreated.get() != null ? recreated.get() + "; " : "")
                    + (m.find() ? m.group() : "focus unknown"));
        }
    }

    private static String shell(Instrumentation ins, String command) throws Exception {
        android.os.ParcelFileDescriptor fd = ins.getUiAutomation().executeShellCommand(command);
        StringBuilder out = new StringBuilder();
        try (java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0 && out.length() < 200000) out.append(new String(buf, 0, n, "UTF-8"));
        }
        return out.toString();
    }

    /** Hides the bottom home panel (destinations) so captures show the whole map; true if it was found. */
    static boolean hideHomePanel(MainActivity a) {
        try {
            java.lang.reflect.Field f = MainActivity.class.getDeclaredField("homePanel");
            f.setAccessible(true);
            android.view.View panel = (android.view.View) f.get(a);
            if (panel == null) return false;
            panel.setVisibility(android.view.View.GONE);
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** Side of the coarse map-area signature, in cells across. */
    static final int SIGNATURE_COLUMNS = 96;
    /** Width of the whole-screen colour thumbnail kept in result.json (printed to the CI log for review). */
    static final int THUMB_COLUMNS = 72;

    /**
     * Map-area evidence that is stable between identical runs (the whole-screen PNG is not: it includes the
     * status-bar clock). Crops to the map view below the status bar, then records:
     * a 96-cell-wide luma grid (perceptual change, compared with a tolerance by tools/report_display_benchmark.py)
     * and the share of pixels in the route's blue (route visibility; the report fails if the route vanishes).
     */
    static JSONObject mapSignature(Bitmap shot, int left, int top, int right, int bottom) throws Exception {
        left = Math.max(0, left); top = Math.max(0, top);
        right = Math.min(shot.getWidth(), right); bottom = Math.min(shot.getHeight(), bottom);
        assertTrue("Map area outside screenshot", right - left > 48 && bottom - top > 48);
        Bitmap soft = shot.getConfig() == Bitmap.Config.HARDWARE ? shot.copy(Bitmap.Config.ARGB_8888, false) : shot;
        Bitmap crop = Bitmap.createBitmap(soft, left, top, right - left, bottom - top);
        int rows = Math.max(1, Math.round(SIGNATURE_COLUMNS * (bottom - top) / (float) (right - left)));
        Bitmap small = Bitmap.createScaledBitmap(crop, SIGNATURE_COLUMNS, rows, true);
        int[] px = new int[SIGNATURE_COLUMNS * rows];
        small.getPixels(px, 0, SIGNATURE_COLUMNS, 0, 0, SIGNATURE_COLUMNS, rows);
        StringBuilder hex = new StringBuilder(px.length * 2);
        for (int c : px) {
            int luma = Math.round(.299f * ((c >> 16) & 255) + .587f * ((c >> 8) & 255) + .114f * (c & 255));
            hex.append(Character.forDigit(luma >> 4, 16)).append(Character.forDigit(luma & 15, 16));
        }
        // Route fill (day 0xff0879ff / night 0xff4a9dff): strongly blue. Water, motorways and the navy route
        // edge are excluded by the thresholds. Every second pixel each way keeps the cost bounded.
        int w = crop.getWidth(), h = crop.getHeight(), blue = 0, sampled = 0;
        int[] row = new int[w];
        for (int y = 0; y < h; y += 2) {
            crop.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += 2) {
                int c = row[x], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                sampled++;
                if (b >= 180 && b - r >= 100 && b - g >= 40) blue++;
            }
        }
        // Whole-screen colour thumbnail (RGB bytes, base64): lets a reviewer see the frame from the CI log alone.
        int thumbRows = Math.max(1, Math.round(THUMB_COLUMNS * soft.getHeight() / (float) soft.getWidth()));
        Bitmap thumb = Bitmap.createScaledBitmap(soft, THUMB_COLUMNS, thumbRows, true);
        int[] tp = new int[THUMB_COLUMNS * thumbRows];
        thumb.getPixels(tp, 0, THUMB_COLUMNS, 0, 0, THUMB_COLUMNS, thumbRows);
        byte[] rgb = new byte[tp.length * 3];
        for (int i = 0; i < tp.length; i++) { rgb[3*i] = (byte) (tp[i] >> 16); rgb[3*i+1] = (byte) (tp[i] >> 8); rgb[3*i+2] = (byte) tp[i]; }
        if (thumb != soft) thumb.recycle();
        if (small != crop) small.recycle();
        if (crop != soft) crop.recycle();
        if (soft != shot) soft.recycle();
        return new JSONObject().put("columns", SIGNATURE_COLUMNS).put("rows", rows).put("luma", hex.toString())
                .put("thumb", new JSONObject().put("columns", THUMB_COLUMNS).put("rows", thumbRows)
                        .put("screen", new JSONArray().put(shot.getWidth()).put(shot.getHeight()))
                        .put("rgbBase64", android.util.Base64.encodeToString(rgb, android.util.Base64.NO_WRAP)))
                .put("crop", new JSONArray().put(left).put(top).put(right).put(bottom))
                .put("routePixelShare", blue / (double) Math.max(1, sampled));
    }

    private static JSONObject graphicsInfo(GlBaseView gl) throws Exception {
        AtomicReference<JSONObject> info=new AtomicReference<>();
        CountDownLatch ready=new CountDownLatch(1);
        gl.queueEvent(()->{
            try{
                JSONObject j=new JSONObject();
                j.put("vendor",android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_VENDOR));
                j.put("renderer",android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_RENDERER));
                j.put("version",android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_VERSION));
                int[] size=new int[1];android.opengl.GLES30.glGetIntegerv(android.opengl.GLES30.GL_MAX_TEXTURE_SIZE,size,0);
                j.put("maxTextureSize",size[0]);
                JSONArray errors=new JSONArray();
                for(int i=0;i<16;i++){int error=android.opengl.GLES30.glGetError();if(error==android.opengl.GLES30.GL_NO_ERROR)break;errors.put(error);}
                j.put("glErrors",errors);info.set(j);
            }catch(Exception e){Log.w(TAG,"GL diagnostics failed",e);}
            finally{ready.countDown();}
        });
        assertTrue("GL diagnostics timeout",ready.await(10,TimeUnit.SECONDS));
        assertNotNull("GL diagnostics missing",info.get());
        return info.get();
    }

    /** A progress-only update must be consumed by the renderer without rebuilding route geometry. */
    private static JSONObject verifyRouteProgress(Instrumentation ins, DriveMap map, GlBaseView gl, double length) throws Exception {
        assertTrue("sample route too short", length > 0);
        // Settle the initial mesh and traffic reference before recording the counter.
        awaitProgress(ins, map, gl, length * .05);
        long builds = gl.routeMeshBuilds(), bytes = gl.uploadBytes();
        assertTrue("route mesh never built", builds > 0);
        for (double fraction : new double[]{.15, .35, .6, .25, .85, .95}) {
            awaitProgress(ins, map, gl, length * fraction);
            assertTrue("progress rebuilt persistent route", gl.routeMeshBuilds() == builds);
        }
        awaitProgress(ins, map, gl, 0);
        assertTrue("progress reset rebuilt persistent route", gl.routeMeshBuilds() == builds);
        return new JSONObject().put("progressUpdates", 7).put("routeMeshRebuilds", gl.routeMeshBuilds() - builds)
                .put("allMeshUploadBytes", gl.uploadBytes() - bytes);
    }

    private static void awaitProgress(Instrumentation ins, DriveMap map, GlBaseView gl, double progress) {
        float expected = GpuRoutePolicy.progress(progress);
        ins.runOnMainSync(() -> map.setConfirmedRouteProgress(progress));
        long deadline = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < deadline && gl.renderedRouteProgress() != expected) SystemClock.sleep(20);
        assertTrue("render thread did not consume progress " + progress, gl.renderedRouteProgress() == expected);
    }

    /**
     * Same machine, same job, alternating: A (this round's improvements off) then B (on), three times each, in turn
     * so a slow stretch of the shared machine hits both alike. Reports the middle value of each and B/A.
     */
    private static JSONObject pairedAB(Instrumentation ins, DriveMap map, GlBaseView gl, Move move) throws Exception {
        JSONObject[] off = new JSONObject[3], on = new JSONObject[3];
        try {
            for (int i = 0; i < 3; i++) {
                GlBaseView.improvements = false; SystemClock.sleep(1500); off[i] = scenario(ins, map, gl, 4000, move);
                GlBaseView.improvements = true;  SystemClock.sleep(1500); on[i] = scenario(ins, map, gl, 4000, move);
            }
        } finally { GlBaseView.improvements = true; }
        JSONObject a = middle(off), b = middle(on), ratio = new JSONObject();
        for (String k : new String[]{"drawP50Ms", "drawP95Ms", "drawWorstMs", "gapP95Ms", "gaps50", "glSubmissionFps", "uiJanky"}) {
            double x = a.getDouble(k), y = b.getDouble(k);
            ratio.put(k, x == 0 ? (y == 0 ? 1.0 : 99.0) : Math.round(y / x * 100) / 100.0);
        }
        return new JSONObject().put("off", a).put("on", b).put("onOverOff", ratio);
    }

    /** Three fixed-duration repeats, all with GPU X enabled. No misleading partial A/B flag. */
    private static JSONObject median(Instrumentation ins, DriveMap map, GlBaseView gl, Move move) throws Exception {
        JSONObject[] runs=new JSONObject[3];
        GlBaseView.improvements=true;
        for(int i=0;i<runs.length;i++){
            SystemClock.sleep(1500);
            runs[i]=scenario(ins,map,gl,4000,move);
        }
        JSONArray all=new JSONArray();
        for(JSONObject run:runs)all.put(run);
        return new JSONObject().put("current",middle(runs)).put("runs",all);
    }

    private static JSONObject middle(JSONObject[] runs) throws Exception {
        JSONObject out = new JSONObject();
        java.util.Iterator<String> keys = runs[0].keys();
        while (keys.hasNext()) {
            String k = keys.next();
            double[] v = {runs[0].getDouble(k), runs[1].getDouble(k), runs[2].getDouble(k)};
            java.util.Arrays.sort(v);
            out.put(k, v[1]);
        }
        return out;
    }

    /** Milliseconds for a fixed piece of arithmetic (best of 3): the test machine's speed at the time. */
    private static long machineMs() {
        long best = Long.MAX_VALUE; double sink = 0;
        for (int r = 0; r < 3; r++) {
            long t0 = SystemClock.elapsedRealtimeNanos();
            for (int i = 1; i < 3_000_000; i++) sink += Math.sqrt(i) * Math.sin(i);
            best = Math.min(best, (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000);
        }
        if (sink == 42) Log.i(TAG, "unlikely");
        return best;
    }

    /** Moves the camera for a fixed elapsed time on every display, regardless of refresh rate. */
    private static JSONObject scenario(Instrumentation ins, DriveMap map, GlBaseView gl, int durationMs, Move move) throws Exception {
        List<Long> stamps = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        long routeBuilds = gl.routeMeshBuilds(), uploadBytes = gl.uploadBytes();
        gl.benchReset();
        ins.runOnMainSync(() -> Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            long start=-1;
            @Override public void doFrame(long nanos) {
                if(start<0)start=nanos;
                stamps.add(nanos);
                double t=Math.min(1,(nanos-start)/(durationMs*1e6));
                move.at(map,t);
                if(t<1)Choreographer.getInstance().postFrameCallback(this);
                else done.countDown();
            }
        }));
        assertTrue(done.await(90, TimeUnit.SECONDS));
        SystemClock.sleep(300);
        double[] g = gl.benchStats();
        assertTrue("GL renderer produced too few frames",g[0]>1);
        int janky = 0; double total = 0, worst = 0;
        for (int i = 1; i < stamps.size(); i++) {
            double ms = (stamps.get(i) - stamps.get(i - 1)) / 1e6;
            total += ms; worst = Math.max(worst, ms);
            if (ms > 33) janky++;
        }
        return new JSONObject()
                .put("uiMeanMs", round(total / Math.max(1, stamps.size() - 1))).put("uiWorstMs", round(worst)).put("uiJanky", janky)
                .put("glFrames", (int) g[0]).put("glSubmissionFps", round(g[1])).put("drawP50Ms", round(g[2])).put("drawP95Ms", round(g[3]))
                .put("drawWorstMs", round(g[4])).put("gapP95Ms", round(g[5])).put("gaps33", (int) g[6]).put("gaps50", (int) g[7])
                .put("routeMeshBuilds", gl.routeMeshBuilds() - routeBuilds).put("uploadBytes", gl.uploadBytes() - uploadBytes);
    }

    private static double round(double v) { return Math.round(v * 10) / 10.0; }
}
