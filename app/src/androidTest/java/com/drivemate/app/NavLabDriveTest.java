package com.drivemate.app;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Navigation lab on the emulator. Two parts, both offline and through the app's real code:
 *  1. Every pair of the shared pairs file that lies in DriveMate's pack area is planned with the app's own
 *     router (NativeRegionalRouter), which gives what the driver gets: time, distance, the full instruction
 *     list, lane and speed-limit sections. Written in the same row shape the other engines use.
 *  2. A small sample of those routes is driven with scripted GPS fixes through the real guidance screen (the
 *     DriveLabTest machinery), recording turn prompts, reroutes, arrival and driver-facing problems.
 * Output: files/navlab/emulator.json in the app's external files directory.
 */
@RunWith(AndroidJUnit4.class)
public class NavLabDriveTest {
    private static final String TAG = "NavLab";
    private static final int DRIVES = 6;

    @Test
    public void routeAndDrivePairs() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext(), test = ins.getContext();
        JSONArray pairs = new JSONArray(new String(
                DmTileEngine.read(test.getAssets().open("navlab-pairs.json"), 8_000_000), StandardCharsets.UTF_8));
        NativeRegionalRouter router = new NativeRegionalRouter(app);
        HeapProbeTest.startMonitor(app, "navlab");

        JSONObject warm = null;
        for (int i = 0; i < pairs.length() && warm == null; i++) {
            if ("pack".equals(pairs.getJSONObject(i).getString("set"))) warm = pairs.getJSONObject(i);
        }
        if (warm != null) { // warm-up, not recorded
            try { router.preview(point(warm.getJSONArray("o")), point(warm.getJSONArray("d"))); } catch (Exception ignored) { }
        }

        JSONArray rows = new JSONArray();
        Map<String, TomTomApi.Route> routes = new LinkedHashMap<>();
        int ok = 0;
        for (int i = 0; i < pairs.length(); i++) {
            JSONObject p = pairs.getJSONObject(i);
            String set = p.getString("set");
            if (!"pack".equals(set) && !"drive".equals(set)) continue;
            JSONObject row = new JSONObject().put("id", p.getString("id")).put("set", set)
                    .put("band", p.getString("band")).put("crow_m", p.getInt("crow_m"));
            long t = SystemClock.elapsedRealtimeNanos();
            try {
                TomTomApi.Route r = router.preview(point(p.getJSONArray("o")), point(p.getJSONArray("d")));
                double ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
                if (r == null) throw new IllegalStateException("no route");
                row.put("ok", true).put("error", "").put("ms", Math.round(ms * 100) / 100.0)
                        .put("distance_m", r.lengthMetres).put("duration_s", r.timeSeconds);
                classify(r, row);
                JSONArray geometry = new JSONArray();
                for (GeoMath.Point q : r.points) {
                    geometry.put(new JSONArray().put(Math.round(q.lat * 1e6) / 1e6).put(Math.round(q.lon * 1e6) / 1e6));
                }
                row.put("geometry", geometry);
                // Keep only the few routes that will be driven: holding all 150 exhausted the emulator's 192 MB heap.
                if (routes.size() < DRIVES && r.lengthMetres >= 800 && r.lengthMetres <= 4500 && r.instructions.size() >= 3) {
                    routes.put(p.getString("id"), r);
                }
                ok++;
            } catch (Exception e) {
                double ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                row.put("ok", false).put("error", msg.length() > 120 ? msg.substring(0, 120) : msg)
                        .put("ms", Math.round(ms * 100) / 100.0);
            }
            rows.put(row);
            // work-around removed on this branch: the fix must hold the heap by itself
        }
        Log.i(TAG, "ROUTES " + ok + "/" + rows.length());

        JSONArray drives = new JSONArray();
        int done = 0;
        for (Map.Entry<String, TomTomApi.Route> entry : routes.entrySet()) {
            TomTomApi.Route r = entry.getValue();
            // Real-time driving: keep it to routes the drive loop can finish (7 minutes at 13 m/s).
            if (done >= DRIVES || r.lengthMetres < 800 || r.lengthMetres > 4500 || r.instructions.size() < 3) continue;
            drives.put(drive(ins, app, entry.getKey(), r));
            done++;
        }

