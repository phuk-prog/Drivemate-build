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

/** TEMPORARY: edge-by-edge legality audit of two routes (writes legal.txt next to NAVLAB_OUT). */
public class NavLegalDiagTest {
    @Test
    public void audit() throws Exception {
        try { run(); } catch (Throwable t) {
            java.io.StringWriter w = new java.io.StringWriter(); t.printStackTrace(new java.io.PrintWriter(w));
            File od = new File(System.getenv("NAVLAB_OUT")).getAbsoluteFile().getParentFile();
            Files.write(new File(od, "legal.txt").toPath(), w.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
    void run() throws Exception {
        String packPath = System.getenv("NAVLAB_PACK"), outPath = System.getenv("NAVLAB_OUT"), pairs = System.getenv("NAVLAB_PAIRS");
        assumeTrue(packPath != null && outPath != null && pairs != null && System.getenv("NAVLEGAL") != null);
        File dir = new File(packPath);
        byte[] raw = DmTileEngine.read(new FileInputStream(new File(dir, "manifest.json")), 2_000_000);
        String hash = new String(DmTileEngine.read(new FileInputStream(new File(dir, "manifest.sha256")), 128), StandardCharsets.UTF_8).trim();
        DmTileEngine engine = new DmTileEngine(raw, hash, name -> new FileInputStream(new File(dir, name + ".bin")));
        engine.retainJourney(engine.keys());
        Method load = DmTileEngine.class.getDeclaredMethod("load", String.class); load.setAccessible(true);
        Method legal = DmTileEngine.class.getDeclaredMethod("legalChoices", DmTileEngine.Route.class); legal.setAccessible(true);
        JSONArray all = new JSONArray(new String(Files.readAllBytes(new File(pairs).toPath()), StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (String id : new String[]{"pack-short-19", "pack-long-21"}) {
            JSONObject p = null;
            for (int i = 0; i < all.length(); i++) if (all.getJSONObject(i).getString("id").equals(id)) p = all.getJSONObject(i);
            DmTileEngine.Route r = engine.route(new GeoMath.Point(p.getJSONArray("o").getDouble(0), p.getJSONArray("o").getDouble(1)),
                    new GeoMath.Point(p.getJSONArray("d").getDouble(0), p.getJSONArray("d").getDouble(1)));
            int n = r.edgeIds.size(), noReverse = 0, oneWayTagged = 0, badOneWay = 0, restrictedNodes = 0, deadEndNodes = 0, uturns = 0, minOut = 99;
            for (int i = 0; i < n; i++) {
                GeoMath.Point a = r.points.get(i);
                DmTileEngine.Tile t = (DmTileEngine.Tile) load.invoke(engine, DmTileEngine.key(a.lat, a.lon));
                DmTileEngine.Node from = t.nodes.get(r.nodeIds.get(i)); from.parse();
                GeoMath.Point b = r.points.get(i + 1);
                DmTileEngine.Tile t2 = (DmTileEngine.Tile) load.invoke(engine, DmTileEngine.key(b.lat, b.lon));
                DmTileEngine.Node to = t2.nodes.get(r.nodeIds.get(i + 1)); to.parse();
                boolean rev = false;
                for (long d : to.eDst) if (d == from.id) rev = true;
                JSONObject tg = t.roadTags(r.ways.get(i)); if (tg == null) tg = t2.roadTags(r.ways.get(i));
                String ow = tg == null ? "?" : tg.optString("oneway"), hw = tg == null ? "?" : tg.optString("highway"), junc = tg == null ? "" : tg.optString("junction");
                boolean impliedOne = ow.equals("yes") || ow.equals("true") || ow.equals("1") || hw.equals("motorway") || junc.equals("roundabout") || junc.equals("circular") || hw.equals("motorway_link");
                if (!rev) { noReverse++; if (!impliedOne) { badOneWay++; out.append("  one-way edge on untagged way ").append(r.ways.get(i)).append(' ').append(hw).append(" at ").append(a.lat).append(',').append(a.lon).append('\n'); } }
                if (impliedOne) oneWayTagged++;
                if (ow.equals("-1") || ow.equals("reverse")) out.append("  oneway=-1 way ").append(r.ways.get(i)).append('\n');
                if (i > 0 && r.nodeIds.get(i - 1).equals(r.nodeIds.get(i + 1))) uturns++;
                if (from.nRules.length > 0) restrictedNodes++;
                if (from.eDst.length <= 1 && i > 0) deadEndNodes++;
            }
            int[] choices = (int[]) legal.invoke(engine, r); // throws "Route turn no longer permitted" if any turn is not allowed
            out.append(id).append(" metres=").append(r.metres).append(" edges=").append(n).append(" oneWayEdges(no reverse in graph)=").append(noReverse)
               .append(" ofWhichUntaggedOneWay=").append(badOneWay).append(" edgesOnOnewayOrMotorwayWays=").append(oneWayTagged)
               .append(" nodesWithTurnRules=").append(restrictedNodes).append(" deadEndNodesUsed=").append(deadEndNodes).append(" uturns=").append(uturns)
               .append(" legalChoicesRevalidation=OK(").append(choices.length).append(" junctions)\n");
        }
        File outDir = new File(outPath).getAbsoluteFile().getParentFile();
        Files.write(new File(outDir, "legal.txt").toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("drivemate: legal written");
    }
}
