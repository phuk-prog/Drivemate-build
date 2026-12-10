package com.drivemate.app;

import android.content.Context;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

/**
 * The phone's position, owned by the app process rather than by the screen.
 *
 * GPS, fused and network updates are registered here, on DriveMate's own "dm-location" thread, and handed to
 * whichever screen is attached on the main thread. The registration outlives the screen: when the screen is
 * rebuilt (the phone is rotated, or Android recreates it in the background) the GPS stays locked, and the new
 * screen gets the latest fix straight away instead of waiting for a fresh one. While a route is driven,
 * {@link NavigationService} keeps the process — and so this hub — running.
 */
final class LocationHub {
    /** The screen side: called on the main thread. */
    interface Sink {
        void onFix(Location fix);
        /** Optional pure preparation on the location worker; returned action runs on main. */
        default Runnable prepareFix(Location fix){return ()->onFix(fix);}
        /** Only a non-UI service sink may receive its delivery directly on the GPS worker. */
        default boolean directDelivery(){return false;}
        void onSatellites(int used, int l5);
        void onProviderDisabled(String provider);
    }

    static final int REQUESTED = 1, FUSED = 2, GPS = 4;
    /** A fix younger than this is handed to a newly attached screen at once. */
    static final long REPLAY_FRESH_MS = 3000;

    private static LocationHub instance;

    static synchronized LocationHub get(Context context) {
        if (instance == null) instance = new LocationHub(context.getApplicationContext());
        return instance;
    }

    private final LocationManager manager;
    private final Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Sink sink;
    private volatile Sink fallback;
    private Sink target(){Sink current=sink;return current!=null?current:fallback;}
    void setFallback(Sink value){fallback=value;}
    void clearFallback(Sink value){if(fallback==value)fallback=null;}
    /** The trip's guidance engine: gets every fix whether or not a screen is attached (it runs on its own thread). */
    private volatile Sink engine;
    void setEngine(Sink value){engine=value;}
    void clearEngine(Sink value){if(engine==value)engine=null;}
    private volatile Location last;
    private int flags;
    private boolean subscribed, navigating;
    /** Drive lab only: no real provider is registered; positions come solely from the scripted drive. */
    private static volatile boolean testFeedOnly;

    /**
     * Drive lab only: stop listening to the device's own location providers, so scripted fixes are the only
     * positions the app sees (an emulator's GPS is elsewhere and on its own clock). Never used by the app.
     */
    static void useTestFeedOnly(Context context) {
        LocationHub hub = get(context);
        synchronized (hub) { hub.unsubscribe(); testFeedOnly = true; hub.last=null; hub.lastPosted=null; }
    }

    /** Instrumented drive lab: exercise the same worker preparation and ordered delivery as real GPS. */
    void submitTestFix(Location fix,Runnable done){
        if(!testFeedOnly)throw new IllegalStateException("Not in test-feed mode");
        Location copy=new Location(fix);
        worker.post(()->{try{listener.onLocationChanged(copy);}finally{main.post(done);}});
    }

