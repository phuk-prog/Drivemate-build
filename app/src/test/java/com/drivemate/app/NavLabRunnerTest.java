package com.drivemate.app;

import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Navigation lab: routes the shared start/end pairs with DriveMate's own offline engine over the real Stockport
 * pack and writes the same result shape the other engines use. Skipped unless NAVLAB_PAIRS, NAVLAB_PACK and
 * NAVLAB_OUT are set, so it never runs in a normal unit-test pass.
 */
public class NavLabRunnerTest {
    @Test
    public void routeSharedPairs() throws Exception {
        String pairsPath = System.getenv("NAVLAB_PAIRS");
        String packPath = System.getenv("NAVLAB_PACK");
        String outPath = System.getenv("NAVLAB_OUT");
        assumeTrue(pairsPath != null && packPath != null && outPath != null);
        File dir = new File(packPath);
        byte[] raw = DmTileEngine.read(new FileInputStream(new File(dir, "manifest.json")), 2_000_000);
        String hash = new String(DmTileEngine.read(new FileInputStream(new File(dir, "manifest.sha256")), 128),
                StandardCharsets.UTF_8).trim();
        DmTileEngine engine = new DmTileEngine(raw, hash, name -> new FileInputStream(new File(dir, name + ".bin")));
        engine.retainJourney(engine.keys());
        JSONArray pairs = new JSONArray(new String(Files.readAllBytes(Paths.get(pairsPath)), StandardCharsets.UTF_8));

        JSONObject first = null;
        for (int i = 0; i < pairs.length() && first == null; i++) {
            if ("pack".equals(pairs.getJSONObject(i).getString("set"))) first = pairs.getJSONObject(i);
        }
        // Warm-up, not one of the rows. Its time is the first route after the pack is opened ("cold" for the
        // standard's report; the JVM and file cache are not cold, so this is not a phone cold-start figure).
        double coldMs = -1;
        if (first != null) {
            long t0 = System.nanoTime();
            try { engine.route(point(first.getJSONArray("o")), point(first.getJSONArray("d"))); } catch (Exception ignored) { }
            coldMs = (System.nanoTime() - t0) / 1e6;
        }

        JSONArray rows = new JSONArray();
        int ok = 0;
        for (int i = 0; i < pairs.length(); i++) {
            JSONObject p = pairs.getJSONObject(i);
            String set = p.getString("set");
            if (!"pack".equals(set) && !"drive".equals(set)) continue; // the pack covers only a small part of Stockport
            JSONObject row = new JSONObject().put("id", p.getString("id")).put("set", p.getString("set"))
                    .put("band", p.getString("band")).put("crow_m", p.getInt("crow_m"));
            long t = System.nanoTime();
            try {
                DmTileEngine.Route r = engine.route(point(p.getJSONArray("o")), point(p.getJSONArray("d")));
                double ms = (System.nanoTime() - t) / 1e6;
                JSONArray geometry = new JSONArray();
                for (GeoMath.Point q : r.points) {
                    geometry.put(new JSONArray().put(Math.round(q.lat * 1e6) / 1e6).put(Math.round(q.lon * 1e6) / 1e6));
                }
                row.put("ok", true).put("error", "").put("ms", Math.round(ms * 100) / 100.0)
                        .put("distance_m", r.metres).put("duration_s", r.seconds).put("geometry", geometry);
                ok++;
            } catch (Exception e) {
                double ms = (System.nanoTime() - t) / 1e6;
                String msg = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
                row.put("ok", false).put("error", msg.length() > 120 ? msg.substring(0, 120) : msg)
                        .put("ms", Math.round(ms * 100) / 100.0);
            }
            rows.put(row);
        }
        JSONObject out = new JSONObject().put("engine", "drivemate").put("version", "app 2.3.26 offline engine")
                .put("pairs", rows.length()).put("ok", ok).put("rows", rows);
        if (coldMs >= 0) out.put("cold_ms", Math.round(coldMs * 100) / 100.0);
        Files.write(Paths.get(outPath), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drivemate: " + ok + "/" + rows.length() + " routes");
    }

    /**
     * Wrong-turn recovery: for every fault of lab/navigation/faults.json route from the fault position (with the
     * driver's heading as travelBearing) to the destination, and from the fault's junction (no heading) as the
     * baseline. Same row shape as run_reroute.py; detour_pct = 100 * (new_duration_s / base_duration_s - 1).
     * Skipped unless NAVLAB_FAULTS, NAVLAB_PACK and NAVLAB_OUT are set; writes reroute_drivemate.json next to
     * the NAVLAB_OUT file.
     */
    @Test
    public void rerouteFromFaults() throws Exception {
        String faultsPath = System.getenv("NAVLAB_FAULTS");
        String packPath = System.getenv("NAVLAB_PACK");
        String outPath = System.getenv("NAVLAB_OUT");
        assumeTrue(faultsPath != null && !faultsPath.isEmpty() && packPath != null && outPath != null);
        File dir = new File(packPath);
        byte[] raw = DmTileEngine.read(new FileInputStream(new File(dir, "manifest.json")), 2_000_000);
        String hash = new String(DmTileEngine.read(new FileInputStream(new File(dir, "manifest.sha256")), 128),
                StandardCharsets.UTF_8).trim();
        DmTileEngine engine = new DmTileEngine(raw, hash, name -> new FileInputStream(new File(dir, name + ".bin")));
        engine.retainJourney(engine.keys());
        JSONArray faults = new JSONArray(new String(Files.readAllBytes(Paths.get(faultsPath)), StandardCharsets.UTF_8));
        if (faults.length() > 0) { // warm-up, not recorded
            JSONObject f = faults.getJSONObject(0);
            try {
                engine.route(point(f.getJSONArray("position")), point(f.getJSONArray("dest")), null,
                        f.getDouble("heading"), null);
            } catch (Exception ignored) { }
        }
        JSONArray rows = new JSONArray();
        int ok = 0;
        for (int i = 0; i < faults.length(); i++) {
            JSONObject f = faults.getJSONObject(i);
            GeoMath.Point dest = point(f.getJSONArray("dest"));
            JSONObject row = new JSONObject().put("id", f.getString("id")).put("pair", f.getString("pair"));
            try {
                DmTileEngine.Route base = engine.route(point(f.getJSONArray("junction")), dest);
                row.put("base_distance_m", Math.round(base.metres * 10) / 10.0)
                        .put("base_duration_s", Math.round(base.seconds * 10) / 10.0);
            } catch (Exception e) {
                row.put("base_error", describe(e));
            }
            long t = System.nanoTime();
            try {
                DmTileEngine.Route r = engine.route(point(f.getJSONArray("position")), dest, null,
                        f.getDouble("heading"), null);
                double ms = (System.nanoTime() - t) / 1e6;
                row.put("ok", true).put("error", "").put("ms", Math.round(ms * 100) / 100.0)
                        .put("new_distance_m", Math.round(r.metres * 10) / 10.0)
                        .put("new_duration_s", Math.round(r.seconds * 10) / 10.0);
                ok++;
            } catch (Exception e) {
                double ms = (System.nanoTime() - t) / 1e6;
                row.put("ok", false).put("error", describe(e)).put("ms", Math.round(ms * 100) / 100.0);
            }
            row.put("detour_pct", detourPct(row)).put("heading_used", true);
            rows.put(row);
        }
        JSONObject out = new JSONObject().put("engine", "drivemate").put("version", "app 2.3.26 offline engine")
                .put("faults", rows.length()).put("ok", ok).put("rows", rows);
        File outDir = new File(outPath).getAbsoluteFile().getParentFile();
        Files.write(new File(outDir, "reroute_drivemate.json").toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drivemate reroute: " + ok + "/" + rows.length() + " routes");
    }

    private static Object detourPct(JSONObject row) {
        double base = row.optDouble("base_duration_s", Double.NaN), now = row.optDouble("new_duration_s", Double.NaN);
        if (!(base > 0) || Double.isNaN(now)) return JSONObject.NULL;
        return Math.round(100.0 * (now / base - 1.0) * 100) / 100.0;
    }

    private static String describe(Exception e) {
        String msg = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
        return msg.length() > 120 ? msg.substring(0, 120) : msg;
    }

    private static GeoMath.Point point(JSONArray latLon) throws Exception {
        return new GeoMath.Point(latLon.getDouble(0), latLon.getDouble(1));
    }
}
