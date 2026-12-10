package com.drivemate.app;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A destination handed over by another app: Google Assistant, a link, a contact, or any app that opens a
 * {@code geo:} or {@code google.navigation:} address. Pure parsing, so it can be tested; whatever arrives is
 * untrusted text, so only a valid position or a short plain search text is ever taken from it.
 */
final class ExternalDestination {
    final double lat, lon;
    final String label, query;

    private ExternalDestination(double lat, double lon, String label, String query) {
        this.lat = lat; this.lon = lon; this.label = label; this.query = query;
    }

    boolean hasPoint() { return !Double.isNaN(lat) && !Double.isNaN(lon); }

    private static final int MAX_TEXT = 100;
    private static final Pattern POINT = Pattern.compile(
            "^\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*(?:\\((.*)\\))?\\s*$", Pattern.DOTALL);

    /** @return the destination, or null when the address is not one we can use */
    static ExternalDestination parse(String uri) {
        if (uri == null) return null;
        String s = uri.trim();
        int colon = s.indexOf(':');
        if (colon <= 0) return null;
        String scheme = s.substring(0, colon).toLowerCase(Locale.ROOT);
        boolean geo = scheme.equals("geo");
        if (!geo && !scheme.equals("google.navigation")) return null;
        String rest = s.substring(colon + 1), path = rest, query = "";
        int mark = rest.indexOf('?');
        if (mark >= 0) { path = rest.substring(0, mark); query = rest.substring(mark + 1); }
        else if (!geo) { path = ""; query = rest; }         // google.navigation:q=... has no "?"
        String q = param(query, "q");

        double[] fromPath = geo ? point(path) : null;
        if (fromPath != null && fromPath[0] == 0 && fromPath[1] == 0) fromPath = null;   // geo:0,0?q=... means "search for q"

        if (q != null && !q.trim().isEmpty()) {
            Matcher m = POINT.matcher(q);
            if (m.matches()) {
                double[] p = checked(m.group(1), m.group(2));
                if (p != null) return new ExternalDestination(p[0], p[1], clean(m.group(3)), null);
            }
            String text = clean(q);
            if (text == null) return null;
            if (fromPath != null) return new ExternalDestination(fromPath[0], fromPath[1], text, null);
            return new ExternalDestination(Double.NaN, Double.NaN, null, text);
        }
        if (fromPath != null) return new ExternalDestination(fromPath[0], fromPath[1], null, null);
        return null;
    }

    private static double[] point(String path) {
        int semi = path.indexOf(';');
        String p = semi >= 0 ? path.substring(0, semi) : path;
        int comma = p.indexOf(',');
        if (comma < 0) return null;
        return checked(p.substring(0, comma).trim(), p.substring(comma + 1).trim());
    }

    private static double[] checked(String latText, String lonText) {
        try {
            double lat = Double.parseDouble(latText), lon = Double.parseDouble(lonText);
            if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            return new double[]{lat, lon};
        } catch (NumberFormatException bad) { return null; }
    }

    private static String param(String query, String name) {
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equalsIgnoreCase(name)) {
                try { return URLDecoder.decode(part.substring(eq + 1), "UTF-8"); }
                catch (UnsupportedEncodingException | IllegalArgumentException bad) { return null; }
            }
        }
        return null;
    }

    /** Plain, single-line, short text: control characters removed, never empty. */
    private static String clean(String text) {
        if (text == null) return null;
        StringBuilder out = new StringBuilder();
        for (char c : text.toCharArray()) out.append(Character.isISOControl(c) ? ' ' : c);
        String t = out.toString().replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return null;
        return t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT).trim() : t;
    }
}