    private LocationHub(Context context) {
        manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        HandlerThread thread = new HandlerThread("dm-location", android.os.Process.THREAD_PRIORITY_FOREGROUND);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    LocationManager manager() { return manager; }

    /** Attach the screen; it gets the latest fix at once if it is fresh. */
    void attach(Sink s) {
        sink = s;
        Location fix = last;
        if (fresh(fix,REPLAY_FRESH_MS))
            main.post(() -> { if (sink == s&&fresh(fix,REPLAY_FRESH_MS)) s.onFix(new Location(fix)); });
    }

    /** Detach the screen. Updates keep running if subscribed (a rebuilt screen re-attaches). */
    void detach(Sink s) { if (sink == s) sink = null; }

    Location lastFix() { Location fix=last;return fix==null?null:new Location(fix); }
    private static LocationDeliveryPolicy.Stamp stamp(Location fix){return new LocationDeliveryPolicy.Stamp(fix.getTime(),fix.getElapsedRealtimeNanos());}
    private static boolean fresh(Location fix,long maxAge){
        return fix!=null&&LocationDeliveryPolicy.coordinates(fix.getLatitude(),fix.getLongitude())
                &&LocationDeliveryPolicy.fresh(stamp(fix),System.currentTimeMillis(),android.os.SystemClock.elapsedRealtimeNanos(),maxAge);
    }

    synchronized boolean subscribed() { return subscribed; }

    /**
     * Register for updates at the rate for this mode. Already registered for the same mode: nothing changes.
     * @return {@link #REQUESTED}, {@link #FUSED}, {@link #GPS} flags; 0 when no provider is on
     * @throws SecurityException without location permission (the caller checks it first and reports it)
     */
    private boolean fusedRegistered,gpsRegistered,networkRegistered,gnssRegistered;
    private long interval,networkInterval,subscribedAt,recoveryAttempt=-1,networkAttempt=-1;
    private float distance;
    private void updateFlags(){flags=(fusedRegistered||gpsRegistered||networkRegistered?REQUESTED:0)|(fusedRegistered?FUSED:0)|(gpsRegistered?GPS:0);}
    @android.annotation.SuppressLint("MissingPermission")
    private synchronized void registerAvailable(boolean networkNeeded){
        if(testFeedOnly||manager==null)return;
        if(!fusedRegistered&&Build.VERSION.SDK_INT>=Build.VERSION_CODES.S){
            try{if(manager.hasProvider(LocationManager.FUSED_PROVIDER)&&manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)){
                LocationRequest request=new LocationRequest.Builder(interval).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateIntervalMillis(interval).setMinUpdateDistanceMeters(distance).build();
                manager.requestLocationUpdates(LocationManager.FUSED_PROVIDER,request,worker::post,listener);fusedRegistered=true;
            }}catch(IllegalArgumentException unsupported){} // Other providers remain independently usable.
        }
        if(!gpsRegistered){try{if(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)){
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,interval,distance,listener,worker.getLooper());gpsRegistered=true;
            if(!gnssRegistered){manager.registerGnssStatusCallback(gnss,worker);gnssRegistered=true;}
        }}catch(IllegalArgumentException unsupported){}}
        if(!networkRegistered&&(networkNeeded||!fusedRegistered)){
            try{if(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)){
                manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER,networkInterval,distance,listener,worker.getLooper());networkRegistered=true;
            }}catch(IllegalArgumentException unsupported){}
        }
        updateFlags();
    }
    private final Runnable recoverProviders=new Runnable(){@Override public void run(){
        synchronized(LocationHub.this){
            if(!subscribed||testFeedOnly)return;
            long now=android.os.SystemClock.elapsedRealtime();
            Location fix=last;
            long age=fix!=null&&fix.hasAccuracy()&&Float.isFinite(fix.getAccuracy())&&fix.getAccuracy()>=0&&fix.getAccuracy()<=LocationThresholds.GOOD_ACCURACY_METRES?LocationTime.ageMillis(fix):Long.MAX_VALUE;
            boolean stalled=ProviderRecoveryPolicy.networkNeeded(now,subscribedAt,age);
            if(ProviderRecoveryPolicy.retry(now,recoveryAttempt)||stalled&&!networkRegistered&&ProviderRecoveryPolicy.retry(now,networkAttempt)){
                recoveryAttempt=now;if(stalled)networkAttempt=now;
                try{registerAvailable(stalled);}
                catch(SecurityException revoked){unsubscribe();return;}
            }
            worker.postDelayed(this,ProviderRecoveryPolicy.CHECK_MS);
        }
    }};
    @android.annotation.SuppressLint("MissingPermission")
    synchronized int subscribe(boolean navigatingMode,long intervalMs,float minDistance,long networkIntervalMs){
        if(manager==null)return 0;
        if(subscribed&&navigating==navigatingMode)return flags;
        if(subscribed)unsubscribe();
        interval=intervalMs;distance=minDistance;networkInterval=networkIntervalMs;
        navigating=navigatingMode;subscribedAt=android.os.SystemClock.elapsedRealtime();recoveryAttempt=networkAttempt=-1;
        if(testFeedOnly){subscribed=true;flags=REQUESTED|GPS;return flags;}
        try{registerAvailable(false);}catch(SecurityException revoked){unsubscribe();throw revoked;}
        subscribed=(flags&REQUESTED)!=0;
        if(subscribed){worker.removeCallbacks(recoverProviders);worker.postDelayed(recoverProviders,ProviderRecoveryPolicy.CHECK_MS);}
        return flags;
    }

    synchronized void unsubscribe() {
        if (manager == null) return;
        worker.removeCallbacks(recoverProviders);
        if (testFeedOnly) { subscribed = false; flags = 0; return; }
        try {
            manager.removeUpdates(listener);
            manager.unregisterGnssStatusCallback(gnss);
        } catch (SecurityException ignored) {
            // Permission revoked: nothing is registered any more.
        }
        subscribed = false;
        fusedRegistered=gpsRegistered=networkRegistered=gnssRegistered=false;
        flags = 0;
    }

    /** Last delivered measurement identity; monotonic provider time survives wall-clock changes. */
    private volatile LocationDeliveryPolicy.Stamp lastPosted;
    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location fix) {
            if (!fresh(fix,LocationThresholds.MAX_NAVIGATION_FIX_AGE_MS)) return;
            // Fused and GPS are both on, so the same satellite fix often arrives twice. Only a newer fix goes to the
            // main thread, which runs matching, guidance and the camera for each one.
            LocationDeliveryPolicy.Stamp next=stamp(fix);
            if (!LocationDeliveryPolicy.newer(lastPosted,next)) return;
            lastPosted=next;
            final Location snapshot = new Location(fix);
            last = new Location(snapshot);
            final Sink target = target();
            if(target!=null){
                Runnable delivery;
                final Location screenFix=new Location(snapshot);
                try{delivery=target.prepareFix(screenFix);}catch(RuntimeException failure){delivery=()->target.onFix(new Location(snapshot));}
                final Runnable ready=delivery;
                if(target.directDelivery()){if(target()==target&&fresh(snapshot,LocationThresholds.MAX_NAVIGATION_FIX_AGE_MS))ready.run();}
                else main.post(() -> { if(target()==target&&fresh(snapshot,LocationThresholds.MAX_NAVIGATION_FIX_AGE_MS))ready.run(); });
            }
            final Sink trip = engine;
            if(trip!=null&&trip!=target)trip.onFix(new Location(snapshot));
        }
        @Override public void onProviderDisabled(String provider) {
            synchronized(LocationHub.this){
                if(LocationManager.FUSED_PROVIDER.equals(provider))fusedRegistered=false;
                if(LocationManager.GPS_PROVIDER.equals(provider))gpsRegistered=false;
                if(LocationManager.NETWORK_PROVIDER.equals(provider))networkRegistered=false;
                updateFlags();recoveryAttempt=-1;
            }
            main.post(() -> { Sink s = target(); if (s != null) s.onProviderDisabled(provider); });
        }
        @Override public void onProviderEnabled(String provider) {
            synchronized(LocationHub.this){recoveryAttempt=-1;}
        }
        @Override @SuppressWarnings("deprecation")
        public void onStatusChanged(String provider, int status, Bundle extras) { }
    };

    private final GnssStatus.Callback gnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            int used = 0, l5 = 0;
            for (int i = 0; i < status.getSatelliteCount(); i++) {
                if (!status.usedInFix(i)) continue;
                used++;
                if (status.hasCarrierFrequencyHz(i) && GnssBands.isL5(status.getCarrierFrequencyHz(i))) l5++;
            }
            final int u = used, l = l5;
            main.post(() -> { Sink s = target(); if (s != null) s.onSatellites(u, l); });
        }
    };
}
