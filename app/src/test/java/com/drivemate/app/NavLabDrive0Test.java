package com.drivemate.app;

import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Navigation lab, drive0: one short simulated drive, the same for every engine (lab/navigation/drive0).
 *
 * <p>{@link #routeAndTime} plans the scenario pair with the raw DmTileEngine over the real pack, 50 times after a
 * warm-up, and writes the route. Python (sim.py) then drives that route with a virtual car under seven GPS
 * conditions and writes the fixes. {@link #replayFixes} feeds those fixes to DriveMate's own position tracking, the
 * same classes and call order as GoldenDriveReplayTest and the guidance worker (NavigationMatch, ReroutePolicy,
 * WeakFixHold), and writes what each fix produced. Both tests are skipped unless their environment variables are
 * set, so they never run in a normal unit-test pass.
 *
 * <p>Env: NAVLAB_DRIVE0 (scenario.json), NAVLAB_PACK (pack directory), NAVLAB_OUT (output directory),
 * NAVLAB_DRIVE0_FIXES (fixes json from sim.py, replay only).
 */
public class NavLabDrive0Test {
    private static final int RUNS = 50, WARMUP = 5;

    private static DmTileEngine open(String packPath) throws Exception {
        File dir = new File(packPath);
        byte[] raw = DmTileEngine.read(new FileInputStream(new File(dir, "manifest.json")), 2_000_000);
        String hash = new String(DmTileEngine.read(new FileInputStream(new File(dir, "manifest.sha256")), 128),
                StandardCharsets.UTF_8).trim();
        DmTileEngine engine = new DmTileEngine(raw, hash, name -> new FileInputStream(new File(dir, name + ".bin")));
        engine.retainJourney(engine.keys());
        return engine;
    }

    private static JSONObject readJson(String path) throws Exception {
        return new JSONObject(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
    }

    private static GeoMath.Point point(JSONArray latLon) throws Exception {
        return new GeoMath.Point(latLon.getDouble(0), latLon.getDouble(1));
    }

    private static double round(double v, int digits) {
        if (!Double.isFinite(v)) return -1;
        double k = Math.pow(10, digits);
        return Math.round(v * k) / k;
    }

    @Test
    public void routeAndTime() throws Exception {
        String scenarioPath = System.getenv("NAVLAB_DRIVE0"), packPath = System.getenv("NAVLAB_PACK"),
                outDir = System.getenv("NAVLAB_OUT");
        assumeTrue(scenarioPath != null && packPath != null && outDir != null);
        JSONObject pair = readJson(scenarioPath).getJSONObject("pair");
        GeoMath.Point o = point(pair.getJSONArray("o")), d = point(pair.getJSONArray("d"));
        DmTileEngine engine = open(packPath);
        // Cold: the first plan after the tiles are in memory. Then a warm-up and the timed runs, default
        // RoutePreferences (the two-argument route() is the fastest route the app plans by default).
        long t0 = System.nanoTime();
        DmTileEngine.Route first = engine.route(o, d);
        double coldMs = (System.nanoTime() - t0) / 1e6;
        for (int i = 0; i < WARMUP; i++) engine.route(o, d);
        JSONArray runs = new JSONArray();
        DmTileEngine.Route r = first;
        for (int i = 0; i < RUNS; i++) {
            long t = System.nanoTime();
            r = engine.route(o, d);
            runs.put(round((System.nanoTime() - t) / 1e6, 3));
        }
        JSONArray geometry = new JSONArray();
        for (GeoMath.Point q : r.points) geometry.put(new JSONArray().put(round(q.lat, 6)).put(round(q.lon, 6)));
        JSONObject out = new JSONObject().put("engine", "drivemate").put("version", "app offline engine, JVM test")
                .put("objective", "DmTileEngine.route(start, end): default RoutePreferences (fastest), in process")
                .put("pair", pair.getString("id")).put("distance_m", r.metres).put("duration_s", r.seconds)
                .put("cold_ms", round(coldMs, 3)).put("runs_ms", runs).put("route_geometry", geometry);
        Files.write(Paths.get(outDir, "drive0_drivemate_route.json"), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drive0 drivemate route: " + Math.round(r.metres) + " m, " + Math.round(r.seconds)
                + " s, " + r.points.size() + " points");
    }

    @Test
    public void replayFixes() throws Exception {
        String routePath = System.getenv("NAVLAB_DRIVE0_ROUTE"), fixesPath = System.getenv("NAVLAB_DRIVE0_FIXES"),
                outDir = System.getenv("NAVLAB_OUT");
        assumeTrue(routePath != null && fixesPath != null && outDir != null);
        JSONArray g = readJson(routePath).getJSONArray("route_geometry");
        List<GeoMath.Point> route = new ArrayList<>();
        for (int i = 0; i < g.length(); i++) route.add(point(g.getJSONArray(i)));
        JSONObject drives = readJson(fixesPath);
        JSONObject out = new JSONObject();
        for (Iterator<String> it = drives.keys(); it.hasNext(); ) {
            String cond = it.next();
            out.put(cond, replay(route, drives.getJSONObject(cond).getJSONArray("fixes")));
        }
        Files.write(Paths.get(outDir, "drive0_drivemate_tracks.json"), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drive0 drivemate replay written");
    }

    /** One record per delivered fix, in the order of GoldenDriveReplayTest.replay. */
    static JSONArray replay(List<GeoMath.Point> route, JSONArray fixes) throws Exception {
        NavigationMatch matcher = new NavigationMatch(route);
        WeakFixHold hold = new WeakFixHold();
        JSONArray rows = new JSONArray();
        boolean guidanceConfirmed = false, onceOnRoute = false;
        long uncertainSince = -1, offSince = -1, lastRequest = -1;
        for (int k = 0; k < fixes.length(); k++) {
            JSONObject f = fixes.getJSONObject(k);
            if (!f.getBoolean("delivered")) continue;
            long t = (f.getLong("t") + 1) * 1000L; // 1 s, 2 s, ...: ReroutePolicy treats 0 as "never"
            GeoMath.Point gps = new GeoMath.Point(f.getDouble("lat"), f.getDouble("lon"));
            float accuracy = (float) f.getDouble("accuracy"), speed = (float) f.getDouble("speed");
            double bearing = f.getDouble("bearing");
            NavigationMatch.State st = matcher.match(gps, accuracy, speed, bearing, t);
            boolean held = false;
            if (st.confident) {
                guidanceConfirmed = true;
                onceOnRoute = true;
                hold.reset();
            } else {
                held = hold.hold(guidanceConfirmed, false, true, true, speed, st.reason, st.progress.offRouteMetres, t);
            }
            if (st.confident || st.reason == NavigationMatch.Reason.POOR_ACCURACY) uncertainSince = -1;
            else if (uncertainSince < 0) uncertainSince = t;
            boolean off = ReroutePolicy.offRoute(st.progress.offRouteMetres, accuracy);
            boolean lost = ReroutePolicy.lostMatch(uncertainSince, t, speed, accuracy, onceOnRoute);
            if (off || lost) {
                if (offSince < 0) offSince = t;
            } else offSince = -1;
            // A re-route request is made when the policy confirms, at most once per attempt gap.
            boolean request = ReroutePolicy.confirmed(offSince, t, speed, false)
                    && (lastRequest < 0 || t - lastRequest >= ReroutePolicy.MIN_ATTEMPT_GAP_MS);
            if (request) lastRequest = t;
            GeoMath.Point at = GeoMath.pointAtDistance(route, st.progress.alongMetres);
            boolean answered = st.confident || held;
            rows.put(new JSONObject().put("i", f.getInt("i")).put("answered", answered)
                    .put("confident", st.confident).put("held", held).put("reason", st.reason.name())
                    .put("reacquired", st.reacquired)
                    .put("along_m", round(st.progress.alongMetres, 1))
                    .put("off_m", round(st.progress.offRouteMetres, 1)).put("off_route", off).put("lost_match", lost)
                    .put("reroute_request", request)
                    .put("lat", round(at.lat, 7)).put("lon", round(at.lon, 7)));
        }
        return rows;
    }
}
