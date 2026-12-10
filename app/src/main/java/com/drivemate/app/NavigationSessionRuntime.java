package com.drivemate.app;

import android.location.Location;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;

/** Process-local navigation session, retained by NavigationService during a drive.
 * Contains no Activity, View or Context references. Screen recreation can attach
 * new presentation state without a new service-owned session identity.
 *
 * One guidance engine (2.3.11): from the start of a trip to its end, DetachedNavigation is the only place that
 * decides what to say, when to reroute and when the trip has arrived, whether or not a screen is attached. An
 * attached screen only draws the results it publishes (owner request, 1 Dec 2026). */
final class NavigationSessionRuntime {
    /** What an attached screen is told by the engine; always called on the main thread. */
    interface Screen {
        void engineResult(NavigationFixProcessor.Result result);
        void engineRouting(boolean calculating,String message);
        void engineRoute(TomTomApi.Route route);
        void engineOffer(TomTomApi.Route route, GeoMath.Point start, int savingSeconds, boolean faster);
    }
    private volatile Screen screen;
    private volatile boolean routingActive;
    private volatile String routingMessage="";
    synchronized void attachScreen(Screen s){
        screen=s;
        main.post(()->{if(screen==s&&routingActive)s.engineRouting(true,routingMessage);});
    }
    synchronized void detachScreen(Screen s){if(screen==s)screen=null;}
    boolean screenAttached(){return screen!=null;}
    /** A fix that reached the screen directly (tests): handed to the engine too; it ignores ones already seen. */
    void engineFix(Location fix){DetachedNavigation d=detached;if(d!=null&&driving)d.onFix(fix);}
    /** Starts the trip's engine (once). Called when driving starts and whenever a screen goes away. */
    synchronized void startEngine(Context context,Location lastFix,long lastRequest,long lastAttempt,int failures){
        if(!driving||route==null||destination==null)return;
        app=context.getApplicationContext();
        if(detached==null){
            detached=new DetachedNavigation(app,this,lastFix,lastRequest,lastAttempt,failures,null);
            LocationHub.get(app).setEngine(detached);
        }
    }
    private void toScreen(DetachedNavigation owner,java.util.function.Consumer<Screen> call){
        Screen s=screen;if(s==null||!ownsDetached(owner))return;
        main.post(()->{if(screen==s&&ownsDetached(owner))call.accept(s);});
    }
    void publishRouting(DetachedNavigation owner,boolean calculating,String message){
        if(!ownsDetached(owner))return;
        routingActive=calculating;routingMessage=message;
        toScreen(owner,s->s.engineRouting(calculating,message));
    }
    void publishResult(DetachedNavigation owner,NavigationFixProcessor.Result result){toScreen(owner,s->s.engineResult(result));}
    void publishRoute(DetachedNavigation owner,TomTomApi.Route route){toScreen(owner,s->s.engineRoute(route));}
    void publishOffer(DetachedNavigation owner,TomTomApi.Route route,GeoMath.Point start,int saving,boolean faster){toScreen(owner,s->s.engineOffer(route,start,saving,faster));}
    static final class Engines {
        final NavigationPositionEngine position=new NavigationPositionEngine();
        NavigationPositionEngine.Prepared prepare(Location fix){return position.prepare(fix);}
    }
    private volatile Engines engines=new Engines();
    private volatile TomTomApi.Route route;
    private volatile TomTomApi.Destination destination;
    private volatile boolean driving;
    final NavigationSpeechState speechState=new NavigationSpeechState();
    final SpeedChangeAwareness speedChanges=new SpeedChangeAwareness();
    final RouteRoadsideAwareness roadside=new RouteRoadsideAwareness();
    private volatile DetachedNavigation detached;
    private volatile NavigationAudioController audio;
    private Context app;
    private ExecutorService routing=DriveWorkers.serial("dm-session-routing",DriveWorkers.NAVIGATION);
    private final Handler main=new Handler(Looper.getMainLooper());
    private boolean arrived;
    synchronized NavigationAudioController attachAudio(Context context,NavigationAudioController.Readiness listener){
        app=context.getApplicationContext();
        if(audio==null)audio=new NavigationAudioController(app,listener);else audio.setReadiness(listener);
        return audio;
    }
    synchronized ExecutorService routeExecutor(){return routing;}
    synchronized void restartRouting(){routing.shutdownNow();routing=DriveWorkers.serial("dm-session-routing",DriveWorkers.NAVIGATION);}
    synchronized void detach(Context context,Location lastFix,long lastRequest,long lastAttempt,int failures){
        if(!driving||route==null||destination==null)return;
        if(audio!=null)audio.setReadiness(null);
        // Normally already running since the trip started; the engine simply carries on without a screen.
        startEngine(context,lastFix,lastRequest,lastAttempt,failures);
    }
    synchronized boolean ownsDetached(DetachedNavigation owner){return driving&&detached==owner;}
    synchronized boolean submitDetachedRoute(DetachedNavigation owner,Runnable task){
        if(!ownsDetached(owner))return false;
        try{routing.execute(task);return true;}catch(java.util.concurrent.RejectedExecutionException ignored){return false;}
    }
    synchronized void restartDetachedRouting(DetachedNavigation owner){if(ownsDetached(owner))restartRouting();}
    synchronized void stopDetachedSpeech(DetachedNavigation owner){if(ownsDetached(owner)&&audio!=null)audio.stop();}
    synchronized void detachedSpeech(DetachedNavigation owner,String text,int priority){
        if(!ownsDetached(owner)||audio==null||app==null)return;
        android.content.SharedPreferences p=app.getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);
        audio.say(text,priority,Math.max(.1f,Math.min(1f,p.getFloat("speech_volume",.85f))),p.getBoolean("voice_pauses_music",false));
    }
    boolean audioBusy(){NavigationAudioController a=audio;return a!=null&&a.busy();}
    synchronized boolean replaceDetachedRoute(DetachedNavigation owner,TomTomApi.Route old,TomTomApi.Route replacement){
        if(!ownsDetached(owner)||route!=old)return false;route=replacement;return true;
    }
    synchronized void detachedArrived(DetachedNavigation owner){
        if(!ownsDetached(owner))return;
        arrived=true;driving=false;
        if(app!=null)new DriveSettingsRepository(app).forgetTrip();
        main.post(()->{
            synchronized(NavigationSessionRuntime.this){
                if(detached!=owner||!arrived)return;
                removeDetached();new DriveSettingsRepository(app).forgetTrip();
                LocationHub.get(app).unsubscribe();NavigationService.stop(app,NavigationSessionRuntime.this);
                NavigationAudioController finishing=audio;audio=null;
                if(finishing!=null)main.postDelayed(finishing::shutdown,8000);
                routing.shutdownNow();
            }
        });
    }
    synchronized boolean arrived(){return arrived;}
    private void removeDetached(){
        DetachedNavigation old=detached;detached=null;
        if(old!=null){if(app!=null){LocationHub.get(app).clearFallback(old);LocationHub.get(app).clearEngine(old);}old.close();}
    }
    synchronized void dispose(){removeDetached();routing.shutdownNow();if(audio!=null){audio.shutdown();audio=null;}
        if(arrived&&app!=null&&NavigationService.currentRuntime()==this){LocationHub.get(app).unsubscribe();NavigationService.stop(app,this);}
    }
    synchronized void serviceDestroyed(){if(detached!=null&&driving){driving=false;removeDetached();routing.shutdownNow();if(app!=null)LocationHub.get(app).unsubscribe();if(audio!=null){audio.shutdown();audio=null;}}}

    Engines engines(){return engines;}
    /** A recreated screen must re-confirm GPS before publishing live instructions.
     * Old queued worker results hold the old bundle and cannot update this one. */
    synchronized Engines reattach(){
        // The engine keeps the trip (and anything it is saying) across the screen being rebuilt.
        Engines next=new Engines();engines=next;return next;
    }
    void route(TomTomApi.Route route,TomTomApi.Destination destination){this.destination=destination;this.route=route;}
    synchronized void driving(boolean value){driving=value;if(value)arrived=false;}
    boolean driving(){return driving;}
    TomTomApi.Route route(){return route;}
    TomTomApi.Destination destination(){return destination;}
    synchronized void end(){routingActive=false;driving=false;route=null;destination=null;removeDetached();restartRouting();}
}
