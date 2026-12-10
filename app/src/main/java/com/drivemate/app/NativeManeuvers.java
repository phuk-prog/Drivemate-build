package com.drivemate.app;

import java.util.*;
import java.io.IOException;
import org.json.JSONObject;

/** Native source-way transitions. No invented exits, lanes, signs, limits or traffic. */
final class NativeManeuvers {
    private NativeManeuvers(){}
    private static double[] offsets(List<GeoMath.Point> p){
        double[] d=new double[p.size()];for(int i=1;i<d.length;i++)d[i]=d[i-1]+GeoMath.distance(p.get(i-1),p.get(i));return d;
    }
    private static void validate(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags)throws IOException{
        if(p.size()<2||ways.size()!=p.size()-1)throw new IOException("Native route identity mismatch");
        for(int i=0;i<p.size();i++){
            GeoMath.Point q=p.get(i);
            if(!Double.isFinite(q.lat)||!Double.isFinite(q.lon)||Math.abs(q.lat)>90||Math.abs(q.lon)>180
                    ||i>0&&(GeoMath.distance(p.get(i-1),q)<.01||!tags.containsKey(ways.get(i-1))))
                throw new IOException("Native route geometry or tags missing");
        }
    }
    static boolean roundabout(JSONObject t){return "roundabout".equals(t.optString("junction"))||"circular".equals(t.optString("junction"));}
    static String name(JSONObject t){String s=t.optString("name").trim();return s.length()<=120?s:"";}
    static String ref(JSONObject t){String s=t.optString("ref").trim();return s.matches("[A-Za-z0-9 /;()-]{1,24}")?s:"";}
    private static String road(JSONObject t){String n=name(t);return n.isEmpty()?ref(t):n;}
    static double angle(GeoMath.Point before,GeoMath.Point at,GeoMath.Point after){
        return (GeoMath.bearingDegrees(at,after)-GeoMath.bearingDegrees(before,at)+540)%360-180;
    }
    /** Distance either side of a junction used to measure the turn, so bends in a long edge do not skew it. */
    static final double TURN_WINDOW_METRES=25;
    static List<TomTomApi.Instruction> steps(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags,int[] choices)throws IOException{
        return steps(p,ways,tags,choices,null);
    }
    /** Turn measured along the route either side of node i, falling back to the neighbouring nodes. */
    static double windowTurn(List<GeoMath.Point> p,double[] d,int i,double chordTurn){
        double total=d[d.length-1];
        GeoMath.Point at=p.get(i);
        GeoMath.Point before=GeoMath.pointAtDistance(p,Math.max(0,d[i]-TURN_WINDOW_METRES));
        GeoMath.Point after=GeoMath.pointAtDistance(p,Math.min(total,d[i]+TURN_WINDOW_METRES));
        if(GeoMath.distance(before,at)<3||GeoMath.distance(at,after)<3)return chordTurn;
        return angle(before,at,after);
    }
    /**
     * @param details per-node junction details from the engine (exit counts, forks), or null for plain wording.
     */
    static List<TomTomApi.Instruction> steps(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags,int[] choices,JunctionDetail[] details)throws IOException{
        validate(p,ways,tags);if(choices==null||choices.length!=p.size())throw new IOException("Missing junction choices");
        double[] d=offsets(p);List<TomTomApi.Instruction> result=new ArrayList<>();
        for(int i=1;i<p.size()-1;i++){
            JSONObject in=tags.get(ways.get(i-1)),out=tags.get(ways.get(i));
            boolean entering=!roundabout(in)&&roundabout(out),leaving=roundabout(in)&&!roundabout(out);
            String target=road(out);double turn=angle(p.get(i-1),p.get(i),p.get(i+1));
            String code="",message="",junction="REGULAR";int exit=0;double shown=turn;
            JSONObject refWay=out;
            if(entering){
                code="ROUNDABOUT";message="Follow the highlighted route at the roundabout";junction="ROUNDABOUT";target="";refWay=null;
                RoundaboutExits.Result r=RoundaboutExits.count(ways,tags,details,i);
                // The exit number must agree with the overall turn (a 1st exit is never a right turn).
                double overall=r.exit>0?overallTurn(p,d,i,r.exitWayIndex):Double.NaN;
                if(r.exit>0&&!RoundaboutExits.plausible(r.exit,overall))r=new RoundaboutExits.Result(0,-1);
                // A roundabout split by an untagged stretch would be counted twice: no number then.
                if(r.exit>0&&rejoinsRoundabout(ways,tags,d,r.exitWayIndex))r=new RoundaboutExits.Result(0,-1);
                if(r.exit>0){exit=r.exit;refWay=tags.get(ways.get(r.exitWayIndex));target=road(refWay);
                    shown=overall;
                    message="At the roundabout, take the "+GuidanceLogic.ordinal(exit)+" exit";}
            }
            else if(leaving){code="ROUNDABOUT_EXIT";message="Exit the roundabout";junction="ROUNDABOUT";}
            else if(roundabout(in)&&roundabout(out))continue;
            else if(ways.get(i-1).equals(ways.get(i)))continue;
            else if(!motorway(in)&&motorway(out)){
                // Joining a motorway. From a slip road the driver merges into traffic; a road that simply
                // becomes the motorway (its own lanes carry on) is "continue straight".
                double measured=windowTurn(p,d,i,turn);shown=measured;
                target=motorwayName(out);
                // A slip road bends into the motorway; the traffic being joined is on the other side.
                JunctionDetail here=details!=null&&i<details.length?details[i]:null;
                if(slip(in)&&!laneGain(here,out)){code=measured>3?"MERGE_LEFT":"MERGE_RIGHT";message="Merge";}
                else{code="STRAIGHT";message="Continue straight";}
            }
            else if(motorway(in)&&!motorway(out)){
                // Leaving a motorway.
                double measured=windowTurn(p,d,i,turn);shown=measured;
                JunctionDetail here=details!=null&&i<details.length?details[i]:null;
                boolean left=Math.abs(measured)>=3?measured<0:here==null||!(here.forkRight||here.slipRight)||here.forkLeft||here.slipLeft;
                String towards=destination(out);
                // A slip road is often tagged with the motorway's own number (leaving the M56 "onto M56" is
                // meaningless): name the signposted destinations instead.
                if(slip(out)||sameRoad(in,out))target="";
                boolean noChoice=choices[i]<=1&&!slip(out)&&(here==null||!(here.forkLeft||here.forkRight||here.slipLeft||here.slipRight));
                if(dedicatedExitLanes(in,left)){
                    // Every lane here already goes off at the exit: the driver is in it, no exit prompt.
                    code="STRAIGHT";message="Continue";
                }else if(noChoice){
                    // The motorway simply ends and the road carries on (M56 into the A5103): nothing to take. If a
                    // "Continue" was just given (the road changed name), a second one is noise.
                    if(!result.isEmpty()&&d[i]-result.get(result.size()-1).routeOffsetMetres<300
                            &&result.get(result.size()-1).message.startsWith("Continue"))continue;
                    code="STRAIGHT";message="Continue";
                }else{
                    int nth=exitOrdinal(p,d,ways,tags,details,i,left,result.isEmpty()?0:result.get(result.size()-1).routeOffsetMetres);
                    code=left?"MOTORWAY_EXIT_LEFT":"MOTORWAY_EXIT_RIGHT";
                    message=nth>1?"Take the "+GuidanceLogic.ordinal(nth)+" exit":"Take the exit";
                    if(nth>1)message+=left?" on the left":" on the right";
                }
                if(!towards.isEmpty()&&target.isEmpty()){message+=" towards "+towards;}
            }
            else{
                double measured=windowTurn(p,d,i,turn);shown=measured;
                boolean sameRoadReversed=sameRoad(in,out);
                // A continuation of the exit road is not an additional turn. Real choices still get guidance.
                TomTomApi.Instruction previous=result.isEmpty()?null:result.get(result.size()-1);
                if(sameRoadReversed&&choices[i]<=1&&previous!=null&&"ROUNDABOUT_EXIT".equals(previous.maneuver)
                        &&d[i]-previous.routeOffsetMetres<=60&&Math.abs(measured)<TurnBands.REVERSE_FROM)continue;
                TurnBands.Band band=(Math.abs(measured)>=TurnBands.BEAR_FROM&&(choices[i]>1||!road(in).equals(target)||Math.abs(measured)>=TurnBands.REVERSE_FROM))
                        ?TurnBands.classify(measured,sameRoadReversed,choices[i]>1):null;
                if(band!=null){
                    if(!sameRoadReversed&&band.code.startsWith("BEAR_"))band=TurnBands.turn(measured<0);
                    code=band.code;message=band.message;
                }
                else if(Math.abs(measured)>=TurnBands.REVERSE_FROM){code="CONTINUE";message="Follow the highlighted route; check road signs";}
                else if(Math.abs(measured)<TurnBands.BEAR_FROM&&details!=null&&i<details.length&&details[i]!=null&&details[i].forkLeft!=details[i].forkRight){
                    TurnBands.Band keep=TurnBands.keep(details[i].forkRight);code=keep.code;message=keep.message;
                }
                else if(!target.isEmpty()&&!road(in).equals(target)){code="CONTINUE";message="Continue";}
                else if(Math.abs(measured)<TurnBands.BEAR_FROM&&choices[i]>1&&lanesLeaveRoute(in)){
                    // Multi-lane road where some lanes turn off here: say which lanes keep you on the road.
                    code="STRAIGHT";message="Continue straight";target="";
                }
                else continue;
            }
            if(!target.isEmpty())message+=" onto "+target;
            // The road number belongs to the road being joined, never to the roundabout itself.
            result.add(new TomTomApi.Instruction(d[i],message,code,junction,exit,shown,target,"","",refWay==null?"":ref(refWay),"LEFT"));
        }
        result.add(new TomTomApi.Instruction(d[d.length-1],"Arrive at your destination","DESTINATION","REGULAR",0,0,"",""));
        return Collections.unmodifiableList(result);
    }
    /** A source-way split can preserve a road by name or by its mapped road number. */
    static boolean sameRoad(JSONObject a,JSONObject b){
        String an=name(a),bn=name(b),ar=ref(a),br=ref(b);
        return !an.isEmpty()&&an.equalsIgnoreCase(bn)||!ar.isEmpty()&&ar.equalsIgnoreCase(br);
    }
    static boolean motorway(JSONObject t){return t!=null&&"motorway".equals(t.optString("highway"));}
    static boolean slip(JSONObject t){return t!=null&&JunctionDetail.slipHighway(t.optString("highway"));}
    /** A motorway is known by its number (M60) before any name. */
    static String motorwayName(JSONObject t){String r=ref(t);return r.isEmpty()?name(t):r;}
    /** Signposted destinations of a slip road (OSM destination=*), at most two, or "". */
    static String destination(JSONObject t){
        if(t==null)return "";
        String raw=t.optString("destination","").trim();if(raw.isEmpty())return "";
        StringBuilder out=new StringBuilder();int n=0;
        for(String part:raw.split(";")){
            String s=part.trim();if(s.isEmpty()||s.length()>40||!s.matches("[\\p{L}0-9 '&.,()/-]+"))return "";
            if(n==2)break;if(n>0)out.append(", ");out.append(s);n++;
        }
        return out.toString();
    }
    /**
     * The slip road becomes a lane of its own: the motorway after the join has more lanes than the
     * carriageway that came into it (both mapped). Unknown counts are treated as a merge.
     */
    static boolean laneGain(JunctionDetail here,JSONObject out){
        if(here==null||here.mainCarriagewayLanes<=0||out==null)return false;
        int after=out.optInt("lanes",0);
        return after>here.mainCarriagewayLanes;
    }
    /** True when the way's lanes all lead off to the exit side (a lane-drop section already split off). */
    static boolean dedicatedExitLanes(JSONObject in,boolean left){
        String v=LaneTags.value(in,Boolean.TRUE);if(v.isEmpty())return false;
        List<List<String>> lanes=LaneTags.parse(v,LaneTags.count(in,Boolean.TRUE));if(lanes==null)return false;
        for(List<String> lane:lanes){
            boolean exits=false;
            for(String dir:lane)if(left?dir.endsWith("LEFT"):dir.endsWith("RIGHT"))exits=true;
            if(!exits||lane.contains("STRAIGHT"))return false;
        }
        return true;
    }
    /** A one-way multi-lane road whose lane markings send at least one lane off the route ahead but not all. */
    static boolean lanesLeaveRoute(JSONObject in){
        if(!LaneTags.oneway(in))return false;
        List<List<String>> lanes=LaneTags.parse(LaneTags.value(in,Boolean.TRUE),LaneTags.count(in,Boolean.TRUE));
        if(lanes==null)return false;
        int straight=0;for(List<String> lane:lanes)if(lane.contains("STRAIGHT"))straight++;
        return straight>0&&straight<lanes.size();
    }
    /** Slip-road exits on the same side passed within this distance before ours make it "the 2nd exit". */
    static final double EXIT_COUNT_METRES=1000;
    /**
     * Which exit on this side this is, counting slip roads passed on the motorway since the previous
     * instruction (and within {@link #EXIT_COUNT_METRES}). 1 when there is no earlier exit or anything
     * is uncertain; at most 3 (beyond that the count is no help to a driver).
     */
    static int exitOrdinal(List<GeoMath.Point> p,double[] d,List<Long> ways,Map<Long,JSONObject> tags,JunctionDetail[] details,int node,boolean left,double previousStep){
        if(details==null)return 1;
        int nth=1;
        for(int k=node-1;k>=1&&d[node]-d[k]<=EXIT_COUNT_METRES&&d[k]>previousStep+1;k--){
            if(!motorway(tags.get(ways.get(k-1)))||!motorway(tags.get(ways.get(k))))return 1;
            if(k>=details.length||details[k]==null)return 1;
            if(left?details[k].slipLeft:details[k].slipRight)nth++;
        }
        return nth<=3?nth:1;
    }
    /** An exit this close after joining is effectively an immediate left. */
    static final double IMMEDIATE_EXIT_METRES=30;
    /** Overall turn from the approach before the roundabout to the road after the exit (positive right). */
    static double overallTurn(List<GeoMath.Point> p,double[] d,int enter,int exitNode){
        if(exitNode<=enter||exitNode>=p.size())return Double.NaN;
        double total=d[d.length-1];
        GeoMath.Point before=GeoMath.pointAtDistance(p,Math.max(0,d[enter]-20)),at=p.get(enter);
        GeoMath.Point leave=p.get(exitNode),after=GeoMath.pointAtDistance(p,Math.min(total,d[exitNode]+20));
        if(GeoMath.distance(before,at)<3||GeoMath.distance(leave,after)<3)return Double.NaN;
        return (GeoMath.bearingDegrees(leave,after)-GeoMath.bearingDegrees(before,at)+540)%360-180;
    }
    /** True when the route is back on a roundabout within 60 m of leaving it (a fragmented roundabout). */
    static boolean rejoinsRoundabout(List<Long> ways,Map<Long,JSONObject> tags,double[] d,int exitNode){
        for(int j=exitNode;j<ways.size()&&d[j]-d[exitNode]<=60;j++)if(roundabout(tags.get(ways.get(j))))return true;
        return false;
    }
    /** Lane sections from way lane tags, only where the tags are present and consistent. */
    static List<RouteIntelligence.LaneSection> lanes(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags,List<TomTomApi.Instruction> steps){
        return lanes(p,ways,tags,steps,null);
    }
    /**
     * Whether the route runs along each way's drawing direction, from the scene's way geometry
     * (index-aligned with segments; null entries = unknown).
     */
    static Boolean[] directions(List<GeoMath.Point> p,List<Long> ways,NativeMapScene scene){
        Boolean[] out=new Boolean[ways.size()];if(scene==null)return out;
        Map<Long,NativeMapScene.Shape> byId=new HashMap<>();
        for(NativeMapScene.Shape s:scene.shapes)if(!s.area)byId.put(s.id,s);
        for(int i=0;i<ways.size()&&i+1<p.size();i++){
            NativeMapScene.Shape s=byId.get(ways.get(i));if(s==null)continue;
            int a=vertex(s,p.get(i)),b=vertex(s,p.get(i+1));
            if(a>=0&&b>=0&&a!=b)out[i]=b>a;
        }
        return out;
    }
    private static int vertex(NativeMapScene.Shape s,GeoMath.Point q){
        double x=NativeMapProjection.x(q.lon),y=NativeMapProjection.y(q.lat);int best=-1;double bestD=1e-12;
        for(int k=0;k+1<s.xy.length;k+=2){double dx=s.xy[k]-x,dy=s.xy[k+1]-y,dd=dx*dx+dy*dy;if(dd<bestD){bestD=dd;best=k/2;}}
        return best;
    }
    static List<RouteIntelligence.LaneSection> lanes(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags,List<TomTomApi.Instruction> steps,Boolean[] forward){
        List<RouteIntelligence.LaneSection> out=new ArrayList<>();
        double[] d=offsets(p);
        int n=steps.size();int[] nodes=new int[n];double[] turns=new double[n];
        for(int k=0;k<n;k++){
            TomTomApi.Instruction step=steps.get(k);nodes[k]=node(d,step.routeOffsetMetres);turns[k]=step.turnAngleDegrees;
        }
        // A roundabout's lanes depend on the overall turn through it, from the entry to the exit.
        for(int k=0;k<n;k++){
            if(!"ROUNDABOUT".equals(steps.get(k).maneuver))continue;
            turns[k]=Double.NaN;
            if(k+1<n&&"ROUNDABOUT_EXIT".equals(steps.get(k+1).maneuver)&&nodes[k]>0&&nodes[k+1]>0)
                turns[k]=overallTurn(p,d,nodes[k],nodes[k+1]);
        }
        for(int k=0;k<n;k++){
            TomTomApi.Instruction step=steps.get(k);
            if("DESTINATION".equals(step.maneuver))continue;
            // The way the route is on just before the junction.
            int node=nodes[k];
            if(node<1)continue;
            int source=node-1;
            double previous=k>0?steps.get(k-1).routeOffsetMetres:0;
            while(source>0&&d[node]-d[source]<=150&&d[source]>previous){
                Boolean travel=forward==null?Boolean.TRUE:source<forward.length?forward[source]:null;
                JSONObject current=tags.get(ways.get(source)),prior=tags.get(ways.get(source-1));
                if(!LaneTags.value(current,travel).isEmpty()||!sameRoad(current,prior)
                        ||LaneTags.oneway(current)!=LaneTags.oneway(prior))break;
                int nowCount=LaneTags.count(current,travel);
                Boolean before=forward==null?Boolean.TRUE:source-1<forward.length?forward[source-1]:null;
                int beforeCount=LaneTags.count(prior,before);
                if(nowCount>0&&beforeCount>0&&nowCount!=beforeCount)break;
                source--;
            }
            JSONObject wayTags=tags.get(ways.get(source));
            double start=Math.max(0,step.routeOffsetMetres-LANE_SECTION_METRES);
            Boolean dir=forward==null?Boolean.TRUE:source<forward.length?forward[source]:null;
            long nextWay=node<ways.size()?ways.get(node):0;
            RouteIntelligence.LaneSection section=LaneTags.section(wayTags,dir,step.maneuver,turns[k],start,step.routeOffsetMetres,nextSide(steps,turns,k),nextWay);
            if(section!=null)out.add(section);
        }
        // Going straight on through a junction where the lanes split (e.g. one lane turns right, the other goes
        // ahead or left) gets lane advice too, though there is no instruction there.
        java.util.Set<Integer> instructionNodes=new java.util.HashSet<>();
        for(int k=0;k<n;k++)instructionNodes.add(nodes[k]);
        double lastStraight=-1e9;
        for(int i=1;i<p.size()-1&&i<ways.size();i++){
            if(instructionNodes.contains(i)||ways.get(i-1).equals(ways.get(i)))continue;
            JSONObject wayTags=tags.get(ways.get(i-1));
            if(wayTags==null)continue;
            double turn=windowTurn(p,d,i,Double.NaN);
            if(!LaneTags.straightThrough(turn)||d[i]-lastStraight<60)continue;
            // Not just before or after a turn: that turn's own lane advice covers it.
            boolean nearTurn=false;
            for(int k=0;k<n&&!nearTurn;k++)nearTurn=Math.abs(steps.get(k).routeOffsetMetres-d[i])<100;
            if(nearTurn)continue;
            Boolean dir=forward==null?Boolean.TRUE:i-1<forward.length?forward[i-1]:null;
            RouteIntelligence.LaneSection section=LaneTags.section(wayTags,dir,"STRAIGHT",turn,Math.max(0,d[i]-STRAIGHT_LANE_METRES),d[i],0,ways.get(i));
            if(section!=null){out.add(section);lastStraight=d[i];}
        }
        Collections.sort(out,(a,b)->Double.compare(a.end,b.end));
        return Collections.unmodifiableList(out);
    }
    /** Lane advice for going straight on starts this far before the junction. */
    static final double STRAIGHT_LANE_METRES=200;
    static final double LANE_SECTION_METRES=300;
    private static int node(double[] d,double offset){
        for(int i=1;i<d.length-1;i++)if(Math.abs(d[i]-offset)<.01)return i;
        return -1;
    }
    /**
     * Side of the manoeuvre that follows step k closely (within {@link LaneTags#PREFER_WITHIN_METRES} of
     * leaving this junction, or of leaving the roundabout), or 0.
     */
    static int nextSide(List<TomTomApi.Instruction> steps,double[] turns,int k){
        double from=steps.get(k).routeOffsetMetres;int j=k+1;
        if(j<steps.size()&&"ROUNDABOUT_EXIT".equals(steps.get(j).maneuver)){from=steps.get(j).routeOffsetMetres;j++;}
        if(j>=steps.size())return 0;
        TomTomApi.Instruction next=steps.get(j);
        if(next.routeOffsetMetres-from>LaneTags.PREFER_WITHIN_METRES)return 0;
        return LaneTags.side(next.maneuver,turns[j]);
    }
    static List<RouteIntelligence.SpeedSection> limits(List<GeoMath.Point> p,List<Long> ways,Map<Long,JSONObject> tags)throws IOException{
        validate(p,ways,tags);double[] d=offsets(p);List<RouteIntelligence.SpeedSection> out=new ArrayList<>();
        for(int i=0;i<ways.size();i++){
            int kmh=MappedSpeedLimits.explicitLimit(tags.get(ways.get(i)));
            if(kmh<=0)continue;
            if(!out.isEmpty()){RouteIntelligence.SpeedSection last=out.get(out.size()-1);
                if(last.kmh==kmh&&Math.abs(last.end-d[i])<.01){out.set(out.size()-1,new RouteIntelligence.SpeedSection(last.start,d[i+1],kmh));continue;}}
            out.add(new RouteIntelligence.SpeedSection(d[i],d[i+1],kmh));
        }
        return Collections.unmodifiableList(out);
    }
}
