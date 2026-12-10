package com.drivemate.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Test helper for fault-injection replays (test overhaul, phase 4). Pure Java, no Android, deterministic.
 *
 * <ul>
 * <li>{@link Route}: a polyline in a local metre frame (x east, y north) plus the matching GeoMath points.</li>
 * <li>{@link Profile}: where a car is over time (distance along the route, lateral offset, speed), either built
 *     from numbers or extracted from a golden drive's recorded fixes; it can be time-scaled.</li>
 * <li>{@link Fix} lists: generated from a profile with seeded noise, then damaged by the static transforms
 *     (dropped, duplicated, reordered, clock rollback, garbage values...).</li>
 * <li>{@link #run}: the sequence the guidance worker uses for every fix: FixQualityPolicy gate, NavigationMatch,
 *     the NavigationGuidanceEngine.assess off-route and lost-match timers with ReroutePolicy, and WeakFixHold.</li>
 * </ul>
 */
final class DriveVariants {
    private DriveVariants() { }

    static final double LAT0 = 53.40, LON0 = -2.20, M_PER_DEG_LAT = 111195;
    static final double M_PER_DEG_LON = M_PER_DEG_LAT * Math.cos(Math.toRadians(LAT0));
    static final long START_MS = 1000;

    // ------------------------------------------------------------------ routes

    static final class Route {
        final String name;
        final List<GeoMath.Point> points = new ArrayList<>();
        final double[] x, y, cum;
        final double total;

        Route(String name, double[] x, double[] y) {
            this.name = name;
            this.x = x;
            this.y = y;
            cum = new double[x.length];
            for (int i = 0; i < x.length; i++) {
                points.add(new GeoMath.Point(lat(y[i]), lon(x[i])));
                if (i > 0) cum[i] = cum[i - 1] + Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
            }
            total = cum[x.length - 1];
        }

        int segment(double s) {
            int i = 1;
            while (i < cum.length - 1 && cum[i] < s) i++;
            return i;
        }

        /** Position {x, y} at distance s along the route plus a lateral offset (positive = left of travel). */
        double[] position(double s, double lateral) {
            int i = segment(s);   // beyond either end the first or last segment is extended in a straight line
            double len = cum[i] - cum[i - 1];
            double f = len <= 0 ? 0 : (s - cum[i - 1]) / len;
            double dx = (x[i] - x[i - 1]) / len, dy = (y[i] - y[i - 1]) / len;
            double px = x[i - 1] + f * (x[i] - x[i - 1]), py = y[i - 1] + f * (y[i] - y[i - 1]);
            return new double[] {px - dy * lateral, py + dx * lateral};
        }

        /** Compass bearing (degrees clockwise from north) of the route at distance s. */
        double bearing(double s) {
            int i = segment(s);
            return (Math.toDegrees(Math.atan2(x[i] - x[i - 1], y[i] - y[i - 1])) + 360) % 360;
        }

        /** Nearest point of the route to (px, py): {along, signed lateral (positive = left of travel)}. */
        double[] project(double px, double py) {
            double best = Double.POSITIVE_INFINITY, bestAlong = 0, bestSigned = 0;
            for (int i = 1; i < x.length; i++) {
                double ax = x[i] - x[i - 1], ay = y[i] - y[i - 1], len2 = ax * ax + ay * ay;
                double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((px - x[i - 1]) * ax + (py - y[i - 1]) * ay) / len2));
                double cx = x[i - 1] + t * ax, cy = y[i - 1] + t * ay;
                double d = Math.hypot(px - cx, py - cy);
                if (d < best) {
                    best = d;
                    bestAlong = cum[i - 1] + t * Math.sqrt(len2);
                    double cross = ax * (py - y[i - 1]) - ay * (px - x[i - 1]);
                    bestSigned = cross >= 0 ? d : -d;
                }
            }
            return new double[] {bestAlong, bestSigned};
        }
    }

    static double lat(double northMetres) { return LAT0 + northMetres / M_PER_DEG_LAT; }
    static double lon(double eastMetres) { return LON0 + eastMetres / M_PER_DEG_LON; }

    static Route fromPoints(String name, List<GeoMath.Point> pts) {
        double[] x = new double[pts.size()], y = new double[pts.size()];
        for (int i = 0; i < x.length; i++) {
            x[i] = (pts.get(i).lon - LON0) * M_PER_DEG_LON;
            y[i] = (pts.get(i).lat - LAT0) * M_PER_DEG_LAT;
        }
        return new Route(name, x, y);
    }

    /** A polyline through the given corners, subdivided so no vertex gap exceeds stepMetres. */
    static Route polyline(String name, double stepMetres, double... corners) {
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i < corners.length; i += 2) {
            if (i == 0) { pts.add(new double[] {corners[0], corners[1]}); continue; }
            double[] a = pts.get(pts.size() - 1);
            double dx = corners[i] - a[0], dy = corners[i + 1] - a[1];
            int n = Math.max(1, (int) Math.ceil(Math.hypot(dx, dy) / stepMetres));
            for (int k = 1; k <= n; k++) pts.add(new double[] {a[0] + dx * k / n, a[1] + dy * k / n});
        }
        double[] x = new double[pts.size()], y = new double[pts.size()];
        for (int i = 0; i < x.length; i++) { x[i] = pts.get(i)[0]; y[i] = pts.get(i)[1]; }
        return new Route(name, x, y);
    }

    /** 3 km straight east, 100 m vertices (the shape of the golden drives and ParallelRoadMatchTest). */
    static Route straight() { return polyline("straight", 100, 0, 0, 3000, 0); }

    /** 2.4 km that swings +-40 degrees about east (heading = 40 sin(2 pi s / 800)), 10 m vertices. */
    static Route curved() {
        int n = 240;
        double[] x = new double[n + 1], y = new double[n + 1];
        for (int i = 1; i <= n; i++) {
            double s = (i - 0.5) * 10, heading = Math.toRadians(90 - 40 * Math.sin(2 * Math.PI * s / 800));
            x[i] = x[i - 1] + 10 * Math.sin(heading);
            y[i] = y[i - 1] + 10 * Math.cos(heading);
        }
        return new Route("curved", x, y);
    }

    /** East 500 m, then a sharp 90 degree left turn north for 500 m. */
    static Route turn90() { return polyline("turn90", 50, 0, 0, 500, 0, 500, 500); }

    /** The route crosses itself at (200, 0): east, north, west, then south through the first leg, then east again. */
    static Route crossing() {
        return polyline("crossing", 20, 0, 0, 600, 0, 600, 300, 200, 300, 200, -300, 700, -300);
    }

    /** A hairpin: east 600 m, a 30 m wide U-turn, then back west 600 m, so the two legs run 30 m apart. */
    static Route hairpin() { return polyline("hairpin", 20, 0, 0, 600, 0, 600, 30, 0, 30); }

    // ---------------------------------------------------------------- profiles

    interface Lateral { double at(double second); }

    /** Where the car is each second: distance along the route, lateral offset and speed, linearly interpolated. */
    static final class Profile {
        final double[] t, along, lateral, speed, accuracy;

        Profile(double[] t, double[] along, double[] lateral, double[] speed, double[] accuracy) {
            this.t = t; this.along = along; this.lateral = lateral; this.speed = speed; this.accuracy = accuracy;
        }

        double duration() { return t[t.length - 1]; }

        private double lerp(double[] v, double s) {
            if (s <= t[0]) return v[0];
            if (s >= t[t.length - 1]) return v[v.length - 1];
            int i = 1;
            while (t[i] < s) i++;
            double f = (s - t[i - 1]) / (t[i] - t[i - 1]);
            return v[i - 1] + f * (v[i] - v[i - 1]);
        }

        double alongAt(double s) { return lerp(along, s); }
        double lateralAt(double s) { return lerp(lateral, s); }
        double speedAt(double s) { return lerp(speed, s); }
        double accuracyAt(double s) { return lerp(accuracy, s); }

        /** The same drive driven k times as fast (k = 0.5: half speed, twice as long). */
        Profile scaled(double k) {
            int n = (int) Math.floor(duration() / k) + 1;
            double[] nt = new double[n], na = new double[n], nl = new double[n], ns = new double[n], nc = new double[n];
            for (int i = 0; i < n; i++) {
                double s = i * k;
                nt[i] = i; na[i] = alongAt(s); nl[i] = lateralAt(s); ns[i] = speedAt(s) * k; nc[i] = accuracyAt(s);
            }
            return new Profile(nt, na, nl, ns, nc);
        }

        /** Shifts the lateral offset by a constant. */
        Profile withExtraLateral(double metres) {
            double[] nl = lateral.clone();
            for (int i = 0; i < nl.length; i++) nl[i] += metres;
            return new Profile(t, along, nl, speed, accuracy);
        }
    }

    /** Constant speed from startAlong, lateral offset by lateralFn(second), for seconds seconds (1 Hz samples). */
    static Profile constant(double startAlong, double speed, int seconds, double accuracy, Lateral lateralFn) {
        int n = seconds + 1;
        double[] t = new double[n], a = new double[n], l = new double[n], v = new double[n], c = new double[n];
        for (int i = 0; i < n; i++) {
            t[i] = i; a[i] = startAlong + speed * i; l[i] = lateralFn == null ? 0 : lateralFn.at(i); v[i] = speed; c[i] = accuracy;
        }
        return new Profile(t, a, l, v, c);
    }

    /** Like {@link #constant} but with fixes every stepSeconds (0.5 = 2 Hz, 2 = one every 2 s). */
    static Profile constantEvery(double stepSeconds, double startAlong, double speed, int seconds, double accuracy, Lateral lateralFn) {
        int n = (int) Math.round(seconds / stepSeconds) + 1;
        double[] t = new double[n], a = new double[n], l = new double[n], v = new double[n], c = new double[n];
        for (int i = 0; i < n; i++) {
            double s = i * stepSeconds;
            t[i] = s; a[i] = startAlong + speed * s; l[i] = lateralFn == null ? 0 : lateralFn.at(s); v[i] = speed; c[i] = accuracy;
        }
        return new Profile(t, a, l, v, c);
    }

    /** Alternates moveSeconds at speed with stopSeconds standing still (stop-and-go traffic). */
    static Profile stopAndGo(double startAlong, double speed, int moveSeconds, int stopSeconds, int seconds, double accuracy) {
        int n = seconds + 1;
        double[] t = new double[n], a = new double[n], l = new double[n], v = new double[n], c = new double[n];
        double along = startAlong;
        for (int i = 0; i < n; i++) {
            boolean moving = i % (moveSeconds + stopSeconds) < moveSeconds;
            t[i] = i; a[i] = along; v[i] = moving ? speed : 0; c[i] = accuracy;
            if (moving) along += speed;
        }
        return new Profile(t, a, l, v, c);
    }

    /** A profile read back from a golden drive's recorded fixes (along and lateral measured against the route). */
    static Profile fromFixes(Route route, List<Fix> fixes) {
        int n = fixes.size();
        double[] t = new double[n], a = new double[n], l = new double[n], v = new double[n], c = new double[n];
        for (int i = 0; i < n; i++) {
            Fix f = fixes.get(i);
            double[] pr = route.project((f.lon - LON0) * M_PER_DEG_LON, (f.lat - LAT0) * M_PER_DEG_LAT);
            t[i] = (f.ms - fixes.get(0).ms) / 1000.0; a[i] = pr[0]; l[i] = pr[1]; v[i] = f.speed; c[i] = f.accuracy;
        }
        return new Profile(t, a, l, v, c);
    }

    // -------------------------------------------------------------------- fixes

    static final class Fix {
        long ms;
        double lat, lon;
        float accuracy, speed;
        double bearing;
        /** Distance along the route the car really was at (NaN if unknown); used only for scoring. */
        double trueAlong = Double.NaN;

        Fix copy() {
            Fix f = new Fix();
            f.ms = ms; f.lat = lat; f.lon = lon; f.accuracy = accuracy; f.speed = speed; f.bearing = bearing; f.trueAlong = trueAlong;
            return f;
        }
    }

    /** Knobs for turning a profile into fixes. Defaults: no noise, accuracy from the profile, true bearing. */
    static final class Noise {
        double positionSigma = 0;
        /** If >= 0, replaces the profile's reported accuracy. */
        double accuracyOverride = -1;
        double headingSigmaDegrees = 0;
        boolean missingBearing = false;
        long seed = 1;
        Noise sigma(double s) { positionSigma = s; return this; }
        Noise accuracy(double a) { accuracyOverride = a; return this; }
        Noise heading(double d) { headingSigmaDegrees = d; return this; }
        Noise noBearing() { missingBearing = true; return this; }
        Noise seed(long s) { seed = s; return this; }
    }

    static Noise noise() { return new Noise(); }

    /** One fix per second from the profile with seeded gaussian position and heading noise. */
    static List<Fix> generate(Route route, Profile p, Noise n) {
        Random r = new Random(n.seed);
        List<Fix> out = new ArrayList<>();
        for (int i = 0; i < p.t.length; i++) {
            double s = p.t[i];
            double along = p.alongAt(s);
            if (along > route.total) break;
            double[] pos = route.position(along, p.lateralAt(s));
            Fix f = new Fix();
            f.ms = START_MS + Math.round(s * 1000);
            f.lat = lat(pos[1] + r.nextGaussian() * n.positionSigma);
            f.lon = lon(pos[0] + r.nextGaussian() * n.positionSigma);
            f.accuracy = (float) (n.accuracyOverride >= 0 ? n.accuracyOverride : p.accuracyAt(s));
            f.speed = (float) p.speedAt(s);
            f.bearing = n.missingBearing ? Double.NaN
                    : (route.bearing(along) + r.nextGaussian() * n.headingSigmaDegrees + 360) % 360;
            f.trueAlong = along;
            out.add(f);
        }
        return out;
    }

    // --------------------------------------------------------- fix transforms

    static List<Fix> copyOf(List<Fix> in) {
        List<Fix> out = new ArrayList<>();
        for (Fix f : in) out.add(f.copy());
        return out;
    }

    /** Drops every nth fix (n = 2 drops half of them). */
    static List<Fix> dropEveryNth(List<Fix> in, int n) {
        List<Fix> out = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) if ((i + 1) % n != 0) out.add(in.get(i).copy());
        return out;
    }

    /** Drops every fix whose time is in [fromSecond, toSecond) after the first fix (a tunnel or an urban canyon). */
    static List<Fix> dropWindow(List<Fix> in, double fromSecond, double toSecond) {
        List<Fix> out = new ArrayList<>();
        for (Fix f : in) {
            double s = (f.ms - in.get(0).ms) / 1000.0;
            if (s < fromSecond || s >= toSecond) out.add(f.copy());
        }
        return out;
    }

    /** Drops burst fixes at every period: burstLength consecutive fixes, then period - burstLength kept. */
    static List<Fix> dropBursts(List<Fix> in, int period, int burstLength) {
        List<Fix> out = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) if (i % period >= burstLength) out.add(in.get(i).copy());
        return out;
    }

    /** Delivers every nth fix twice (same timestamp). */
    static List<Fix> duplicateEveryNth(List<Fix> in, int n) {
        List<Fix> out = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) {
            out.add(in.get(i).copy());
            if ((i + 1) % n == 0) out.add(in.get(i).copy());
        }
        return out;
    }

    /** Swaps each nth fix with the one after it, so it arrives late and out of order. */
    static List<Fix> swapEveryNth(List<Fix> in, int n) {
        List<Fix> out = copyOf(in);
        for (int i = n - 1; i + 1 < out.size(); i += n) Collections.swap(out, i, i + 1);
        return out;
    }

    /** From the fix at atSecond on, every timestamp is shifted by deltaMs (negative: the clock went back). */
    static List<Fix> shiftClock(List<Fix> in, double atSecond, long deltaMs) {
        List<Fix> out = copyOf(in);
        for (Fix f : out) if ((f.ms - in.get(0).ms) / 1000.0 >= atSecond) f.ms += deltaMs;
        return out;
    }

    /** Adds uniform timestamp jitter of +-jitterMs to every fix (does not re-sort, so it can reorder). */
    static List<Fix> jitterClock(List<Fix> in, long jitterMs, long seed) {
        Random r = new Random(seed);
        List<Fix> out = copyOf(in);
        for (Fix f : out) f.ms += Math.round((r.nextDouble() * 2 - 1) * jitterMs);
        return out;
    }

    /** Replaces the reported accuracy of every fix. */
    static List<Fix> withAccuracy(List<Fix> in, float accuracy) {
        List<Fix> out = copyOf(in);
        for (Fix f : out) f.accuracy = accuracy;
        return out;
    }

    /** Adds seeded gaussian position noise (metres) to recorded fixes. */
    static List<Fix> addPositionNoise(List<Fix> in, double sigma, long seed) {
        Random r = new Random(seed);
        List<Fix> out = copyOf(in);
        for (Fix f : out) {
            f.lat += r.nextGaussian() * sigma / M_PER_DEG_LAT;
            f.lon += r.nextGaussian() * sigma / M_PER_DEG_LON;
        }
        return out;
    }

    // ----------------------------------------------------------------- replay

    /** What a replay measured. Counts are in fixes fed to the pipeline (before the quality gate). */
    static final class Result {
        int fed, rejected, accepted, confident, suspended, reroutes;
        int longestUnconfident;
        /** Most consecutive unconfident fixes WeakFixHold kept on screen. */
        int longestHeld;
        /** Seconds after the first fix at which the first re-route would be decided, or NaN if never. */
        double firstRerouteAt = Double.NaN;
        /** Largest |reported progress - true progress| over confident fixes (NaN if true progress unknown). */
        double maxAlongError = 0;
        /** Largest amount the reported progress went backwards between two fixes (should be 0). */
        double maxBackwards = 0;
        /** Largest distance the reported progress ran ahead of the true progress (any accepted fix). */
        double maxAhead = 0;
        double finalAlong = 0;
        /** Number of fixes fed (arrival order) when the last confident match happened. */
        int lastConfidentFed;
        boolean threw;

        double confidentFraction() { return accepted == 0 ? 0 : confident / (double) accepted; }
    }

    /**
     * Replays fixes in arrival order. With gate = true each fix first goes through FixQualityPolicy against the
     * last accepted fix (as LocationPipeline does); with gate = false the matcher sees the raw stream, which is
     * how to test what the matcher alone does with garbage.
     */
    static Result run(Route route, List<Fix> fixes, boolean gate) {
        NavigationMatch matcher = new NavigationMatch(route.points);
        WeakFixHold hold = new WeakFixHold();
        Result r = new Result();
        FixQualityPolicy.Sample previous = null;
        boolean guidanceConfirmed = false, confirmedOnRoute = false;
        // NavigationGuidanceEngine.assess state (0 = unset, as in the app)
        long lastDepartureAt = 0, matchLostSince = 0, offRouteSince = 0;
        int lostMatchFixes = 0, offRouteFixes = 0;
        int run = 0, heldRun = 0;
        double lastAlong = 0;
        long first = fixes.isEmpty() ? 0 : fixes.get(0).ms;
        for (Fix f : fixes) {
            r.fed++;
            if (gate) {
                FixQualityPolicy.Sample cand = new FixQualityPolicy.Sample(f.lat, f.lon, f.ms, f.accuracy, FixQualityPolicy.SOURCE_GPS);
                if (FixQualityPolicy.decide(previous, cand) != FixQualityPolicy.Reason.ACCEPTED) { r.rejected++; continue; }
                previous = cand;
            }
            r.accepted++;
            long now = f.ms;
            NavigationMatch.State st = matcher.match(new GeoMath.Point(f.lat, f.lon), f.accuracy, f.speed, f.bearing, now);
            double along = st.progress.alongMetres;
            r.maxBackwards = Math.max(r.maxBackwards, lastAlong - along);
            lastAlong = along;
            r.finalAlong = along;
            if (!Double.isNaN(f.trueAlong)) {
                r.maxAhead = Math.max(r.maxAhead, along - f.trueAlong);
                if (st.confident) r.maxAlongError = Math.max(r.maxAlongError, Math.abs(along - f.trueAlong));
            }
            if (st.confident) {
                r.confident++;
                r.lastConfidentFed = r.fed;
                run = 0;
                heldRun = 0;
                guidanceConfirmed = true;
                confirmedOnRoute = true;
                hold.reset();
            } else {
                run++;
                r.longestUnconfident = Math.max(r.longestUnconfident, run);
                if (!hold.hold(guidanceConfirmed, false, true, true, f.speed, st.reason, st.progress.offRouteMetres, now)) { r.suspended++; heldRun = 0; }
                else { heldRun++; r.longestHeld = Math.max(r.longestHeld, heldRun); }
            }
            // NavigationGuidanceEngine.assess, without the route-joining branch (these drives start on the route).
            if (lastDepartureAt > 0 && (now <= lastDepartureAt || now - lastDepartureAt > 5000)) {
                offRouteSince = matchLostSince = 0;
                offRouteFixes = lostMatchFixes = 0;
            }
            lastDepartureAt = now;
            if (st.confident || st.reason == NavigationMatch.Reason.POOR_ACCURACY) { matchLostSince = 0; lostMatchFixes = 0; }
            else { if (matchLostSince == 0) matchLostSince = now; lostMatchFixes++; }
            boolean off = ReroutePolicy.offRoute(st.progress.offRouteMetres, f.accuracy);
            double travel = ReroutePolicy.planningBearing(Double.isFinite(f.bearing), f.bearing, false, 0f, f.speed, Double.NaN);
            boolean wrong = f.accuracy >= 0 && f.accuracy <= 25 && ReroutePolicy.wrongWay(route.bearing(along), travel, f.speed);
            boolean lost = ReroutePolicy.lostMatch(matchLostSince, now, f.speed, f.accuracy, confirmedOnRoute);
            if (off || wrong || lost) {
                if (offRouteSince == 0) offRouteSince = lost ? matchLostSince : now;
                offRouteFixes = lost ? Math.max(offRouteFixes + 1, lostMatchFixes) : offRouteFixes + 1;
                if (ReroutePolicy.confirmed(offRouteSince, now, f.speed, wrong, offRouteFixes, f.accuracy)) {
                    r.reroutes++;
                    if (Double.isNaN(r.firstRerouteAt)) r.firstRerouteAt = (now - first) / 1000.0;
                    offRouteSince = 0;
                    offRouteFixes = 0;
                }
            } else {
                offRouteSince = 0;
                offRouteFixes = 0;
            }
        }
        return r;
    }

    // ----------------------------------------------------------- golden drives

    static List<String> resourceLines(String name) throws IOException {
        try (InputStream in = DriveVariants.class.getResourceAsStream("/golden/" + name)) {
            if (in == null) throw new IOException("missing golden resource " + name);
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            for (String line; (line = reader.readLine()) != null; ) {
                String s = line.trim();
                if (!s.isEmpty() && !s.startsWith("#")) lines.add(s);
            }
            return lines;
        }
    }

    static List<String> goldenNames() throws IOException { return resourceLines("index.txt"); }

    static Route goldenRoute(String name) throws IOException {
        List<GeoMath.Point> p = new ArrayList<>();
        for (String line : resourceLines(name + ".route.csv")) {
            String[] c = line.split(",");
            if (c.length >= 2 && !c[0].equalsIgnoreCase("lat")) p.add(new GeoMath.Point(Double.parseDouble(c[0]), Double.parseDouble(c[1])));
        }
        return fromPoints(name, p);
    }

    /** The recorded FIX rows: columns seconds,kind,lat,lon,accuracy_m,speed_mps,bearing (empty bearing = NaN). */
    static List<Fix> goldenFixes(Route route, String name) throws IOException {
        List<Fix> out = new ArrayList<>();
        for (String line : resourceLines(name + ".fixes.csv")) {
            String[] c = line.split(",", -1);
            if (c.length < 7 || !"FIX".equals(c[1])) continue;
            Fix f = new Fix();
            f.ms = Math.round(Double.parseDouble(c[0]) * 1000);
            f.lat = Double.parseDouble(c[2]);
            f.lon = Double.parseDouble(c[3]);
            f.accuracy = Float.parseFloat(c[4]);
            f.speed = Float.parseFloat(c[5]);
            f.bearing = c[6].isEmpty() ? Double.NaN : Double.parseDouble(c[6]);
            f.trueAlong = route.project((f.lon - LON0) * M_PER_DEG_LON, (f.lat - LAT0) * M_PER_DEG_LAT)[0];
            out.add(f);
        }
        return out;
    }

}
