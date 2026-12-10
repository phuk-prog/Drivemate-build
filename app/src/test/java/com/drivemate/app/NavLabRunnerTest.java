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
        if (first != null) { // warm-up, not recorded
            try { engine.route(point(first.getJSONArray("o")), point(first.getJSONArray("d"))); } catch (Exception ignored) { }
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
        Files.write(Paths.get(outPath), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drivemate: " + ok + "/" + rows.length() + " routes");
    }

    private static GeoMath.Point point(JSONArray latLon) throws Exception {
        return new GeoMath.Point(latLon.getDouble(0), latLon.getDouble(1));
    }
}
