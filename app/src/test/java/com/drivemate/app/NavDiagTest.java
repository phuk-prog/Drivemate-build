package com.drivemate.app;

import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** TEMPORARY diagnostics for the connectivity failures (writes diag.txt next to NAVLAB_OUT). */
public class NavDiagTest {
    static DmTileEngine engine;
    static StringBuilder out = new StringBuilder();

    @Test
    public void diag() throws Exception {
        String packPath = System.getenv("NAVLAB_PACK"), outPath = System.getenv("NAVLAB_OUT"), cases = System.getenv("NAVDIAG_CASES");
        assumeTrue(packPath != null && outPath != null && cases != null && !cases.isEmpty());
        File dir = new File(packPath);
        byte[] raw = DmTileEngine.read(new FileInputStream(new File(dir, "manifest.json")), 2_000_000);
        String hash = new String(DmTileEngine.read(new FileInputStream(new File(dir, "manifest.sha256")), 128), StandardCharsets.UTF_8).trim();
        engine = new DmTileEngine(raw, hash, name -> new FileInputStream(new File(dir, name + ".bin")));
        engine.retainJourney(engine.keys());
        JSONArray cs = new JSONArray(new String(Files.readAllBytes(new File(cases).toPath()), StandardCharsets.UTF_8));
        for (int i = 0; i < cs.length(); i++) {
            JSONObject c = cs.getJSONObject(i);
            try { if (c.optBoolean("tags")) tags(c); else one(c); } catch (Throwable t) { out.append("ERR ").append(c.optString("id")).append(' ').append(t).append('\n'); }
        }
        File outDir = new File(outPath).getAbsoluteFile().getParentFile();
        Files.write(new File(outDir, "diag.txt").toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drivemate: diag written");
    }

    static GeoMath.Point pt(JSONArray a) throws Exception { return new GeoMath.Point(a.getDouble(0), a.getDouble(1)); }

    static Set<Long> reach(Object start, Map<Long, Object> index) throws Exception { return null; }

    void one(JSONObject c) throws Exception {
        String id = c.getString("id");
        GeoMath.Point o = pt(c.getJSONArray("o")), d = pt(c.getJSONArray("d"));
        double bearing = c.has("bearing") ? c.getDouble("bearing") : Double.NaN;
        Class<?> ec = DmTileEngine.class;
        Method nc = ec.getDeclaredMethod("nearestCandidates", GeoMath.Point.class, Set.class, boolean.class, double.class, int.class, RoutePreferences.class);
        nc.setAccessible(true);
        Method load = ec.getDeclaredMethod("load", String.class); load.setAccessible(true);
        Method sr = null;
        for (Method m : ec.getDeclaredMethods()) if (m.getName().equals("searchRoute")) { sr = m; sr.setAccessible(true); }
        List<?> starts = (List<?>) nc.invoke(engine, o, null, true, bearing, 1000, RoutePreferences.NONE);
        List<?> startsNoHead = (List<?>) nc.invoke(engine, o, null, true, Double.NaN, 1000, RoutePreferences.NONE);
        List<?> ends = (List<?>) nc.invoke(engine, d, null, false, Double.NaN, 1000, RoutePreferences.NONE);
        out.append("=== ").append(id).append(" bearing=").append(bearing).append(" starts(head)=").append(starts.size())
                .append(" starts(nohead)=").append(startsNoHead.size()).append(" ends=").append(ends.size()).append('\n');
        // reach sets (directed edges, ignoring turn rules and heading)
        Map<Long, Integer> endIdx = new HashMap<>();
        for (int j = 0; j < ends.size(); j++) endIdx.put(node(ends.get(j)).id, j);
        for (int pass = 0; pass < 2; pass++) {
            List<?> list = pass == 0 ? starts : startsNoHead;
            out.append(pass == 0 ? "-- starts with heading\n" : "-- starts without heading\n");
            for (int i = 0; i < Math.min(list.size(), 40); i++) {
                DmTileEngine.Node n = node(list.get(i));
                Set<Long> seen = new HashSet<>(); ArrayDeque<DmTileEngine.Node> q = new ArrayDeque<>();
                seen.add(n.id); q.add(n);
                while (!q.isEmpty() && seen.size() < 400000) {
                    DmTileEngine.Node x = q.poll(); x.parse();
                    for (int k = 0; k < x.eDst.length; k++) {
                        if (seen.contains(x.eDst[k])) continue;
                        DmTileEngine.Node y = ((DmTileEngine.Tile) load.invoke(engine, x.eCell[k])).nodes.get(x.eDst[k]);
                        if (y == null) continue; seen.add(y.id); q.add(y);
                    }
                }
                List<Integer> hit = new ArrayList<>();
                for (Map.Entry<Long, Integer> e : endIdx.entrySet()) if (seen.contains(e.getKey())) hit.add(e.getValue());
                Collections.sort(hit);
                n.parse();
                int fwd = 0;
                for (int k = 0; k < n.eDst.length; k++) {
                    DmTileEngine.Node y = ((DmTileEngine.Tile) load.invoke(engine, n.eCell[k])).nodes.get(n.eDst[k]);
                    if (y != null && StartSnap.allowsDeparture(bearing, GeoMath.bearingDegrees(n.point, y.point))) fwd++;
                }
                String sr1 = "";
                if (i < 12 && pass == 0) {
                    StringBuilder sb = new StringBuilder(" rules-search:");
                    for (int j = 0; j < Math.min(ends.size(), 8); j++) {
                        try { sr.invoke(engine, n, node(ends.get(j)), null, null, android.os.SystemClock.elapsedRealtime(), bearing, RoutePreferences.NONE); sb.append(" e").append(j).append("=ok"); }
                        catch (java.lang.reflect.InvocationTargetException ex) { sb.append(" e").append(j).append("=").append(ex.getCause() instanceof DmTileEngine.CoverageException ? "fail" : ex.getCause().toString()); }
                    }
                    sr1 = sb.toString();
                }
                out.append(String.format(Locale.ROOT, "s%d id=%d dist=%.0f exits=%d headingExits=%d reach=%d endsReached=%s%s%n", i, n.id,
                        GeoMath.distance(o, n.point), n.eDst.length, fwd, seen.size(), hit.size() > 12 ? hit.subList(0, 12) + "..." : hit.toString(), sr1));
            }
        }
        for (int j = 0; j < Math.min(ends.size(), 12); j++) {
            DmTileEngine.Node n = node(ends.get(j)); n.parse();
            out.append(String.format(Locale.ROOT, "e%d id=%d dist=%.0f outExits=%d%n", j, n.id, GeoMath.distance(d, n.point), n.eDst.length));
        }
    }


    void tags(JSONObject c) throws Exception {
        String id = c.getString("id");
        GeoMath.Point o = pt(c.getJSONArray("o")), d = pt(c.getJSONArray("d"));
        Method load = DmTileEngine.class.getDeclaredMethod("load", String.class); load.setAccessible(true);
        Method nc = DmTileEngine.class.getDeclaredMethod("nearestCandidates", GeoMath.Point.class, Set.class, boolean.class, double.class, int.class, RoutePreferences.class);
        nc.setAccessible(true);
        DmTileEngine.Route r = engine.route(o, d);
        out.append("=== TAGS ").append(id).append(" metres=").append(r.metres).append(" nodes=").append(r.nodeIds.size()).append('\n');
        long prevWay = -1; double run = 0;
        for (int i = 0; i < r.ways.size(); i++) {
            long w = r.ways.get(i);
            GeoMath.Point a = r.points.get(i), b = r.points.get(i + 1);
            if (w != prevWay) {
                if (prevWay != -1) out.append(String.format(Locale.ROOT, "   len=%.0f%n", run));
                DmTileEngine.Tile t = (DmTileEngine.Tile) load.invoke(engine, DmTileEngine.key(a.lat, a.lon));
                JSONObject tg = null; try { tg = t.roadTags(w); } catch (Exception e) { }
                out.append("way ").append(w).append(' ').append(tg == null ? "?" : tg.toString()).append(String.format(Locale.ROOT, " at %.5f,%.5f", a.lat, a.lon));
                prevWay = w; run = 0;
            }
            run += GeoMath.distance(a, b);
        }
        out.append(String.format(Locale.ROOT, "   len=%.0f%n", run));
        for (int pass = 0; pass < 2; pass++) {
            List<?> l = (List<?>) nc.invoke(engine, pass == 0 ? o : d, null, pass == 0, Double.NaN, 16, RoutePreferences.NONE);
            out.append(pass == 0 ? "-- start cands\n" : "-- end cands\n");
            for (int i = 0; i < l.size(); i++) {
                DmTileEngine.Node n = node(l.get(i)); n.parse();
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < n.eWay.length; k++) {
                    JSONObject tg = null; try { tg = ((DmTileEngine.Tile) load.invoke(engine, n.eCell[k])).roadTags(n.eWay[k]); } catch (Exception e) { }
                    sb.append(' ').append(n.eWay[k]).append(tg == null ? "?" : tg.optString("highway") + "/" + tg.optString("access") + "/" + tg.optString("oneway") + "/" + tg.optString("service"));
                }
                out.append(String.format(Locale.ROOT, "c%d id=%d dist=%.0f ways:%s%n", i, n.id, GeoMath.distance(pass == 0 ? o : d, n.point), sb));
            }
        }
    }

    static DmTileEngine.Node node(Object o) { return (DmTileEngine.Node) o; }
}
