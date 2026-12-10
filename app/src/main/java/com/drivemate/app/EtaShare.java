package com.drivemate.app;

/** The message the driver shares with someone waiting for them. Plain text; nothing is sent until they pick an app. */
final class EtaShare {
    private EtaShare() { }

    /** @return the message, or null when there is no arrival time yet */
    static String message(String place, String arrivalClock, String timeLeft) {
        String eta = clean(arrivalClock);
        if (eta.isEmpty() || eta.equals("—")) return null;
        String where = clean(place), left = clean(timeLeft);
        StringBuilder s = new StringBuilder("I'm on my way");
        if (!where.isEmpty()) s.append(" to ").append(where);
        s.append(". Arriving about ").append(eta);
        if (!left.isEmpty() && !left.equals("—")) s.append(" (").append(left).append(" to go)");
        return s.append('.').toString();
    }

    /** "ETA: 14:32" and "Drive: 12 min" labels reduced to their value. */
    static String value(String labelled) {
        if (labelled == null) return "";
        int colon = labelled.indexOf(':');
        return clean(colon >= 0 && colon < 12 ? labelled.substring(colon + 1) : labelled);
    }

    private static String clean(String s) { return s == null ? "" : s.replaceAll("\\s+", " ").trim(); }
}
