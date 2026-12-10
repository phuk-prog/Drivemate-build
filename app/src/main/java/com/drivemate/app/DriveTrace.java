package com.drivemate.app;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opt-in drive trace for bug reports (owner request, Dec 2026). It is OFF by default. When the driver turns it on,
 * each route writes one CSV on this phone: GPS fixes (position, accuracy, speed, bearing), what the route matcher
 * decided, what the banner showed, and every phrase the voice was asked to say, dropped, interrupted, started or
 * finished, so overlaps and wrong wording can be found afterwards. It contains the driven route, so it is never sent
 * automatically; the driver shares it from Settings. Pure Java so it can be unit tested.
 */
final class DriveTrace {
    static final String PREF_ENABLED = "drive_trace_enabled";
    static final String COLUMNS = "seconds,kind,lat,lon,accuracy_m,speed_mps,bearing,match,confident,along_m,off_route_m,detail";
    /** The file never grows past this; later rows are dropped and a note says so. */
    static final long MAX_BYTES = 1_500_000L;
    /** A share is text, so it is limited; the header and the newest rows are kept. */
    static final int SHARE_CHARS = 400_000;
    private static volatile DriveTrace active;

    private BufferedWriter out;
    private long startNanos, lastFlushNanos, bytes;
    private boolean capped, routeWritten;

    private DriveTrace() { }

    static boolean isActive() { return active != null; }

