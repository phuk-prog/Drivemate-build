package com.drivemate.app;
import android.location.Location;

/** Ordered navigation decisions without any dependence on views or Activity lifecycle. */
final class NavigationGuidanceEngine {
    long offRouteSince,matchLostSince;
    int offRouteFixes,lostMatchFixes;
    long lastDepartureAt;
    /** Closest the car has been to the start of a route it is still joining. */
    double nearestStartDistance=Double.NaN;
    boolean confirmedSinceRouteInstall;
    /** The matcher has been confident at least once on this route (after that, normal rules apply). */
    boolean confirmedOnce;
    double observedSpeed;
    int previousInstructionIndex;
    private final ArrivalPolicy arrival=new ArrivalPolicy();
    private Maneuver cachedManeuver;

    static final class Facts {
        final TomTomApi.Route route;
        final TomTomApi.Destination destination;
        final NavigationMatch.State matched;
        final long fixAt;
        final double startDistance,destinationDistance,remaining,roadBearing;
        final float speed,accuracy;
        final boolean hasSpeed;
        Facts(TomTomApi.Route route,TomTomApi.Destination destination,Location fix,NavigationMatch.State matched){
            this.route=route;this.destination=destination;this.matched=matched;fixAt=LocationTime.sampleMillis(fix);
            GeoMath.Point current=new GeoMath.Point(fix.getLatitude(),fix.getLongitude());
            startDistance=GeoMath.distance(current,route.points.get(0));
            destinationDistance=GeoMath.distance(current,destination.point);
            double along=matched.progress.alongMetres;
            remaining=Math.max(0,route.lengthMetres-along);
            roadBearing=route.points.size()<2?Double.NaN:GeoMath.bearingDegrees(
                    route.motionIndex.pointAt(Math.max(0,along-5)),route.motionIndex.pointAt(along+5));
            hasSpeed=fix.hasSpeed();speed=hasSpeed?fix.getSpeed():Float.NaN;
            accuracy=fix.hasAccuracy()?fix.getAccuracy():100f;
        }
    }
    static Facts facts(TomTomApi.Route route,TomTomApi.Destination destination,Location fix,NavigationMatch.State matched){return new Facts(route,destination,fix,matched);}
    /** View-independent instruction wording and junction geometry. One bounded route/index cache. */
    static final class Maneuver {
        final TomTomApi.Route route;final int index;
        final JunctionIntelligence.Kind kind;
        final String glyph,direction,action,road;
        final boolean roundabout;
        final int exit,roundaboutDirection;
        final float[] trace;
        final java.util.List<GeoMath.Point> path;
        Maneuver(TomTomApi.Route route,int index){
            this.route=route;this.index=index;
            TomTomApi.Instruction step=route.instructions.get(index);
            kind=JunctionIntelligence.classify(step.maneuver,step.junctionType);
            glyph=JunctionIntelligence.glyph(step,kind);roundabout="↻".equals(glyph);
            exit=roundabout?JunctionFraming.reportedExit(step.exitNumber):0;
            direction=IntelligentGuidance.direction(step,glyph,exit);
            action=IntelligentGuidance.action(step,glyph,exit);road=IntelligentGuidance.roadLine(action,step);
            roundaboutDirection=roundabout?IntelligentGuidance.roundaboutDirection(step):0;
            double previous=index>0?route.instructionOffsets[index-1]:Double.NEGATIVE_INFINITY;
            double following=index+1<route.instructions.size()?route.instructionOffsets[index+1]:Double.POSITIVE_INFINITY;
            float[] candidate=roundabout?IntelligentGuidance.roundaboutTrace(route.points,step.routeOffsetMetres,previous,following):null;
            java.util.List<GeoMath.Point> full=roundabout?RoundaboutPresentation.path(route,index):java.util.Collections.emptyList();
            float[] complete=RoundaboutPresentation.trace(full);
            trace=complete!=null?complete:IntelligentGuidance.traceAgrees(candidate,roundaboutDirection)?candidate:null;
            path=java.util.Collections.unmodifiableList(new java.util.ArrayList<>(full.isEmpty()
                    ?JunctionIntelligence.path(route.points,step.routeOffsetMetres,previous,following,kind):full));
        }
    }
    Maneuver maneuver(TomTomApi.Route route,int index){
        Maneuver cached=cachedManeuver;
        if(cached!=null&&cached.route==route&&cached.index==index)return cached;
        Maneuver next=new Maneuver(route,index);cachedManeuver=next;return next;
    }
    private static int displayInstruction(Facts f,int next){
        if(next<0)return next;
        TomTomApi.Instruction departure=f.route.instructions.get(next);
        double along=f.matched.progress.alongMetres;
        if(next==0&&next+1<f.route.instructions.size()
                &&("DEPART".equalsIgnoreCase(departure.maneuver)||"DEPARTURE".equalsIgnoreCase(departure.maneuver))
                &&along>=departure.routeOffsetMetres&&along<=departure.routeOffsetMetres+8
                &&f.route.instructionOffsets[next+1]>along)next++;
        return next;
    }
    static final class Departure {
        final boolean joining,reroute,lostMatch,clearAnnouncement;
        Departure(boolean joining,boolean reroute,boolean lostMatch,boolean clearAnnouncement){
            this.joining=joining;this.reroute=reroute;this.lostMatch=lostMatch;this.clearAnnouncement=clearAnnouncement;
        }
    }
    Departure assess(Facts f,Location fix,long now,long lastAttempt,long lastRequest,int failures,boolean routing){
        NavigationMatch.State matched=f.matched;
        if(lastDepartureAt>0&&(now<=lastDepartureAt||now-lastDepartureAt>5000)){
            offRouteSince=matchLostSince=0;offRouteFixes=lostMatchFixes=0;
        }
        lastDepartureAt=now;
        if(matched.confident||matched.reason==NavigationMatch.Reason.POOR_ACCURACY){matchLostSince=0;lostMatchFixes=0;}
        else {if(matchLostSince==0)matchLostSince=now;lostMatchFixes++;}
        boolean joining=RouteJoinPolicy.joining(confirmedSinceRouteInstall,f.accuracy,f.startDistance,matched.progress.offRouteMetres,matched.reason);
        if(RouteJoinPolicy.waitForAccess(joining,f.speed)){offRouteSince=0;offRouteFixes=0;return new Departure(joining,false,false,false);}
        if(joining&&Double.isFinite(f.startDistance)&&(!Double.isFinite(nearestStartDistance)||f.startDistance<nearestStartDistance))nearestStartDistance=f.startDistance;
        // Driving away from the start of a route still being joined (it starts behind the car): that route is
        // wrong for where the car now is, even while the car is still near the route line.
        boolean leaving=ReroutePolicy.leavingJoin(joining,f.speed,f.startDistance,nearestStartDistance);
        boolean off=ReroutePolicy.offRoute(matched.progress.offRouteMetres,f.accuracy);
        double travel=ReroutePolicy.planningBearing(fix.hasBearing(),fix.getBearing(),fix.hasBearingAccuracy(),
                fix.hasBearingAccuracy()?fix.getBearingAccuracyDegrees():0f,f.speed,Double.NaN);
        boolean wrong=f.accuracy>=0&&f.accuracy<=25&&ReroutePolicy.wrongWay(f.roadBearing,travel,f.speed);
        boolean lost=ReroutePolicy.lostMatch(matchLostSince,now,f.speed,f.accuracy,confirmedSinceRouteInstall);
        if(off||leaving||wrong||lost){
            // A lost match already waited for four seconds: do not start a second three-second timer.
            if(offRouteSince==0)offRouteSince=lost?matchLostSince:now;
            offRouteFixes=lost?Math.max(offRouteFixes+1,lostMatchFixes):offRouteFixes+1;
            wrong=wrong||leaving;
            if(ReroutePolicy.confirmed(offRouteSince,now,f.speed,wrong,offRouteFixes,f.accuracy)&&ReroutePolicy.mayRequest(now,lastAttempt,lastRequest,failures)&&!routing){
                offRouteSince=0;offRouteFixes=0;nearestStartDistance=Double.NaN;return new Departure(joining,true,!off,false);
            }
            return new Departure(joining,false,false,false);
        }
        offRouteSince=0;offRouteFixes=0;return new Departure(joining,false,false,true);
    }
    void confirmed(Facts f){
        confirmedSinceRouteInstall=true;
        if(f.matched.reacquired){
            while(previousInstructionIndex<f.route.instructions.size()-1&&f.route.instructionOffsets[previousInstructionIndex]+8<f.matched.progress.alongMetres)previousInstructionIndex++;
        }
    }
    static final class Metrics {
        final double remaining;
        final long seconds;
        final ArrivalPolicy.State arrival;
        Metrics(double remaining,long seconds,ArrivalPolicy.State arrival){this.remaining=remaining;this.seconds=seconds;this.arrival=arrival;}
    }
    private static double updatedSpeed(double old,Facts f){return f.hasSpeed&&f.speed>=3?(old==0?f.speed:.88*old+.12*f.speed):old;}
    private static Metrics calculateMetrics(Facts f,long now,ArrivalPolicy arrival){
        ArrivalPolicy.State state=arrival.observe(f.destinationDistance,f.remaining,f.matched.progress.offRouteMetres,
                f.accuracy,f.hasSpeed?f.speed:Float.POSITIVE_INFINITY,f.fixAt,now);
        return new Metrics(f.remaining,f.route.remainingSeconds(f.matched.progress.alongMetres),state);
    }
    Metrics metrics(Facts f,long now){
        observedSpeed=updatedSpeed(observedSpeed,f);return calculateMetrics(f,now,arrival);
    }
    int nextInstruction(NavigationPositionEngine position,Facts f){
        int next=position.instruction(f.route.instructionOffsets,f.matched.progress.alongMetres,previousInstructionIndex);
        if(next<0)return next;
        previousInstructionIndex=next;
        return displayInstruction(f,next);
    }
    void resetArrival(){arrival.reset();}
}
