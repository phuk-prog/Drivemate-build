package com.drivemate.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * After-journey problem reports (quality-lab B10): the driver says a speed limit, lane advice, road or route was
 * wrong. Reports stay on the phone and are shared only when the driver chooses. A record holds the UTC date, the
 * kind, one location rounded to about 100 m and a short note. It never holds a route, a track, a destination, a
 * time of day or the app's own position history. Reports can be made only when the car is parked and not guiding.
 * Pure Java so the privacy and parked rules can be unit tested.
 */
final class ProblemReport {
    private ProblemReport() { }

    enum Kind {
        SPEED_LIMIT("Speed limit is wrong"),
        LANE("Lane advice is wrong"),
        MISSING_ROAD("Road is missing or closed"),
        WRONG_ROUTE("The route was wrong"),
        OTHER("Something else");
        final String label;
        Kind(String label) { this.label = label; }
    }

    static final int MAX_RECORDS = 50;
    static final int MAX_NOTE = 160;
    /** Below this the car counts as parked (1.5 m/s is walking pace, well under any driving speed). */
    static final double PARKED_MPS = 1.5;

    /** Reports are for when the driver is not driving: no guidance running and the car (almost) still. */
    static boolean canReport(boolean guiding, boolean speedKnown, double speedMps) {
        return !guiding && (!speedKnown || speedMps < PARKED_MPS);
    }

    /** UTC calendar date only. */
    static String day(long millis) {
        java.util.Calendar c = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        c.setTimeInMillis(millis);
        return String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    /** About 110 m: enough to find a road, not enough to place a driver's home or follow a journey. */
    static String coarse(double degrees) { return String.format(Locale.ROOT, "%.3f", Math.round(degrees * 1000.0) / 1000.0); }

    /** One line, no separators or control characters, limited length. */
    static String cleanNote(String note) {
        if (note == null) return "";
        String s = note.replaceAll("[\\p{Cntrl}|]+", " ").trim().replaceAll(" {2,}", " ");
        return s.length() > MAX_NOTE ? s.substring(0, MAX_NOTE).trim() : s;
    }

    /** lat/lon may be NaN when the phone has no fix: the report is then kept without a location. */
    static String format(Kind kind, double lat, double lon, String note, String appVersion, long nowMillis) {
        String where = Double.isFinite(lat) && Double.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180
                ? coarse(lat) + "," + coarse(lon) : "no-location";
        String version = appVersion == null || appVersion.isEmpty() ? "unknown" : appVersion.replaceAll("[^A-Za-z0-9._+-]", "_");
        return day(nowMillis) + " | " + version + " | " + kind.name() + " | " + where + " | " + cleanNote(note);
    }

    /** Appends a record, keeping the newest {@link #MAX_RECORDS}. */
    static void append(File file, String record) throws IOException {
        List<String> all = read(file);
        all.add(record);
        while (all.size() > MAX_RECORDS) all.remove(0);
        try (FileWriter w = new FileWriter(file, false)) {
            for (String s : all) w.write(s + "\n");
        }
    }

    static List<String> read(File file) {
        List<String> out = new ArrayList<>();
        if (file == null || !file.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = r.readLine()) != null) if (!line.isEmpty()) out.add(line);
        } catch (IOException ignored) { }
        return out;
    }

    static void clear(File file) { if (file != null && file.exists()) file.delete(); }

    /** Text the driver may share. */
    static String export(List<String> records) {
        StringBuilder out = new StringBuilder("DriveMate problem reports (date, version, kind, location rounded to about 100 m, note; no route or journey)\n");
        if (records.isEmpty()) return out.append("No reports saved.\n").toString();
        for (String r : records) out.append(r).append('\n');
        return out.toString();
    }
}
