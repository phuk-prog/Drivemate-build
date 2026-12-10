package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Difficult-junction library (quality-lab B04). Each fixture in src/test/resources/junctions is a real
 * OpenStreetMap junction (geometry source, licence and data date inside) routed through the app's own
 * {@link NativeManeuvers}; the spoken sequence must equal the fixture's expected list. Rebuild a fixture with
 * tools/build_junction_fixture.py. Expectations are data-derived until the owner has driven the junction.
 */
public class JunctionLibraryTest {
    static JSONObject read(String name) throws Exception {
        try (InputStream in = JunctionLibraryTest.class.getResourceAsStream("/junctions/" + name + ".json")) {
            assertNotNull("missing fixture " + name, in);
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new JSONObject(new String(b.toByteArray(), "UTF-8"));
        }
    }

    static List<TomTomApi.Instruction> run(JSONObject f) throws Exception {
        List<GeoMath.Point> pts = new ArrayList<>();
        JSONArray p = f.getJSONArray("points");
        for (int i = 0; i < p.length(); i++) pts.add(new GeoMath.Point(p.getJSONArray(i).getDouble(0), p.getJSONArray(i).getDouble(1)));
        List<Long> ways = new ArrayList<>();
        JSONArray w = f.getJSONArray("ways");
        for (int i = 0; i < w.length(); i++) ways.add(w.getLong(i));
        Map<Long, JSONObject> tags = new HashMap<>();
        JSONObject t = f.getJSONObject("tags");
        for (Iterator<String> k = t.keys(); k.hasNext();) { String s = k.next(); tags.put(Long.parseLong(s), t.getJSONObject(s)); }
        JSONArray c = f.getJSONArray("choices");
        int[] choices = new int[c.length()];
        for (int i = 0; i < choices.length; i++) choices[i] = c.getInt(i);
        JSONArray d = f.getJSONArray("details");
        JunctionDetail[] details = new JunctionDetail[d.length()];
        for (int i = 0; i < details.length; i++) {
            if (d.isNull(i)) continue;
            JSONArray r = d.getJSONArray(i);
            details[i] = new JunctionDetail(r.getInt(0), r.getBoolean(1), r.getBoolean(2), r.getBoolean(3), r.getBoolean(4), r.getBoolean(5), r.getInt(6));
        }
        return NativeManeuvers.steps(pts, ways, tags, choices, details);
    }

    @Test public void everyScenarioSpeaksItsExpectedSequence() throws Exception {
        JSONArray index = new JSONArray(new String(readBytes("/junctions/index.json"), "UTF-8"));
        assertTrue(index.length() >= 6);
        for (int s = 0; s < index.length(); s++) {
            JSONObject f = read(index.getString(s));
            JSONArray expected = f.getJSONArray("expected");
            List<TomTomApi.Instruction> got = run(f);
            assertEquals(f.getString("id") + ": number of instructions " + got, expected.length(), got.size());
            for (int i = 0; i < got.size(); i++) {
                assertEquals(f.getString("id") + " #" + i + " code", expected.getJSONObject(i).getString("maneuver"), got.get(i).maneuver);
                assertEquals(f.getString("id") + " #" + i + " wording", expected.getJSONObject(i).getString("message"), got.get(i).message);
            }
        }
    }

    /** Lane sections along the route as "LEFT* STRAIGHT STRAIGHT" (* = recommended, ! = preferred). */
    static List<String> laneText(JSONObject f) throws Exception {
        List<GeoMath.Point> pts = new ArrayList<>();
        JSONArray p = f.getJSONArray("points");
        for (int i = 0; i < p.length(); i++) pts.add(new GeoMath.Point(p.getJSONArray(i).getDouble(0), p.getJSONArray(i).getDouble(1)));
        List<Long> ways = new ArrayList<>();
        JSONArray w = f.getJSONArray("ways");
        for (int i = 0; i < w.length(); i++) ways.add(w.getLong(i));
        Map<Long, JSONObject> tags = new HashMap<>();
        JSONObject t = f.getJSONObject("tags");
        for (Iterator<String> k = t.keys(); k.hasNext();) { String s = k.next(); tags.put(Long.parseLong(s), t.getJSONObject(s)); }
        List<String> out = new ArrayList<>();
        for (RouteIntelligence.LaneSection ls : NativeManeuvers.lanes(pts, ways, tags, run(f))) {
            StringBuilder b = new StringBuilder();
            for (RouteIntelligence.Lane l : ls.lanes) b.append(b.length() == 0 ? "" : " ").append(l.direction).append(l.recommended ? "*" : "").append(l.preferred ? "!" : "");
            out.add(b.toString());
        }
        return out;
    }

    /** Lane advice is exactly what the mapped turn:lanes tags support, and none where there are no tags. */
    @Test public void laneAdviceFollowsTheMappedLanesOnly() throws Exception {
        JSONArray index = new JSONArray(new String(readBytes("/junctions/index.json"), "UTF-8"));
        int checked = 0;
        for (int s = 0; s < index.length(); s++) {
            JSONObject f = read(index.getString(s));
            List<String> want = new ArrayList<>();
            JSONArray e = f.optJSONArray("expected_lanes");
            if (e != null) for (int i = 0; i < e.length(); i++) want.add(e.getString(i));
            assertEquals(f.getString("id") + " lanes", want, laneText(f));
            if (!want.isEmpty()) checked++;
        }
        assertTrue("at least one scenario must carry lane advice", checked >= 1);
    }

    @Test public void everyScenarioNamesItsSourceAndDate() throws Exception {
        JSONArray index = new JSONArray(new String(readBytes("/junctions/index.json"), "UTF-8"));
        for (int s = 0; s < index.length(); s++) {
            JSONObject f = read(index.getString(s));
            JSONObject src = f.getJSONObject("source");
            assertTrue(f.getString("id"), src.getString("name").contains("OpenStreetMap"));
            assertEquals("ODbL 1.0", src.getString("licence"));
            assertTrue(src.getString("data_date").matches("\\d{4}-\\d{2}-\\d{2}"));
            assertEquals("data-derived", f.getJSONObject("verification").getString("status"));
        }
    }

    /** The two wording defects this library found: a slip road numbered like the motorway, and a motorway that just ends. */
    @Test public void motorwayExitNeverReadsOntoTheSameMotorway() throws Exception {
        for (TomTomApi.Instruction i : run(read("MW-INTERCHANGE-01"))) assertFalse(i.message, i.message.contains("onto M56"));
        List<TomTomApi.Instruction> end = run(read("MW-INTERCHANGE-02"));
        for (TomTomApi.Instruction i : end) assertFalse(i.message, i.message.startsWith("Take the exit"));
    }

    @Test public void stayingOnTheCarriagewayGivesNoExitOrMergePrompts() throws Exception {
        for (TomTomApi.Instruction i : run(read("PAR-CARRIAGEWAY-01")))
            assertFalse(i.message, i.maneuver.startsWith("MOTORWAY_EXIT") || i.maneuver.startsWith("MERGE"));
    }

    private static byte[] readBytes(String path) throws Exception {
        try (InputStream in = JunctionLibraryTest.class.getResourceAsStream(path)) {
            assertNotNull(path, in);
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }
}