    /** Starts a new trace, replacing any earlier file. Header lines should start with a hash sign. */
    static synchronized DriveTrace begin(File file, String header) throws IOException {
        end();
        DriveTrace t = new DriveTrace();
        t.out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, false), StandardCharsets.UTF_8));
        t.startNanos = System.nanoTime();
        t.lastFlushNanos = t.startNanos;
        t.raw((header == null || header.isEmpty() ? "# DriveMate drive trace" : header) + "\n" + COLUMNS + "\n");
        active = t;
        return t;
    }

    static synchronized void end() {
        DriveTrace t = active;
        active = null;
        if (t != null) t.close();
    }

    static void flush() {
        DriveTrace t = active;
        if (t != null) t.flushNow();
    }

    /** A GPS fix and what the route matcher decided about it. */
    static void fix(double lat, double lon, double accuracy, double speed, double bearing, String match,
                    boolean confident, double along, double offRoute, String detail) {
        DriveTrace t = active;
        if (t != null) t.row("FIX", lat, lon, accuracy, speed, bearing, match, confident ? "yes" : "no", along, offRoute, detail);
    }

    /** A voice event: REQUEST, DROPPED, PLAY_NOW, QUEUED, SPEAK, START, DONE, ERROR or STOP. */
    static void voice(String stage, String text) {
        DriveTrace t = active;
        if (t != null) t.row("VOICE:" + stage, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, "", "", Double.NaN, Double.NaN, text);
    }

    /** Any other moment worth keeping: position lost, trip end, GPS diagnostics. */
    static void note(String kind, String text) {
        DriveTrace t = active;
        if (t != null) t.row(kind, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, "", "", Double.NaN, Double.NaN, text);
    }

    /** The most ROUTE rows one snapshot writes; the route is thinned to this, keeping its first and last point and its corners. */
    static final int MAX_ROUTE_ROWS = 600;
    /** The most ROUTE_INSTRUCTIONS rows one snapshot writes. */
    static final int MAX_ROUTE_INSTRUCTIONS = 300;
    private static final Pattern ROUTE_ROW = Pattern.compile("(?m)^[0-9.]*,ROUTE[A-Z_]*,.*$\\n?");

    /**
     * Writes the planned route once per trace so a replay can rebuild it: a ROUTE_INFO note, up to MAX_ROUTE_ROWS ROUTE
     * rows (lat, lon, along_m; detail = index of the point in the full route) and one ROUTE_INSTRUCTIONS row per turn
     * (along_m; detail = "instr=N | title | text"). Later calls in the same trace are ignored.
     * The arrays may be null or shorter than each other; missing titles and texts are blank.
     */
    static void route(List<GeoMath.Point> points, double lengthMetres, double[] along, String[] titles, String[] texts) {
        DriveTrace t = active;
        if (t == null || !t.claimRoute()) return;
        int n = points == null ? 0 : points.size();
        if (n < 2) {
            t.writeRoute(null, null, null, null, lengthMetres, along, titles, texts);
            return;
        }
        // The thinning is the slow part, so it runs before the lock that fix rows also use is taken.
        double[] lat = new double[n], lon = new double[n];
        for (int i = 0; i < n; i++) {
            lat[i] = points.get(i).lat;
            lon[i] = points.get(i).lon;
        }
        t.writeRoute(lat, lon, cumulativeMetres(lat, lon), simplifyIndices(lat, lon, MAX_ROUTE_ROWS), lengthMetres, along, titles, texts);
    }

    private synchronized boolean claimRoute() {
        if (out == null || routeWritten) return false;
        routeWritten = true;
        return true;
    }

    private synchronized void writeRoute(double[] lat, double[] lon, double[] cum, int[] keep, double lengthMetres,
                                         double[] along, String[] titles, String[] texts) {
        if (lat == null) {
            row("ROUTE_INFO", Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, "", "", Double.NaN, Double.NaN, "no route geometry");
            return;
        }
        int n = lat.length;
        int turns = along == null ? 0 : along.length;
        int turnsKept = Math.min(turns, MAX_ROUTE_INSTRUCTIONS);
        double length = lengthMetres > 0 ? lengthMetres : cum[n - 1];
        row("ROUTE_INFO", Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, "", "", Double.NaN, Double.NaN,
                "points=" + n + " | kept=" + keep.length + " | length_m=" + Math.round(length)
                        + " | instructions=" + turns + " | instructions_kept=" + turnsKept);
        for (int k : keep) {
            row("ROUTE", lat[k], lon[k], Double.NaN, Double.NaN, Double.NaN, "", "", cum[k], Double.NaN, String.valueOf(k));
        }
        for (int i = 0; i < turnsKept; i++) {
            String title = titles != null && i < titles.length ? titles[i] : "";
            String text = texts != null && i < texts.length ? texts[i] : "";
            row("ROUTE_INSTRUCTIONS", Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, "", "", along[i], Double.NaN,
                    "instr=" + i + " | " + field(title) + " | " + field(text));
        }
    }

    /** A free-text part of a pipe-separated detail: the separator itself must not appear inside it. */
    private static String field(String s) {
        return s == null ? "" : s.replace('|', '/');
    }

    /** Running distance in metres along the polyline, locally flat (fine at route scale). */
    static double[] cumulativeMetres(double[] lat, double[] lon) {
        final double r = 6371000.0, rad = Math.PI / 180;
        double[] cum = new double[lat.length];
        for (int i = 1; i < lat.length; i++) {
            double dy = (lat[i] - lat[i - 1]) * rad * r;
            double dx = (lon[i] - lon[i - 1]) * rad * r * Math.cos((lat[i] + lat[i - 1]) / 2 * rad);
            cum[i] = cum[i - 1] + Math.sqrt(dx * dx + dy * dy);
        }
        return cum;
    }

    /**
     * Which points to keep so the route fits in {@code max} rows: all of them if it already fits, otherwise the first,
     * the last and the points that bend the line most (Douglas-Peucker importance: how far a point stands from the
     * straight line between the points kept before it). Sharp corners always outrank gentle curves. Ascending order.
     */
    static int[] simplifyIndices(double[] lat, double[] lon, int max) {
        int n = lat.length;
        int limit = Math.max(2, max);
        if (n <= limit) {
            int[] all = new int[n];
            for (int i = 0; i < n; i++) all[i] = i;
            return all;
        }
        final double rad = Math.PI / 180, r = 6371000.0, cos = Math.cos(lat[n / 2] * rad);
        double[] x = new double[n], y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = lon[i] * rad * r * cos;
            y[i] = lat[i] * rad * r;
        }
        double[] importance = new double[n];
        importance[0] = importance[n - 1] = Double.POSITIVE_INFINITY;
        int[] stack = new int[64];
        int sp = 0;
        stack[sp++] = 0;
        stack[sp++] = n - 1;
        while (sp > 0) {
            int hi = stack[--sp], lo = stack[--sp];
            if (hi - lo < 2) continue;
            int best = -1;
            double bestD = -1;
            for (int i = lo + 1; i < hi; i++) {
                double d = distanceToSegment(x[i], y[i], x[lo], y[lo], x[hi], y[hi]);
                if (d > bestD) { bestD = d; best = i; }
            }
            importance[best] = bestD;
            if (sp + 4 > stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
            stack[sp++] = lo; stack[sp++] = best;
            stack[sp++] = best; stack[sp++] = hi;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int c = Double.compare(importance[b], importance[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        int[] keep = new int[limit];
        for (int i = 0; i < limit; i++) keep[i] = order[i];
        java.util.Arrays.sort(keep);
        return keep;
    }

    private static double distanceToSegment(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len2));
        double ex = ax + t * dx - px, ey = ay + t * dy - py;
        return Math.sqrt(ex * ex + ey * ey);
    }

    /**
     * Extra facts about one fix, appended to the FIX detail after the existing parts so nothing that reads the detail
     * breaks. Only values the phone really reported are written: NaN, negative and -1 mean "not available" and are left out.
     */
    static String extras(double bearingAccuracyDegrees, double speedAccuracyMps, String provider,
                         int satellitesUsed, int l5Satellites, long ageMs) {
        StringBuilder b = new StringBuilder();
        if (!Double.isNaN(bearingAccuracyDegrees) && bearingAccuracyDegrees >= 0) b.append(" | bacc=").append(num(bearingAccuracyDegrees, 0));
        if (!Double.isNaN(speedAccuracyMps) && speedAccuracyMps >= 0) b.append(" | sacc=").append(num(speedAccuracyMps, 1));
        if (provider != null && !provider.isEmpty()) b.append(" | prov=").append(provider.replaceAll("[^A-Za-z0-9_-]", "?"));
        if (satellitesUsed >= 0) b.append(" | sat=").append(satellitesUsed);
        if (l5Satellites >= 0) b.append(" | l5=").append(l5Satellites);
        if (ageMs >= 0) b.append(" | age=").append(ageMs).append("ms");
        return b.toString();
    }

    /** One header line of device facts that change how well GPS and the voice behave. Starts with a hash sign. */
    static String deviceFacts(String androidRelease, boolean powerSave, boolean batteryOptimisationExempt,
                              boolean charging, int batteryPercent) {
        return "# device: android_release=" + (androidRelease == null || androidRelease.isEmpty() ? "unknown" : androidRelease.replaceAll("[^A-Za-z0-9._-]", "?"))
                + " | battery_saver=" + (powerSave ? "on" : "off")
                + " | battery_optimisation_exempt=" + (batteryOptimisationExempt ? "yes" : "no")
                + " | charging=" + (charging ? "yes" : "no")
                + " | battery=" + (batteryPercent >= 0 && batteryPercent <= 100 ? batteryPercent + "%" : "unknown");
    }

    /** The saved trace as text for sharing. If it is too long the header, the route and the newest rows are kept. */
    static String export(File file) {
        if (file == null || !file.isFile()) return "";
        byte[] data;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            data = buf.toByteArray();
        } catch (IOException e) {
            return "";
        }
        String s = new String(data, StandardCharsets.UTF_8);
        if (s.length() <= SHARE_CHARS) return s;
        int cols = s.indexOf(COLUMNS);
        int headEnd = cols < 0 ? 0 : s.indexOf('\n', cols) + 1;
        String head = s.substring(0, headEnd);
        // The route snapshot (ROUTE rows) is written once near the start; a replay needs it, so it survives the cut.
        Matcher rows = ROUTE_ROW.matcher(s);
        int routeChars = 0;
        while (rows.find()) routeChars += rows.end() - rows.start();
        int tailStart = s.length() - (SHARE_CHARS - head.length() - routeChars - 60);
        StringBuilder route = new StringBuilder();
        rows.reset();
        while (rows.find()) if (rows.start() < tailStart) route.append(rows.group());
        String tail = s.substring(tailStart);
        int cut = tail.indexOf('\n');
        if (cut >= 0) tail = tail.substring(cut + 1);
        return head + route + "# older rows omitted so the trace fits in a share\n" + tail;
    }

    static String num(double v, int decimals) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "" : String.format(Locale.ROOT, "%." + decimals + "f", v);
    }

    /** One CSV field: control characters become spaces; commas and quotes are quoted. */
    static String csv(String s) {
        if (s == null) return "";
        String c = s.replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (c.indexOf(',') < 0 && c.indexOf('"') < 0) return c;
        return "\"" + c.replace("\"", "\"\"") + "\"";
    }

    private synchronized void row(String kind, double lat, double lon, double accuracy, double speed, double bearing,
                                  String match, String confident, double along, double off, String detail) {
        if (out == null) return;
        long now = System.nanoTime();
        StringBuilder b = new StringBuilder(160);
        b.append(num((now - startNanos) / 1e9, 2)).append(',').append(csv(kind)).append(',')
                .append(num(lat, 6)).append(',').append(num(lon, 6)).append(',')
                .append(num(accuracy, 0)).append(',').append(num(speed, 1)).append(',').append(num(bearing, 0)).append(',')
                .append(csv(match)).append(',').append(confident == null ? "" : confident).append(',')
                .append(num(along, 0)).append(',').append(num(off, 1)).append(',').append(csv(detail)).append('\n');
        write(b.toString(), now);
    }

    private synchronized void raw(String s) { write(s, System.nanoTime()); }

    private void write(String s, long now) {
        if (out == null) return;
        try {
            if (bytes + s.length() > MAX_BYTES) {
                if (!capped) {
                    capped = true;
                    out.write("# size limit reached; later rows were not recorded\n");
                }
                return;
            }
            out.write(s);
            bytes += s.length();
            if (now - lastFlushNanos > 2_000_000_000L) {
                out.flush();
                lastFlushNanos = now;
            }
        } catch (IOException e) {
            close();
        }
    }

    private synchronized void flushNow() {
        if (out == null) return;
        try { out.flush(); } catch (IOException e) { close(); }
    }

    private synchronized void close() {
        if (out == null) return;
        try { out.flush(); out.close(); } catch (IOException ignored) { }
        out = null;
    }
}