        JSONObject out = new JSONObject().put("engine", "drivemate-app").put("version", "app 2.3.26, emulator, offline")
                .put("pairs", rows.length()).put("ok", ok).put("rows", rows).put("drives", drives);
        File dir = new File(app.getExternalFilesDir(null), "navlab");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("cannot create " + dir);
        try (FileOutputStream f = new FileOutputStream(new File(dir, "emulator.json"))) {
            f.write(out.toString().getBytes(StandardCharsets.UTF_8));
        }
        Log.i(TAG, "DONE routes " + ok + "/" + rows.length() + " drives " + drives.length());
    }

    /**
     * Wrong-turn recovery through the app's real router: NativeRegionalRouter.reroutePreview(fault position,
     * destination), the call the guidance screen makes after leaving the route. reroutePreview takes no heading,
     * so heading_used is false; with_heading_duration_s is the same query with the driver's heading as
     * travelBearing, for reference. The baseline is the plan from the fault's junction (no heading).
     * detour_pct = 100 * (new_duration_s / base_duration_s - 1), as in run_reroute.py. Needs the asset
     * navlab-faults.json (lab/navigation/faults.json copied into the test assets); skipped without it.
     * Output: files/navlab/reroute_drivemate-app.json.
     */
    @Test
    public void rerouteFromFaults() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext(), test = ins.getContext();
        JSONArray faults;
        try {
            faults = new JSONArray(new String(
                    DmTileEngine.read(test.getAssets().open("navlab-faults.json"), 8_000_000), StandardCharsets.UTF_8));
        } catch (java.io.IOException noFaults) {
            org.junit.Assume.assumeTrue("navlab-faults.json asset missing", false);
            return;
        }
        NativeRegionalRouter router = new NativeRegionalRouter(app);
        if (faults.length() > 0) { // warm-up, not recorded
            JSONObject f = faults.getJSONObject(0);
            try { router.reroutePreview(point(f.getJSONArray("position")), point(f.getJSONArray("dest"))); } catch (Exception ignored) { }
        }
        JSONArray rows = new JSONArray();
        int ok = 0;
        for (int i = 0; i < faults.length(); i++) {
            JSONObject f = faults.getJSONObject(i);
            GeoMath.Point dest = point(f.getJSONArray("dest"));
            JSONObject row = new JSONObject().put("id", f.getString("id")).put("pair", f.getString("pair"));
            try {
                TomTomApi.Route base = router.preview(point(f.getJSONArray("junction")), dest);
                if (base == null) throw new IllegalStateException("no route");
                row.put("base_distance_m", (double) base.lengthMetres).put("base_duration_s", (double) base.timeSeconds);
            } catch (Exception e) {
                row.put("base_error", describe(e));
            }
            long t = SystemClock.elapsedRealtimeNanos();
            try {
                TomTomApi.Route r = router.reroutePreview(point(f.getJSONArray("position")), dest);
                double ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
                if (r == null) throw new IllegalStateException("no route");
                row.put("ok", true).put("error", "").put("ms", Math.round(ms * 100) / 100.0)
                        .put("new_distance_m", (double) r.lengthMetres).put("new_duration_s", (double) r.timeSeconds);
                ok++;
            } catch (Exception e) {
                double ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
                row.put("ok", false).put("error", describe(e)).put("ms", Math.round(ms * 100) / 100.0);
            }
            try {
                TomTomApi.Route h = router.preview(point(f.getJSONArray("position")), dest, f.getDouble("heading"));
                if (h != null) row.put("with_heading_duration_s", (double) h.timeSeconds);
            } catch (Exception ignored) { }
            double base = row.optDouble("base_duration_s", Double.NaN), now = row.optDouble("new_duration_s", Double.NaN);
            row.put("detour_pct", base > 0 && !Double.isNaN(now)
                    ? (Object) (Math.round(100.0 * (now / base - 1.0) * 100) / 100.0) : JSONObject.NULL);
            row.put("heading_used", false);
            rows.put(row);
            // work-around removed on this branch: the fix must hold the heap by itself
        }
        JSONObject out = new JSONObject().put("engine", "drivemate-app").put("version", "app 2.3.26, emulator, offline")
                .put("faults", rows.length()).put("ok", ok).put("rows", rows);
        File dir = new File(app.getExternalFilesDir(null), "navlab");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("cannot create " + dir);
        try (FileOutputStream f = new FileOutputStream(new File(dir, "reroute_drivemate-app.json"))) {
            f.write(out.toString().getBytes(StandardCharsets.UTF_8));
        }
        Log.i(TAG, "REROUTES " + ok + "/" + rows.length());
    }

    /**
     * Planning many routes in one process fills the 192 MB heap with parsed map tiles (DmTileEngine caches them as
     * JSON trees) and ends in OutOfMemoryError. The app drops those caches on memory pressure through
     * NativeRegionPacks.releaseMemory(); do the same every few routes so the lab measures routing, not the cache.
     * A finding to look at in the app itself: the tile cache is not bounded for this many routes in one session.
     */
    private static void relieveMemory(int done) {
        if (done % 4 == 0) {
            NativeRegionPacks.releaseMemory();
            System.gc();
        }
    }

    private static String describe(Exception e) {
        String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
        return msg.length() > 120 ? msg.substring(0, 120) : msg;
    }

    /** Same counts as the other engines' adapters: turn kinds, and how much detail the instructions carry. */
    private static void classify(TomTomApi.Route r, JSONObject row) throws Exception {
        int steps = 0, left = 0, right = 0, straight = 0, uturn = 0, round = 0, ramps = 0, named = 0, exits = 0, text = 0;
        JSONObject kinds = new JSONObject();
        for (TomTomApi.Instruction i : r.instructions) {
            String m = i.maneuver == null ? "" : i.maneuver.toUpperCase(Locale.ROOT);
            kinds.put(m, kinds.optInt(m, 0) + 1);
            if (m.contains("DEPART") || m.contains("ARRIVE")) continue;
            steps++;
            if (notEmpty(i.street) || notEmpty(i.roadNumbers)) named++;
            if (notEmpty(i.message)) text++;
            if (m.contains("ROUNDABOUT") || "roundabout".equalsIgnoreCase(i.junctionType)) {
                round++;
                if (i.exitNumber > 0) exits++;
            } else if (m.contains("UTURN") || m.contains("U_TURN")) uturn++;
            else if (m.contains("MOTORWAY") || m.contains("EXIT") || m.contains("RAMP")) ramps++;
            else if (m.contains("LEFT")) left++;
            else if (m.contains("RIGHT")) right++;
            else straight++;
        }
        row.put("steps", steps).put("left", left).put("right", right).put("straight", straight).put("uturn", uturn)
                .put("roundabouts", round).put("ramps", ramps).put("named_steps", named).put("exit_numbers", exits)
                .put("lane_steps", r.laneSections.size()).put("text_steps", text)
                .put("speed_sections", r.speedSections.size()).put("maneuver_kinds", kinds);
    }

    private static boolean notEmpty(String s) { return s != null && !s.trim().isEmpty(); }

    private static JSONObject drive(Instrumentation ins, Context app, String id, TomTomApi.Route route) throws Exception {
        String name = "navlab-" + id;
        JSONObject out = new JSONObject().put("id", id).put("planned_s", route.timeSeconds)
                .put("planned_m", route.lengthMetres).put("instructions", route.instructions.size());
        String failure = "";
        try {
            Method m = DriveLabTest.class.getDeclaredMethod("drive", Instrumentation.class, String.class,
                    TomTomApi.Route.class, boolean.class, boolean.class, boolean.class);
            m.setAccessible(true);
            m.invoke(null, ins, name, route, false, false, false);
        } catch (InvocationTargetException e) { // the drive lab fails the test when it finds driver-facing problems
            Throwable c = e.getCause() == null ? e : e.getCause();
            failure = c.getClass().getSimpleName() + ": " + String.valueOf(c.getMessage());
        } catch (Exception e) {
            failure = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        out.put("drive_lab_failure", failure.length() > 300 ? failure.substring(0, 300) : failure);
        File results = new File(app.getExternalFilesDir(null), "drive-lab/" + name + "/results.json");
        if (results.isFile()) {
            JSONObject all = new JSONObject(new String(DmTileEngine.read(new FileInputStream(results), 30_000_000),
                    StandardCharsets.UTF_8));
            JSONObject summary = all.getJSONObject("summary");
            JSONArray timeline = all.getJSONArray("timeline");
            int prompts = 0;
            String last = "";
            boolean rerouted = false;
            long worstHandled = 0, worstIdle = 0;
            String firstEta = "", lastEta = "";
            for (int s = 0; s < timeline.length(); s++) {
                JSONObject t = timeline.getJSONObject(s);
                String now = t.optString("title") + "|" + t.optString("instruction");
                if (t.optBoolean("active") && !now.equals("|") && !now.equals(last)) { prompts++; last = now; }
                rerouted |= t.optBoolean("rerouted");
                worstHandled = Math.max(worstHandled, t.optLong("handledMs"));
                worstIdle = Math.max(worstIdle, t.optLong("idleMs"));
                String eta = t.optString("eta");
                if (!eta.isEmpty()) { if (firstEta.isEmpty()) firstEta = eta; lastEta = eta; }
            }
            out.put("simulated_s", timeline.length()).put("prompt_changes", prompts).put("rerouted", rerouted)
                    .put("first_eta", firstEta).put("last_eta", lastEta).put("worst_handled_ms", worstHandled)
                    .put("worst_idle_ms", worstIdle).put("problems", summary.getJSONArray("problems"));
        }
        return out;
    }

    private static GeoMath.Point point(JSONArray latLon) throws Exception {
        return new GeoMath.Point(latLon.getDouble(0), latLon.getDouble(1));
    }
}
