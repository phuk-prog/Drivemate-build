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
 * Opt-in, on-device crash log. Nothing is ever sent anywhere: the driver can read the log and
 * choose to share it. A record holds only the UTC date, app version, exception class names and up to
 * {@link #MAX_FRAMES} DriveMate stack frames (class.method:line). It never holds exception messages
 * (which can carry addresses or coordinates), times of day, locations or destinations.
 * Pure Java so the privacy rule can be unit tested.
 */
final class CrashLog {
    private CrashLog() { }

    static final String PREF_ENABLED = "crash_reports_enabled";
    static final int MAX_FRAMES = 6;
    static final int MAX_RECORDS = 20;
    private static final String APP_PACKAGE = "com.drivemate.";

    /** One privacy-safe line describing a crash. */
    static String format(Throwable t, String appVersion, long nowMillis) {
        Throwable root = t;
        int guard = 0;
        while (root != null && root.getCause() != null && root.getCause() != root && guard++ < 10) root = root.getCause();
        StringBuilder frames = new StringBuilder();
        int n = 0;
        if (root != null) {
            for (StackTraceElement e : root.getStackTrace()) {
                if (n >= MAX_FRAMES) break;
                if (e.getClassName() == null || !e.getClassName().startsWith(APP_PACKAGE)) continue;
                if (n > 0) frames.append(';');
                frames.append(e.getClassName().substring(APP_PACKAGE.length())).append('.').append(e.getMethodName()).append(':').append(e.getLineNumber());
                n++;
            }
        }
        return day(nowMillis) + " | " + clean(appVersion) + " | " + name(t) + " | " + name(root) + " | " + (n == 0 ? "no-app-frames" : frames);
    }

    private static String name(Throwable t) { return t == null ? "unknown" : t.getClass().getName(); }

    private static String clean(String s) {
        if (s == null || s.isEmpty()) return "unknown";
        return s.replaceAll("[^A-Za-z0-9._+-]", "_");
    }

    /** UTC calendar date only, so a record cannot reveal when in the day or where the driver was. */
    static String day(long millis) {
        java.util.Calendar c = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        c.setTimeInMillis(millis);
        return String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    /** Appends a record, keeping only the newest {@link #MAX_RECORDS}. */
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

    /** Text the driver may share. Reads "none" when the log is empty. */
    static String report(List<String> records) {
        StringBuilder out = new StringBuilder("DriveMate crash log (no location, address or message text included)\n");
        if (records.isEmpty()) return out.append("No crashes recorded.\n").toString();
        for (String r : records) out.append(r).append('\n');
        return out.toString();
    }
}
