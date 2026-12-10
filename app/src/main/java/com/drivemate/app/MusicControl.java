package com.drivemate.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Controls whatever music app is playing (Spotify, YouTube Music, podcasts) through
 * Android media sessions: track, artist, play/pause, next, previous. Needs the
 * driver to grant notification access once; without it everything stays hidden.
 */
final class MusicControl {
    private final Context app;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaSessionManager sessions;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;
    private MediaController current;
    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { main.post(changed); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { main.post(changed); }
        @Override public void onSessionDestroyed() { main.post(() -> pick(null)); }
    };

    MusicControl(Context context, Runnable changed) {
        app = context.getApplicationContext();
        this.changed = changed;
        start();
    }

    static boolean accessGranted(Context c) {
        String enabled = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(c.getPackageName() + "/");
    }

    /** Opens Android's notification-access screen so the driver can allow music control. */
    static Intent accessIntent() { return new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS); }

    /** (Re)connect: call after the driver returns from the access screen. */
    void start() {
        if (!accessGranted(app) || sessionsListener != null) { main.post(changed); return; }
        try {
            sessions = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            ComponentName listener = new ComponentName(app, MusicListenerService.class);
            sessionsListener = this::pick;
            sessions.addOnActiveSessionsChangedListener(sessionsListener, listener, main);
            pick(sessions.getActiveSessions(listener));
        } catch (SecurityException | NullPointerException noAccess) {
            sessionsListener = null;
            main.post(changed);
        }
    }

    private void pick(List<MediaController> list) {
        if (list == null) {
            try { list = sessions == null ? null : sessions.getActiveSessions(new ComponentName(app, MusicListenerService.class)); }
            catch (SecurityException e) { list = null; }
        }
        List<MediaController> all = list == null ? Collections.emptyList() : list;
        List<String> packages = new ArrayList<>();
        List<Boolean> playing = new ArrayList<>();
        for (MediaController c : all) {
            packages.add(c.getPackageName());
            PlaybackState s = c.getPlaybackState();
            playing.add(s != null && s.getState() == PlaybackState.STATE_PLAYING);
        }
        int index = MusicPolicy.choose(packages, playing);
        MediaController next = index < 0 ? null : all.get(index);
        if (current != null && (next == null || !next.getSessionToken().equals(current.getSessionToken())))
            current.unregisterCallback(callback);
        if (next != null && (current == null || !next.getSessionToken().equals(current.getSessionToken())))
            next.registerCallback(callback, main);
        current = next;
        main.post(changed);
    }

    boolean hasSession() { return current != null; }

    boolean playing() {
        PlaybackState s = current == null ? null : current.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    String line() {
        MediaMetadata m = current == null ? null : current.getMetadata();
        if (m == null) return "";
        return MusicPolicy.line(m.getString(MediaMetadata.METADATA_KEY_TITLE), m.getString(MediaMetadata.METADATA_KEY_ARTIST));
    }

    /** Cover art of the current track if the player shares it, else null. */
    android.graphics.Bitmap art() {
        MediaMetadata m = current == null ? null : current.getMetadata();
        if (m == null) return null;
        android.graphics.Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        return b;
    }

    String appName() {
        if (current == null) return "";
        String known = MusicPolicy.knownLabel(current.getPackageName());
        if (!known.isEmpty()) return known;
        try {
            return app.getPackageManager().getApplicationLabel(
                    app.getPackageManager().getApplicationInfo(current.getPackageName(), 0)).toString();
        } catch (Exception e) { return ""; }
    }

    void playPause() {
        if (current == null) return;
        if (playing()) current.getTransportControls().pause(); else current.getTransportControls().play();
    }

    void next() { if (current != null) current.getTransportControls().skipToNext(); }

    void previous() { if (current != null) current.getTransportControls().skipToPrevious(); }

    private static final String PREFS = "drivemate_music", SAVED_APP = "music_app";

    /** Installed music apps as {package, label}: the ones we know by name first, then any other music player. */
    List<String[]> installedApps() {
        android.content.pm.PackageManager pm = app.getPackageManager();
        List<String[]> found = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (String[] known : MusicPolicy.KNOWN_APPS)
            if (pm.getLaunchIntentForPackage(known[0]) != null) { found.add(new String[]{known[0], known[1]}); seen.add(known[0]); }
        try {
            Intent music = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC);
            for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(music, 0)) {
                String pkg = r.activityInfo.packageName;
                if (pkg.equals(app.getPackageName()) || seen.contains(pkg)) continue;
                found.add(new String[]{pkg, String.valueOf(r.loadLabel(pm))});
                seen.add(pkg);
            }
        } catch (RuntimeException ignored) { }
        return found;
    }

    private android.content.SharedPreferences prefs() { return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    /** The app the driver chose, or null when they have not chosen one. */
    String savedApp() { return prefs().getString(SAVED_APP, null); }

    void saveApp(String pkg) { prefs().edit().putString(SAVED_APP, pkg).apply(); main.post(changed); }

    /** The package the idle strip opens: the saved choice if installed, else the best installed player; null if none. */
    String preferredApp() {
        List<String> pkgs = new ArrayList<>();
        for (String[] a : installedApps()) pkgs.add(a[0]);
        return MusicPolicy.preferred(pkgs, savedApp());
    }

    String labelFor(String pkg) {
        if (pkg == null) return "";
        String known = MusicPolicy.knownLabel(pkg);
        if (!known.isEmpty()) return known;
        for (String[] a : installedApps()) if (a[0].equals(pkg)) return a[1];
        return "";
    }

    /** Open a music app; false when it cannot be launched. */
    boolean openApp(Context c, String pkg) {
        if (pkg == null) return false;
        Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return false;
        c.startActivity(i);
        return true;
    }

    /** Open the app that is playing right now. */
    boolean openCurrent(Context c) { return current != null && openApp(c, current.getPackageName()); }

    /**
     * Send a media key (play, pause, next, previous) to whatever player Android treats as active. This works
     * without notification access, so the buttons are useful even before track info is switched on.
     */
    void key(int keyCode) {
        android.media.AudioManager audio = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return;
        audio.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode));
        audio.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode));
    }

    void release() {
        if (current != null) current.unregisterCallback(callback);
        current = null;
        if (sessions != null && sessionsListener != null) sessions.removeOnActiveSessionsChangedListener(sessionsListener);
        sessionsListener = null;
    }
}
