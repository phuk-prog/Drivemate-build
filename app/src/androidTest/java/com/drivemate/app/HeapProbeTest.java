package com.drivemate.app;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Heap measurements for the tile cache (diagnostic, lab branch only). Logs to logcat (tag NavLab) and to
 * files/navlab/heapprobe.log. Every test is meant to run in its own instrumentation process.
 */
@RunWith(AndroidJUnit4.class)
public class HeapProbeTest {
    private static final String TAG = "NavLab";
    private static File logFile;

    private static void out(Context app, String line) {
        Log.i(TAG, line);
        try {
            if (logFile == null) {
                File dir = new File(app.getExternalFilesDir(null), "navlab");
                dir.mkdirs();
                logFile = new File(dir, "heapprobe.log");
            }
            try (FileOutputStream f = new FileOutputStream(logFile, true)) {
                f.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }

    private static long used() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    private static long kb(long bytes) { return bytes / 1024; }

    private static void gc() {
        System.gc();
        System.runFinalization();
        System.gc();
    }

    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static int mapSize(Object o, String name) {
        try { return ((Map<?, ?>) field(o, name)).size(); } catch (Exception e) { return -1; }
    }

    private static int setSize(Object o, String name) {
        try { return ((java.util.Collection<?>) field(o, name)).size(); } catch (Exception e) { return -1; }
    }

    private static int keptAlive(DmTileEngine e) {
        try {
            int n = 0;
            synchronized (e) {
                for (Object ref : ((Map<?, ?>) field(e, "kept")).values()) {
                    if (((java.lang.ref.SoftReference<?>) ref).get() != null) n++;
                }
            }
            return n;
        } catch (Exception x) { return -1; }
    }

    private static String lazyState(Object lazy) throws Exception {
        if (field(lazy, "value") != null) return "P";
        Object text = field(lazy, "text");
        if (text != null) return "t" + (((String) text).length() / 1024) + "k";
        return field(lazy, "source") != null ? "s" : "-";
    }

    private static String tileStats(Object tile) throws Exception {
        StringBuilder s = new StringBuilder("n=" + ((Map<?, ?>) field(tile, "nodes")).size());
        for (String n : new String[]{"features", "places", "roadsideNodes", "enforcement"}) {
            s.append(' ').append(n.charAt(0)).append('=').append(lazyState(field(tile, n)));
        }
        s.append(" tags=").append(field(tile, "roadTags") != null ? "Y" : "n");
        s.append(" pidx=").append(field(tile, "placeIndex") != null ? "Y" : "n");
        return s.toString();
    }

    private static String deep(DmTileEngine e) {
        StringBuilder s = new StringBuilder();
        try {
            synchronized (e) {
                for (Map.Entry<?, ?> t : ((Map<?, ?>) field(e, "cache")).entrySet()) {
                    s.append("\n  cache ").append(t.getKey()).append(' ').append(tileStats(t.getValue()));
                }
                for (Map.Entry<?, ?> t : ((Map<?, ?>) field(e, "kept")).entrySet()) {
                    Object tile = ((java.lang.ref.SoftReference<?>) t.getValue()).get();
                    s.append("\n  kept  ").append(t.getKey()).append(' ').append(tile == null ? "cleared" : tileStats(tile));
                }
            }
        } catch (Throwable x) { s.append(" deep failed ").append(x); }
        return s.toString();
    }

    /** Polls heap use and tile counts while a route is being planned on another thread (the test thread). */
    private static final class Sampler extends Thread {
        volatile boolean running = true;
        volatile long peakUsed, peakCache, peakKept;
        private final DmTileEngine engine;
        Sampler(DmTileEngine e) { engine = e; setDaemon(true); }
        @Override public void run() {
            while (running) {
                peakUsed = Math.max(peakUsed, used());
                peakCache = Math.max(peakCache, mapSize(engine, "cache"));
                peakKept = Math.max(peakKept, mapSize(engine, "kept"));
                SystemClock.sleep(10);
            }
        }
    }

    private static long count(Class<?> c) {
        try {
            Method m = android.os.Debug.class.getDeclaredMethod("countInstancesOfClass", Class.class);
            m.setAccessible(true);
            return (Long) m.invoke(null, c);
        } catch (Throwable t) { return -1; }
    }

    /** Logs the heap and the tile cache every few seconds until the process ends (a drive may die of OOM on a worker thread). */
    static void startMonitor(final Context app, final String label) {
        Thread t = new Thread(() -> {
            long began = SystemClock.elapsedRealtime();
            while (true) {
                try {
                    DmTileEngine e = NativeRegionPacks.stockport(app).engine;
                    long u = used();
                    out(app, "HPM " + label + " t=" + (SystemClock.elapsedRealtime() - began) / 1000 + "s usedKB=" + kb(u)
                            + " cache=" + mapSize(e, "cache") + " kept=" + mapSize(e, "kept") + " keptAlive=" + keptAlive(e)
                            + " pinned=" + setSize(e, "pinned") + " pssKB=" + Debug.getPss()
                            + " jsonArrays=" + count(JSONArray.class) + " mainActivities=" + count(MainActivity.class)
                            + " routes=" + count(TomTomApi.Route.class));
                } catch (Throwable x) { Log.i(TAG, "HPM failed " + x); }
                SystemClock.sleep(8000);
            }
        }, "heap-monitor");
        t.setDaemon(true);
        t.start();
    }

    /** Instance counts of the app's own classes (largest first) and of the common array and JSON types. */
    @SuppressWarnings("deprecation")
    private static void histogram(Context app, String label) {
        try {
            java.util.List<String> lines = new java.util.ArrayList<>();
            dalvik.system.DexFile dex = new dalvik.system.DexFile(app.getApplicationInfo().sourceDir);
            java.util.Enumeration<String> names = dex.entries();
            ClassLoader cl = app.getClassLoader();
            java.util.List<long[]> counts = new java.util.ArrayList<>();
            java.util.List<String> labels = new java.util.ArrayList<>();
            while (names.hasMoreElements()) {
                String n = names.nextElement();
                if (!n.startsWith("com.drivemate.app.")) continue;
                try {
                    Class<?> c = Class.forName(n, false, cl);
                    long k = count(c);
                    if (k >= 20) { counts.add(new long[]{k, labels.size()}); labels.add(n.substring(18)); }
                } catch (Throwable ignored) { }
            }
            Class<?>[] more = {JSONArray.class, JSONObject.class, String.class, byte[].class, long[].class, int[].class,
                    double[].class, float[].class, short[].class, char[].class, java.util.HashMap.class, java.util.ArrayList.class,
                    java.util.LinkedHashMap.class, android.graphics.Bitmap.class, java.nio.ByteBuffer.class};
            for (Class<?> c : more) { counts.add(new long[]{count(c), labels.size()}); labels.add(c.getSimpleName()); }
            counts.sort((a, b) -> Long.compare(b[0], a[0]));
            StringBuilder s = new StringBuilder("HP hist " + label + ":");
            for (int i = 0; i < Math.min(60, counts.size()); i++) s.append(' ').append(labels.get((int) counts.get(i)[1])).append('=').append(counts.get(i)[0]);
            out(app, s.toString());
        } catch (Throwable t) { out(app, "HP hist failed " + t); }
    }

    private static int idNumber(String id) {
        try { return Integer.parseInt(id.substring(id.lastIndexOf('-') + 1)); } catch (Exception e) { return -1; }
    }

    private static GeoMath.Point point(JSONArray latLon) throws Exception {
        return new GeoMath.Point(latLon.getDouble(0), latLon.getDouble(1));
    }

    private static JSONArray pairs(Instrumentation ins) throws Exception {
        return new JSONArray(new String(
                DmTileEngine.read(ins.getContext().getAssets().open("navlab-pairs.json"), 8_000_000), StandardCharsets.UTF_8));
    }

    private static void writeRows(Context app, String name, JSONArray rows) throws Exception {
        File dir = new File(app.getExternalFilesDir(null), "navlab");
        dir.mkdirs();
        try (FileOutputStream f = new FileOutputStream(new File(dir, name))) {
            f.write(rows.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** floor=true: after every route release the tile cache and collect, to see what else grows. */
    private void manyRoutes(boolean floor, String rowsName) throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        JSONArray pairs = pairs(ins);
        NativeRegionalRouter router = new NativeRegionalRouter(app);
        DmTileEngine engine = NativeRegionPacks.stockport(app).engine;
        String mode = floor ? "floor" : "plain";
        out(app, "HP " + mode + " start heapLimitMB=" + Runtime.getRuntime().maxMemory() / 1048576 + " usedKB=" + kb(used())
                + " keys=" + engine.keys().size());
        JSONArray rows = new JSONArray();
        int n = 0;
        try {
            for (int i = 0; i < pairs.length(); i++) {
                JSONObject p = pairs.getJSONObject(i);
                String set = p.getString("set");
                if (!"pack".equals(set) && !"drive".equals(set)) continue;
                String id = p.getString("id");
                boolean hold = idNumber(id) >= 40;
                long before = used();
                Sampler s = new Sampler(engine);
                s.start();
                long t = SystemClock.elapsedRealtime();
                JSONObject row = new JSONObject().put("id", id);
                try {
                    TomTomApi.Route r = router.preview(point(p.getJSONArray("o")), point(p.getJSONArray("d")));
                    row.put("ok", true).put("distance_m", r.lengthMetres).put("duration_s", r.timeSeconds)
                            .put("instructions", r.instructions.size());
                } catch (Exception e) {
                    row.put("ok", false).put("error", e.getClass().getSimpleName());
                }
                long ms = SystemClock.elapsedRealtime() - t;
                s.running = false;
                s.join();
                n++;
                long after = used();
                gc();
                long gcUsed = used();
                String line = "HP " + mode + " #" + n + " " + (hold ? "H" : id) + " ok=" + row.optBoolean("ok") + " ms=" + ms
                        + " beforeKB=" + kb(before) + " peakKB=" + kb(s.peakUsed) + " afterKB=" + kb(after) + " afterGcKB=" + kb(gcUsed)
                        + " peakCache=" + s.peakCache + " peakKept=" + s.peakKept + " cache=" + mapSize(engine, "cache")
                        + " kept=" + mapSize(engine, "kept") + " keptAlive=" + keptAlive(engine) + " pinned=" + setSize(engine, "pinned")
                        + " pssKB=" + Debug.getPss() + " nativeKB=" + kb(Debug.getNativeHeapAllocatedSize());
                if (floor) {
                    NativeRegionPacks.releaseMemory();
                    gc();
                    line += " floorKB=" + kb(used());
                }
                out(app, line);
                rows.put(row);
            }
        } catch (OutOfMemoryError oom) {
            String where = "";
            StackTraceElement[] st = oom.getStackTrace();
            for (int k = 0; k < Math.min(6, st.length); k++) where += " <- " + st[k].getClassName() + "." + st[k].getMethodName() + ":" + st[k].getLineNumber();
            String d = deep(engine);
            out(app, "HP " + mode + " OOM after " + n + " routes" + where + d);
            NativeRegionPacks.releaseMemory();
            gc();
            out(app, "HP " + mode + " after release usedKB=" + kb(used()));
        }
        writeRows(app, rowsName, rows);
        out(app, "HP " + mode + " done routes=" + n);
    }

    @Test public void manyRoutesPlain() throws Exception { manyRoutes(false, "heap_rows_plain.json"); }

    @Test public void manyRoutesFloor() throws Exception { manyRoutes(true, "heap_rows_floor.json"); }

    /** What one parsed tile costs, section by section, and how large the sections are as text. */
    @Test public void tileSizes() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        DmTileEngine engine = NativeRegionPacks.stockport(app).engine;
        Method load = DmTileEngine.class.getDeclaredMethod("load", String.class);
        load.setAccessible(true);
        long sumN = 0, sumF = 0, sumP = 0, sumR = 0, sumE = 0, sumT = 0, sumI = 0;
        int count = 0;
        for (String k : engine.keys()) {
            engine.releaseMemory();
            gc();
            long base = used();
            Object tile = load.invoke(engine, k);
            gc();
            long dN = used() - base;
            String text = tileStats(tile);
            long b = used();
            Method m = tile.getClass().getDeclaredMethod("features");
            m.setAccessible(true);
            Object keepF = m.invoke(tile);
            gc();
            long dF = used() - b;
            b = used();
            m = tile.getClass().getDeclaredMethod("places");
            m.setAccessible(true);
            Object keepP = m.invoke(tile);
            gc();
            long dP = used() - b;
            b = used();
            m = tile.getClass().getDeclaredMethod("roadsideNodes");
            m.setAccessible(true);
            Object keepR = m.invoke(tile);
            gc();
            long dR = used() - b;
            b = used();
            m = tile.getClass().getDeclaredMethod("enforcement");
            m.setAccessible(true);
            Object keepE = m.invoke(tile);
            gc();
            long dE = used() - b;
            b = used();
            m = tile.getClass().getDeclaredMethod("roadTags", long.class);
            m.setAccessible(true);
            m.invoke(tile, 0L);
            gc();
            long dT = used() - b;
            b = used();
            m = tile.getClass().getDeclaredMethod("placeIndex");
            m.setAccessible(true);
            m.invoke(tile);
            gc();
            long dI = used() - b;
            out(app, "HP tile " + k + " [" + text + "] graphKB=" + kb(dN) + " featuresKB=" + kb(dF) + " placesKB=" + kb(dP)
                    + " roadsideKB=" + kb(dR) + " enforcementKB=" + kb(dE) + " roadTagsKB=" + kb(dT) + " placeIdxKB=" + kb(dI)
                    + " totalKB=" + kb(used() - base));
            sumN += dN; sumF += dF; sumP += dP; sumR += dR; sumE += dE; sumT += dT; sumI += dI;
            count++;
            if (keepF == null && keepP == null && keepR == null && keepE == null) Log.i(TAG, "unused");
        }
        engine.releaseMemory();
        gc();
        out(app, "HP tiles=" + count + " sumGraphKB=" + kb(sumN) + " sumFeaturesKB=" + kb(sumF) + " sumPlacesKB=" + kb(sumP)
                + " sumRoadsideKB=" + kb(sumR) + " sumEnforcementKB=" + kb(sumE) + " sumRoadTagsKB=" + kb(sumT)
                + " sumPlaceIdxKB=" + kb(sumI) + " endUsedKB=" + kb(used()));
    }

    /** One planned route and one real drive, repeated: does a normal trip grow the heap? */
    @Test public void repeatTrips() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        JSONArray pairs = pairs(ins);
        NativeRegionalRouter router = new NativeRegionalRouter(app);
        DmTileEngine engine = NativeRegionPacks.stockport(app).engine;
        JSONObject chosen = null;
        for (int i = 0; i < pairs.length() && chosen == null; i++) {
            JSONObject p = pairs.getJSONObject(i);
            if (!"pack".equals(p.getString("set")) || idNumber(p.getString("id")) >= 40) continue;
            try {
                TomTomApi.Route r = router.preview(point(p.getJSONArray("o")), point(p.getJSONArray("d")));
                if (r.lengthMetres >= 800 && r.lengthMetres <= 1800 && r.instructions.size() >= 3) chosen = p;
            } catch (Exception ignored) { }
        }
        org.junit.Assume.assumeTrue("no short pack pair", chosen != null);
        Method drive = DriveLabTest.class.getDeclaredMethod("drive", Instrumentation.class, String.class,
                TomTomApi.Route.class, boolean.class, boolean.class, boolean.class);
        drive.setAccessible(true);
        for (int trip = 1; trip <= 4; trip++) {
            long b0 = used();
            TomTomApi.Route r = router.preview(point(chosen.getJSONArray("o")), point(chosen.getJSONArray("d")));
            long afterPlan = used();
            gc();
            long planGc = used();
            String failure = "";
            try {
                drive.invoke(null, ins, "hp-trip-" + trip, r, false, false, false);
            } catch (Exception e) {
                failure = String.valueOf(e.getCause() == null ? e : e.getCause());
            }
            long afterDrive = used();
            gc();
            out(app, "HP trip " + trip + " m=" + r.lengthMetres + " s=" + r.timeSeconds + " beforeKB=" + kb(b0)
                    + " afterPlanKB=" + kb(afterPlan) + " afterPlanGcKB=" + kb(planGc) + " afterDriveKB=" + kb(afterDrive)
                    + " afterDriveGcKB=" + kb(used()) + " cache=" + mapSize(engine, "cache") + " kept=" + mapSize(engine, "kept")
                    + " keptAlive=" + keptAlive(engine) + " pssKB=" + Debug.getPss() + " failure=" + (failure.length() > 100 ? failure.substring(0, 100) : failure));
            ins.waitForIdleSync();
            NativeRegionPacks.releaseMemory();
            gc();
            out(app, "HP trip " + trip + " floorAfterReleaseKB=" + kb(used()));
            histogram(app, "trip" + trip);
        }
    }
}
