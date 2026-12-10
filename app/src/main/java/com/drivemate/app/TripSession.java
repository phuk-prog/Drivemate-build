package com.drivemate.app;

/**
 * The trip being driven, kept by the app process while the screen is rebuilt (the phone is rotated, or Android
 * recreates the screen while it is in the background). The new screen takes it back and carries on guiding,
 * without a new route, a new preview or "Navigation started" again.
 *
 * Process-wide on purpose: {@link NavigationService} keeps the process alive while navigating. If the process
 * itself is killed the trip is gone, as before — navigation never restarts silently.
 */
final class TripSession {
    /** A kept trip older than this is not resumed (the driver has long since stopped or moved on). */
    static final long MAX_AGE_MS = 10 * 60 * 1000L;

    static final class Saved {
        final TomTomApi.Destination destination;
        final TomTomApi.Route route;
        final long savedAtMs;
        final NavigationSessionRuntime runtime;
        Saved(TomTomApi.Destination destination, TomTomApi.Route route, long savedAtMs) {this(destination,route,savedAtMs,null);}
        Saved(TomTomApi.Destination destination,TomTomApi.Route route,long savedAtMs,NavigationSessionRuntime runtime){
            this.destination=destination;this.route=route;this.savedAtMs=savedAtMs;this.runtime=runtime;
        }
    }

    private static Saved saved;

    private TripSession() { }

    static synchronized void keep(TomTomApi.Destination destination, TomTomApi.Route route, long nowMs) {
        keep(destination,route,nowMs,null);
    }
    static synchronized void keep(TomTomApi.Destination destination,TomTomApi.Route route,long nowMs,NavigationSessionRuntime runtime){
        saved=destination==null||route==null?null:new Saved(destination,route,nowMs,runtime);
    }

    /** The kept trip (once), or null when there is none or it is too old. */
    static synchronized Saved take(long nowMs) {
        Saved s = saved;
        saved = null;
        if(s==null)return null;
        if(s.runtime!=null&&s.runtime.arrived()){s.runtime.dispose();return null;}
        if(s.runtime!=null){
            if(s.runtime.driving()&&NavigationService.currentRuntime()==s.runtime)return s;
            s.runtime.end();s.runtime.dispose();return null;
        }
        return nowMs-s.savedAtMs>=0&&nowMs-s.savedAtMs<=MAX_AGE_MS?s:null;
    }

    static synchronized boolean pending() { return saved != null; }

    static synchronized void clear() { saved = null; }
}
