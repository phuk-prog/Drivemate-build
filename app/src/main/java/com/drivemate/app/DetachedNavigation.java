package com.drivemate.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

/** The trip's one guidance engine (2.3.11): runs from the start of a trip to its end, with or without a screen.
 * Every driving decision (speech, rerouting, arrival) is made here on this ordered worker and each result is
 * published to an attached screen, which only draws it. No View or Activity is retained. */
final class DetachedNavigation implements LocationHub.Sink {
    private final Context app;
    private final NavigationSessionRuntime runtime;
    private final HandlerThread thread=new HandlerThread("dm-detached-guidance",android.os.Process.THREAD_PRIORITY_FOREGROUND);
    private final Handler worker;
    private final SharedPreferences prefs;
    private final NavigationPositionEngine position=new NavigationPositionEngine();
    private volatile NavigationFixProcessor processor;
    NavigationFixProcessor currentProcessor(){return processor;}
    private final java.util.concurrent.atomic.AtomicReference<Location> pendingFix=new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean drainScheduled=new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean closed;
    private volatile Location last;
    private TomTomApi.Route route;
    private TomTomApi.Destination destination;
    private boolean confirmed,lost,routing;
    private int movedRetries;
    /** Route offset of the straight-on lane advice last spoken (once per junction). */
    private double spokenStraightAt=Double.NaN;
    /** Recent direction of travel from the track, for planning when a fix has no usable bearing. */
    private GeoMath.Point trackAnchor;private long trackAnchorAt,trackBearingAt;private double trackBearing=Double.NaN;
    private long lastAttempt,lastRequest;
    private int failures,routeRequest;
    DetachedNavigation(Context context,NavigationSessionRuntime runtime,Location lastFix,long lastRequest,long lastAttempt,int failures,NavigationFixProcessor existing){
        app=context.getApplicationContext();this.runtime=runtime;
        prefs=app.getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);
        route=runtime.route();destination=runtime.destination();
        this.lastRequest=lastRequest>0?lastRequest:SystemClock.elapsedRealtime();this.lastAttempt=lastAttempt;this.failures=failures;
        processor=existing!=null&&existing.matches(route,destination)?existing:new NavigationFixProcessor(route,destination);
        if(lastFix!=null){last=new Location(lastFix);position.accept(NavigationPositionEngine.sample(last),android.os.Build.VERSION.SDK_INT>=31?last.isMock():last.isFromMockProvider(),null);}
        thread.start();worker=new Handler(thread.getLooper());worker.postDelayed(watchdog,5000);
    }
    private boolean valid(){return !closed&&runtime.ownsDetached(this);}
    private int mode(){return prefs.contains("voice_mode_v2")?Math.max(0,Math.min(3,prefs.getInt("voice_mode_v2",1))):DrivingVoicePolicy.fromLegacy(prefs.getInt("speech_mode",1),prefs.getBoolean("voice",true));}
    private void say(String text,int priority){if(valid()&&mode()!=DrivingVoicePolicy.SILENT)runtime.detachedSpeech(this,text,priority);}
    private void suspend(){if(confirmed){confirmed=false;runtime.stopDetachedSpeech(this);}processor.resetArrival();runtime.speedChanges.clearEntry();}
    private final Runnable watchdog=new Runnable(){public void run(){
        if(!valid())return;
        Location fix=last;
        if(fix!=null&&LocationTime.ageMillis(fix)>LocationThresholds.GPS_LOST_AFTER_MS&&!lost){
            lost=true;suspend();say("GPS signal lost. Waiting for location.",VoiceQueue.STATUS);
        }
        worker.postDelayed(this,5000);
    }};
    @Override public boolean directDelivery(){return true;}
    /** Time of the newest fix queued: a fix can arrive twice (location hub and screen); only newer ones count. */
    private final java.util.concurrent.atomic.AtomicLong queuedTime=new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE);
    @Override public void onFix(Location fix){
        if(closed||!LocationTime.freshForRouting(fix))return;
        long t=LocationTime.sampleMillis(fix),seen;
        do{seen=queuedTime.get();if(t<=seen)return;}while(!queuedTime.compareAndSet(seen,t));
        pendingFix.set(new Location(fix));scheduleDrain();
    }
    private void scheduleDrain(){
        if(!closed&&drainScheduled.compareAndSet(false,true))worker.post(()->{
            try{Location fix=pendingFix.getAndSet(null);if(fix!=null)process(fix);}
            finally{drainScheduled.set(false);if(pendingFix.get()!=null)scheduleDrain();}
        });
    }
    @Override public void onSatellites(int used,int l5){}
    @Override public void onProviderDisabled(String provider){if(!closed&&android.location.LocationManager.GPS_PROVIDER.equals(provider))worker.post(()->{if(valid()){suspend();}});}
    private void updateTrack(Location fix){
        if(fix.hasAccuracy()&&fix.getAccuracy()>30)return;
        GeoMath.Point p=new GeoMath.Point(fix.getLatitude(),fix.getLongitude());long t=LocationTime.sampleMillis(fix);
        if(trackAnchor==null||t-trackAnchorAt>15000||t<trackAnchorAt){trackAnchor=p;trackAnchorAt=t;return;}
        if(GeoMath.distance(trackAnchor,p)>=25){trackBearing=GeoMath.bearingDegrees(trackAnchor,p);trackBearingAt=t;trackAnchor=p;trackAnchorAt=t;}
    }
    private void process(Location fix){
        // The screen may have installed a route (trip start, a route the driver chose): carry on with that one.
        TomTomApi.Route shared=runtime.route();
        if(shared!=null&&shared!=route&&runtime.destination()!=null){
            route=shared;destination=runtime.destination();processor=new NavigationFixProcessor(route,destination);
            confirmed=false;routing=false;routeRequest++;movedRetries=0;spokenStraightAt=Double.NaN;
        }
        if(!valid()||route==null||destination==null||route.points.size()<2)return;
        long wall=System.currentTimeMillis(),now=SystemClock.elapsedRealtime();
        float accuracy=fix.hasAccuracy()?fix.getAccuracy():101f;
        if(!LocationTime.freshForRouting(fix))return;
        if(!position.accept(NavigationPositionEngine.sample(fix),android.os.Build.VERSION.SDK_INT>=31?fix.isMock():fix.isFromMockProvider(),null).accepted)return;
        last=fix;updateTrack(fix);
        if(!LocationTime.fresh(fix,10000)){suspend();return;}
        if(lost){lost=false;say("GPS signal restored.",VoiceQueue.STATUS);}
        NavigationFixProcessor.Result result=processor.evaluate(fix,now,wall,lastAttempt,lastRequest,failures,routing);
        // An arrival is published only after "You have arrived" is queued (the screen then ends the trip).
        boolean arrivedNow=result.metrics!=null&&result.metrics.arrival==ArrivalPolicy.State.ARRIVED;
        if(!arrivedNow)runtime.publishResult(this,result);
        if(result.stale){suspend();return;}
        NavigationMatch.State matched=result.match;
        if(matched==null||matched.reason==NavigationMatch.Reason.DUPLICATE)return;
        NavigationGuidanceEngine.Facts facts=result.facts;
        NavigationGuidanceEngine.Departure departure=result.departure;
        if(departure.reroute){suspend();requestRoute(fix,departure.lostMatch);return;}
        // metrics is set when the position is accepted (confident, or carrying on straight after a reroute).
        if(result.metrics==null){suspend();return;}
        confirmed=true;
        if(matched.reacquired)runtime.speechState.resetTurns();
        NavigationGuidanceEngine.Metrics metrics=result.metrics;
        if(metrics.arrival==ArrivalPolicy.State.ARRIVED){
            say("You have arrived at your destination.",VoiceQueue.INFO);
            // With a screen, it ends the trip itself (arrival panel) from the published result.
            if(runtime.screenAttached())runtime.publishResult(this,result);else runtime.detachedArrived(this);
            return;
        }
        if(now-lastRequest>300000&&metrics.remaining>1500&&!routing)requestRoute(fix,false);
        int next=result.instruction;
        double along=matched.progress.alongMetres;
        double until=next<0?Double.POSITIVE_INFINITY:Math.max(0,route.instructionOffsets[next]-along);
        RoadGuidanceSnapshot roads=result.roads;
        boolean metric=prefs.getBoolean("metric_units",false);
        int voice=mode();
        if(next>=0){
            NavigationGuidanceEngine.Maneuver maneuver=result.maneuver;
            String following=followingVoice(next,facts.speed,metric);
            switch(runtime.speechState.turn(next,until,facts.speed,voice,roads.lanePrompt)){
                case NOW:say(IntelligentGuidance.voice(maneuver.direction,until,metric,true,"",following),VoiceQueue.URGENT);break;
                case APPROACH:say(IntelligentGuidance.voice(maneuver.direction,until,metric,false,roads.lanePrompt,following),VoiceQueue.TURN);break;
                case EARLY:say(IntelligentGuidance.voice(maneuver.direction,until,metric,until<=30,roads.lanePrompt,""),VoiceQueue.TURN);break;
                case LANE:say(IntelligentGuidance.voice(maneuver.direction,until,metric,false,roads.lanePrompt,""),VoiceQueue.TURN);break;
                case REASSURE:say("Continue along the highlighted route for "+NavigationUnits.spokenDistance(until,metric),VoiceQueue.INFO);break;
                default:break;
            }
        }
        // Straight-on lane advice, once per junction, away from the next turn's own instructions.
        if(roads.straightLanes!=null&&!roads.straightPrompt.isEmpty()&&roads.straightLanes.end!=spokenStraightAt&&voice!=DrivingVoicePolicy.SILENT&&until>150&&!runtime.audioBusy()){
            spokenStraightAt=roads.straightLanes.end;say(roads.straightPrompt+".",VoiceQueue.TURN);
        }
        if(!runtime.audioBusy()&&prefs.getBoolean("all_voice_warnings",true)){
            // Same decisions as the navigation screen (DriveAnnouncements).
            String say;
            if(prefs.getBoolean("speed_voice_alerts",true)&&(say=DriveAnnouncements.speedCheck(roads.limit!=null&&fix.hasSpeed()&&RouteIntelligence.overspeed(fix.getSpeed(),roads.limit,prefs.getInt("speed_tolerance_mph",5)),until,now,runtime.speechState))!=null)say(say,VoiceQueue.INFO);
            if(prefs.getBoolean("advance_speed_voice",true)&&(say=DriveAnnouncements.speedChange(roads,along,until,metric,runtime.speedChanges))!=null)say(say,VoiceQueue.INFO);
            if(prefs.getBoolean("hazard_voice_alerts",true)){
                if((say=DriveAnnouncements.roadside(roads,along,until,fix.hasSpeed()?fix.getSpeed():0f,metric,runtime.roadside))!=null)say(say,VoiceQueue.INFO);
                if((say=DriveAnnouncements.traffic(roads,along,until,now,runtime.speechState))!=null)say(say,VoiceQueue.INFO);
            }
        }
    }
    /** "then turn left in 50 yards" when the next manoeuvre follows closely (same rule the screen used). */
    private String followingVoice(int next,float speed,boolean metric){
        if(next+1>=route.instructions.size())return "";
        TomTomApi.Instruction step=route.instructions.get(next),after=route.instructions.get(next+1);
        double gap=Math.max(0,after.routeOffsetMetres-step.routeOffsetMetres);
        if(!IntelligentGuidance.closeFollowing(gap,speed)
                || JunctionIntelligence.roundabout(JunctionIntelligence.classify(step.maneuver,step.junctionType))
                && "ROUNDABOUT_EXIT".equals(after.maneuver))return "";
        String glyph=JunctionIntelligence.glyph(after,JunctionIntelligence.classify(after.maneuver,after.junctionType));
        int exit="↻".equals(glyph)?JunctionFraming.reportedExit(after.exitNumber):0;
        return IntelligentGuidance.direction(after,glyph,exit)+" in "+NavigationUnits.spokenDistance(gap,metric);
    }
    private void requestRoute(Location fix,boolean lostMatch){
        if(routing||!valid())return;
        final boolean recovery=lostMatch||!confirmed;
        routing=true;lastAttempt=lastRequest=SystemClock.elapsedRealtime();final int ticket=++routeRequest;
        if(recovery){
            say("Recalculating route.",VoiceQueue.STATUS);
            runtime.publishRouting(this,true,"Finding a route from your current position");
        }
        worker.postDelayed(()->{
            if(valid()&&routing&&routeRequest==ticket){
                routeRequest++;routing=false;failures++;runtime.restartDetachedRouting(this);
                if(recovery)recoveryFailed(false);
            }
        },recovery?ReroutePolicy.RECOVERY_TIMEOUT_MS:90000);
        TomTomApi.Route old=route;TomTomApi.Destination target=destination;
        double track=Double.isFinite(trackBearing)&&LocationTime.sampleMillis(fix)-trackBearingAt<=10000?trackBearing:Double.NaN;
        double bearing=ReroutePolicy.planningBearing(fix.hasBearing(),fix.getBearing(),fix.hasBearingAccuracy(),fix.hasBearingAccuracy()?fix.getBearingAccuracyDegrees():0f,
                fix.hasSpeed()?fix.getSpeed():Float.NaN,track);
        // Planned from where the car will be when the answer arrives, so the route does not begin behind it.
        GeoMath.Point start=RerouteStart.ahead(new GeoMath.Point(fix.getLatitude(),fix.getLongitude()),bearing,fix.hasSpeed()?fix.getSpeed():0);
        if(!runtime.submitDetachedRoute(this,()->{
            try{
                TomTomApi.Route candidate=SessionRouting.calculate(app,start,target.point,bearing);
                worker.post(()->{if(routeRequest==ticket)install(old,candidate,start,lostMatch,recovery);});
            }catch(Throwable error){
                final boolean coverage=error instanceof DmTileEngine.CoverageException||String.valueOf(error.getMessage()).contains("regional coverage");
                worker.post(()->{if(valid()&&routeRequest==ticket){routing=false;failures++;if(recovery)recoveryFailed(coverage);}});}
        })){routing=false;failures++;if(recovery)recoveryFailed(false);}
    }
    /** Screen message prefix for "no route can be found from here" (the card shows NO ROUTE FROM HERE). */
    static final String NO_ROUTE="No route from here";
    private void recoveryFailed(boolean outsideCoverage){
        runtime.publishRouting(this,false,NO_ROUTE+(outsideCoverage?" · outside the offline map area":"")+" · follow road signs · retrying");
        // Said on the first failure and then every third, not on every retry.
        if(failures==1||failures%3==0)
            say(failures==1?"I can't find a route from here. Follow the road signs."
                    :"Still looking for a route. Follow the road signs.",VoiceQueue.STATUS);
    }
    private void install(TomTomApi.Route old,TomTomApi.Route candidate,GeoMath.Point start,boolean lostMatch,boolean recovery){
        routing=false;
        if(recovery)runtime.publishRouting(this,false,"Checking updated route");
        if(!valid()||route!=old||last==null||NavigationStartPolicy.previewOnly(candidate.provider))return;
        Location fix=last;
        if(!LocationTime.freshForRouting(fix)||!LocationTime.fresh(fix,15000))return;
        SessionRouting.Decision decision=SessionRouting.assess(false,true,old,candidate,start,fix,lostMatch,prefs.getInt("reroute_mode",1),System.currentTimeMillis());
        switch(decision.kind){
            case MOVED:
                // The car drove past where the route was planned from: plan again at once (twice at most).
                if(movedRetries<2){movedRetries++;requestRoute(fix,lostMatch);}
                return;
            case OFFER_FASTER:case OFFER_UNVERIFIED:
                // A choice for the driver: only offered when a screen can show it (it installs the chosen one).
                runtime.publishOffer(this,candidate,start,decision.saving,decision.kind==SessionRouting.Kind.OFFER_FASTER);
                return;
            case INSTALL:break;
            default:return;
        }
        candidate.fromReroute=true;
        if(!runtime.replaceDetachedRoute(this,old,candidate))return;
        route=candidate;processor=new NavigationFixProcessor(candidate,destination);movedRetries=0;spokenStraightAt=Double.NaN;
        runtime.speedChanges.reset();runtime.roadside.reset();runtime.speechState.reset();confirmed=false;failures=0;
        runtime.publishRouting(this,false,"Route updated");
        runtime.publishRoute(this,candidate);
    }
    void close(){closed=true;pendingFix.set(null);worker.removeCallbacksAndMessages(null);thread.quitSafely();}
}
