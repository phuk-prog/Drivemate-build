package com.drivemate.app;
import android.location.Location;

/** Verified route context shared by service guidance and map presentation. */
final class RoadGuidanceSnapshot {
    static final RoadGuidanceSnapshot EMPTY=new RoadGuidanceSnapshot(false,null,null,null,null,null,null);
    final boolean confident;
    final RouteIntelligence.LaneSection lanes;
    final String lanePrompt;
    final RouteIntelligence.SpeedSection limit;
    final SpeedChangeAwareness.Change change;
    /** Lanes for a junction the route goes straight through before the next turn, and what to say about them. */
    RouteIntelligence.LaneSection straightLanes;
    String straightPrompt="";
    static final double STRAIGHT_HORIZON_METRES=300;
    final RouteRoadsideAwareness.Event roadside;
    final MappedEnforcement.Zone zone;
    final RouteIntelligence.TrafficSection traffic;
    RoadGuidanceSnapshot(boolean confident,RouteIntelligence.LaneSection lanes,RouteIntelligence.SpeedSection limit,SpeedChangeAwareness.Change change,RouteRoadsideAwareness.Event roadside,MappedEnforcement.Zone zone,RouteIntelligence.TrafficSection traffic){
        this.confident=confident;this.lanes=lanes;lanePrompt=IntelligentGuidance.lanePhrase(lanes);this.limit=limit;this.change=change;this.roadside=roadside;this.zone=zone;this.traffic=traffic;
    }
    static RoadGuidanceSnapshot calculate(TomTomApi.Route route,Location fix,double along,double off,float accuracy,double turn,boolean confirmed,boolean lost,long now){
        long age=now-route.fetchedAtMs;
        // Immutable, checksum-verified local map tags do not expire eight minutes after route planning.
        // The provider label alone is not source evidence, and live traffic still expires independently.
        boolean localMap=(NativeRegionalRouter.PROVIDER.equals(route.provider)||"DriveMate".equals(route.provider))
                &&route.geometrySourceSha!=null&&route.geometrySourceSha.matches("[a-f0-9]{64}");
        boolean confident=Float.isFinite(accuracy)&&accuracy>=0&&accuracy<=35&&Double.isFinite(off)&&off>=0&&off<=30
                &&age>=0&&(localMap||age<=480000)&&!lost;
        float speed=fix.hasSpeed()?fix.getSpeed():0;
        double horizon=Math.max(220,Math.min(850,150+Math.max(0,Float.isFinite(speed)?speed:0)*22));
        RouteIntelligence.LaneSection lanes=confident?RouteIntelligence.lanesForManeuver(route.laneSections,along,horizon,along+turn):null;
        // No lanes for the next turn yet: lane advice for a junction the route goes straight through first.
        RouteIntelligence.LaneSection straight=confident&&lanes==null?RouteIntelligence.straightLanesAhead(route.laneSections,along,Math.min(horizon,STRAIGHT_HORIZON_METRES),along+turn):null;
        RouteIntelligence.SpeedSection limit=confident?RouteIntelligence.speedAt(route.speedSections,along,off,accuracy,localMap?0:age):null;
        SpeedChangeAwareness.Change change=confident&&confirmed?SpeedChangeAwareness.next(route.speedSections,limit,along,speed):null;
        boolean trusted=confident&&confirmed&&accuracy<=25&&off<=20&&route.nativeScene!=null&&age<=480000;
        RouteRoadsideAwareness.Event roadside=trusted?RouteRoadsideAwareness.next(route.nativeScene.routeRoadside,along,speed):null;
        if(roadside!=null&&Double.isFinite(turn)&&roadside.offset-along>turn+5)roadside=null;
        MappedEnforcement.Zone zone=null;
        if(trusted)for(MappedEnforcement.Zone z:route.nativeScene.averageZones)if(z.active(along)&&(zone==null||z.end<zone.end))zone=z;
        RouteIntelligence.TrafficSection traffic=confident&&route.trafficFresh(now)?RouteIntelligence.nextTraffic(route.trafficSections,along,2500):null;
        RoadGuidanceSnapshot out=new RoadGuidanceSnapshot(confident,lanes,limit,change,roadside,zone,traffic);
        out.straightLanes=straight;
        String phrase=IntelligentGuidance.lanePhrase(straight);
        out.straightPrompt=phrase.isEmpty()?"":"Continue straight, "+Character.toLowerCase(phrase.charAt(0))+phrase.substring(1);
        return out;
    }
}
