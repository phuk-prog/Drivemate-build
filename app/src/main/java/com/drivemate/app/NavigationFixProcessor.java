package com.drivemate.app;

import android.location.Location;

/** Single ordered guidance decision pipeline, usable with or without a screen. */
final class NavigationFixProcessor {
    private final NavigationPositionEngine position=new NavigationPositionEngine();
    private final NavigationGuidanceEngine guidance=new NavigationGuidanceEngine();
    private final TomTomApi.Route route;
    private final TomTomApi.Destination destination;
    private CurrentRoad currentRoad;
    NavigationFixProcessor(TomTomApi.Route route,TomTomApi.Destination destination){
        this.route=route;this.destination=destination;position.installRoute(route,destination);
        // A reroute was planned from the car while driving: no "join the route" stage, guidance carries on.
        if(route.fromReroute)guidance.confirmedSinceRouteInstall=true;
    }
    boolean matches(TomTomApi.Route r,TomTomApi.Destination d){return route==r&&destination==d;}
    synchronized void resetArrival(){guidance.resetArrival();}
    static final class Result {
        final Location fix;
        final long now;
        final NavigationMatch.State match;
        final NavigationGuidanceEngine.Facts facts;
        final NavigationGuidanceEngine.Departure departure;
        final NavigationGuidanceEngine.Metrics metrics;
        final int instruction,confirmedInstruction;
        final NavigationGuidanceEngine.Maneuver maneuver;
        final RoadGuidanceSnapshot roads;
        final double observedSpeed;
        final boolean stale;
        String roadName="";
        long roadWall;
        Result(Location fix,long now,NavigationMatch.State match,NavigationGuidanceEngine.Facts facts,NavigationGuidanceEngine.Departure departure,NavigationGuidanceEngine.Metrics metrics,int instruction,int confirmedInstruction,NavigationGuidanceEngine.Maneuver maneuver,RoadGuidanceSnapshot roads,double observedSpeed,boolean stale){
            this.fix=fix;this.now=now;this.match=match;this.facts=facts;this.departure=departure;this.metrics=metrics;this.instruction=instruction;this.confirmedInstruction=confirmedInstruction;this.maneuver=maneuver;this.roads=roads;this.observedSpeed=observedSpeed;this.stale=stale;
        }
    }
    synchronized Result evaluate(Location fix,long now,long wall,long lastAttempt,long lastRequest,int failures,boolean routing){
        if(LocationTime.ageMillis(fix,now,wall)>10000||route.points.size()<2){
            guidance.resetArrival();return new Result(fix,now,null,null,null,null,-1,guidance.previousInstructionIndex,null,null,guidance.observedSpeed,true);
        }
        float accuracy=fix.hasAccuracy()?fix.getAccuracy():100f;
        NavigationMatch.State match=position.match(route,fix,accuracy);
        if(match.reason==NavigationMatch.Reason.DUPLICATE)return new Result(fix,now,match,null,null,null,-1,guidance.previousInstructionIndex,null,null,guidance.observedSpeed,false);
        NavigationGuidanceEngine.Facts facts=NavigationGuidanceEngine.facts(route,destination,fix,match);
        NavigationGuidanceEngine.Departure departure=guidance.assess(facts,fix,now,lastAttempt,lastRequest,failures,routing);
        boolean carryOn=!match.confident&&!departure.reroute&&ReroutePolicy.carriesOnAfterReroute(route.fromReroute&&!guidance.confirmedOnce,
                match.progress.offRouteMetres,match.progress.alongMetres,accuracy,match.reason==NavigationMatch.Reason.POOR_ACCURACY);
        if(departure.reroute||!match.confident&&!carryOn){
            guidance.resetArrival();return new Result(fix,now,match,facts,departure,null,-1,guidance.previousInstructionIndex,null,null,guidance.observedSpeed,false);
        }
        guidance.confirmed(facts);
        if(match.confident)guidance.confirmedOnce=true;
        NavigationGuidanceEngine.Metrics metrics=guidance.metrics(facts,now);
        int next=metrics.arrival==ArrivalPolicy.State.ARRIVED?-1:guidance.nextInstruction(position,facts);
        NavigationGuidanceEngine.Maneuver maneuver=next<0?null:guidance.maneuver(route,next);
        double turn=next<0?Double.POSITIVE_INFINITY:Math.max(0,route.instructionOffsets[next]-match.progress.alongMetres);
        RoadGuidanceSnapshot roads=RoadGuidanceSnapshot.calculate(route,fix,match.progress.alongMetres,match.progress.offRouteMetres,accuracy,turn,true,false,wall);
        Result result=new Result(fix,now,match,facts,departure,metrics,next,guidance.previousInstructionIndex,maneuver,roads,guidance.observedSpeed,false);
        if(currentRoad==null)currentRoad=CurrentRoad.of(route.points,route.geometryWays,route.nativeScene);
        result.roadName=CurrentRoad.label(currentRoad.at(match.progress.alongMetres),next>0?route.instructions.get(next-1).street:"");result.roadWall=wall;
        return result;
    }
}
