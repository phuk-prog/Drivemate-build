package com.drivemate.app;

import java.util.List;

/** Pure rules for the in-car music bar. */
final class MusicPolicy {
    private MusicPolicy() { }

    static final String SPOTIFY = "com.spotify.music";
    /** The music strip hides this close to a manoeuvre so nothing competes with the turn. */
    static final double HIDE_BEFORE_TURN_METRES = 185;

    /** Pick the session to show: a playing one first, Spotify preferred, else the first paused one. */
    static int choose(List<String> packages, List<Boolean> playing) {
        if (packages == null || playing == null || packages.isEmpty() || packages.size() != playing.size()) return -1;
        int firstPlaying = -1;
        for (int i = 0; i < packages.size(); i++) if (Boolean.TRUE.equals(playing.get(i))) {
            if (SPOTIFY.equals(packages.get(i))) return i;
            if (firstPlaying < 0) firstPlaying = i;
        }
        if (firstPlaying >= 0) return firstPlaying;
        for (int i = 0; i < packages.size(); i++) if (SPOTIFY.equals(packages.get(i))) return i;
        return 0;
    }

    /** Music apps DriveMate knows by name (package, label), best known first. */
    static final String[][] KNOWN_APPS = {
        {SPOTIFY, "Spotify"},
        {"com.google.android.apps.youtube.music", "YouTube Music"},
        {"com.amazon.mp3", "Amazon Music"},
        {"deezer.android.app", "Deezer"},
        {"com.apple.android.music", "Apple Music"},
        {"com.pandora.android", "Pandora"},
        {"com.aspiro.tidal", "TIDAL"},
        {"com.soundcloud.android", "SoundCloud"},
        {"au.com.shiftyjelly.pocketcasts", "Pocket Casts"},
        {"com.audible.application", "Audible"},
    };

    /** The friendly name of a known music app, or "" when it is not one of them. */
    static String knownLabel(String pkg) {
        for (String[] app : KNOWN_APPS) if (app[0].equals(pkg)) return app[1];
        return "";
    }

    /** The app to open when nothing is playing: the driver's choice if still installed, else the best known one. */
    static String preferred(List<String> installed, String saved) {
        if (installed == null || installed.isEmpty()) return null;
        if (saved != null && installed.contains(saved)) return saved;
        for (String[] app : KNOWN_APPS) if (installed.contains(app[0])) return app[0];
        return installed.get(0);
    }

    /** What the idle music strip says: open the music app, or how to get one going. */
    static String idleText(String appLabel, boolean trackInfoOn) {
        if (appLabel != null && !appLabel.isEmpty()) return "Open " + appLabel + (trackInfoOn ? "" : " · track info off");
        return "Choose a music app";
    }

    /** "Song · Artist", trimmed; "" when nothing is known. */
    static String line(String title, String artist) {
        String t = title == null ? "" : title.trim(), a = artist == null ? "" : artist.trim();
        if (t.isEmpty()) return a;
        return a.isEmpty() ? t : t + " · " + a;
    }

    /** Show the driving strip? Never close to a turn. */
    static boolean showWhileDriving(boolean hasSession, double metresToTurn) {
        return hasSession && !(metresToTurn >= 0 && metresToTurn < HIDE_BEFORE_TURN_METRES);
    }
}
