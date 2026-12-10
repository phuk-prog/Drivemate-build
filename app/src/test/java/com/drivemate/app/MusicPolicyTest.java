package com.drivemate.app;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

public class MusicPolicyTest {
    @Test public void prefersPlayingSpotify() {
        List<String> p = Arrays.asList("com.google.android.youtube", "com.spotify.music");
        assertEquals(1, MusicPolicy.choose(p, Arrays.asList(true, true)));
        assertEquals(0, MusicPolicy.choose(p, Arrays.asList(true, false)));
        assertEquals(1, MusicPolicy.choose(p, Arrays.asList(false, false)));
        assertEquals(-1, MusicPolicy.choose(Collections.emptyList(), Collections.emptyList()));
    }

    @Test public void choosesTheMusicAppToOpen() {
        List<String> installed = Arrays.asList("com.amazon.mp3", "com.google.android.apps.youtube.music", "x.local.player");
        assertEquals("x.local.player", MusicPolicy.preferred(installed, "x.local.player"));
        assertEquals("com.google.android.apps.youtube.music", MusicPolicy.preferred(installed, "com.spotify.music"));
        assertEquals("com.google.android.apps.youtube.music", MusicPolicy.preferred(installed, null));
        assertEquals("x.local.player", MusicPolicy.preferred(Collections.singletonList("x.local.player"), null));
        assertNull(MusicPolicy.preferred(Collections.emptyList(), "com.spotify.music"));
        assertNull(MusicPolicy.preferred(null, null));
    }

    @Test public void namesKnownAppsAndWordsTheIdleStrip() {
        assertEquals("Spotify", MusicPolicy.knownLabel("com.spotify.music"));
        assertEquals("", MusicPolicy.knownLabel("x.local.player"));
        assertEquals("Open Spotify", MusicPolicy.idleText("Spotify", true));
        assertEquals("Open Spotify · track info off", MusicPolicy.idleText("Spotify", false));
        assertEquals("Choose a music app", MusicPolicy.idleText("", true));
        assertEquals("Choose a music app", MusicPolicy.idleText(null, false));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] app : MusicPolicy.KNOWN_APPS) assertTrue(app[0], seen.add(app[0]));
    }

    @Test public void lineAndTurnHiding() {
        assertEquals("Song · Artist", MusicPolicy.line(" Song ", "Artist"));
        assertEquals("Artist", MusicPolicy.line(null, "Artist"));
        assertEquals("", MusicPolicy.line(null, null));
        assertFalse(MusicPolicy.showWhileDriving(true, 100));
        assertTrue(MusicPolicy.showWhileDriving(true, 400));
        assertTrue(MusicPolicy.showWhileDriving(true, -1));
        assertFalse(MusicPolicy.showWhileDriving(false, 400));
    }
}
