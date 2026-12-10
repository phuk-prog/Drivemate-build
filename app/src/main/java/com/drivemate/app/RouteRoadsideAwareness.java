package com.drivemate.app;

import java.util.*;

/** A mapped point is eligible for speech only after exact route-node association. */
final class RouteRoadsideAwareness {
    static final class Event {
        final long id;
        final double offset;
        final String label;
        Event(long id,double offset,String label){this.id=id;this.offset=offset;this.label=label;}
    }
    private final Set<Long> announced=new HashSet<>();
    synchronized void reset(){announced.clear();}
    static Event next(List<Event> events,double along,double speed){
        if(events==null||!Double.isFinite(along))return null;
        double horizon=Math.max(70,Math.min(400,Math.max(0,Double.isFinite(speed)?speed:0)*9+40));
        Event best=null;
        // Ordinary traffic lights are shown on the map but not warned about (owner: only real warnings,
        // such as crossings, cameras and traffic calming).
        for(Event e:events)if(e!=null&&warns(e.label)&&Double.isFinite(e.offset)&&e.offset>along+8&&e.offset-along<=horizon
            &&(best==null||e.offset<best.offset))best=e;
        return best;
    }
    static final String TRAFFIC_LIGHTS="Mapped traffic lights";
    /** Whether a roadside feature is worth a warning (banner and voice); plain traffic lights are not. */
    static boolean warns(String label){return label!=null&&!label.isEmpty()&&!TRAFFIC_LIGHTS.equals(label);}
    /** Whether a warning is also spoken: all crossing types are shown (banner) but never voiced (owner request). */
    static boolean speaks(String label){return warns(label)&&label.toLowerCase(Locale.ROOT).indexOf("crossing")<0;}

    /**
     * A camera's mapped direction against the way the route travels past it. Degrees ("90") or compass points
     * ("NE") are compared with the route bearing; unknown or "both" counts as facing the car (warn rather
     * than miss it). forward/backward depend on the way's drawing order, unknown here: treated as unknown.
     */
    static boolean facesTravel(String direction,double routeBearing){
        String d=direction==null?"":direction.trim().toUpperCase(java.util.Locale.ROOT);
        if(d.isEmpty()||"BOTH".equals(d)||"FORWARD".equals(d)||"BACKWARD".equals(d))return true;
        double deg=compass(d);
        if(!Double.isFinite(deg)||!Double.isFinite(routeBearing))return true;
        double diff=Math.abs(((deg-routeBearing)%360+540)%360-180);
        return diff<=60;
    }
    private static double compass(String d){
        String[] names={"N","NNE","NE","ENE","E","ESE","SE","SSE","S","SSW","SW","WSW","W","WNW","NW","NNW"};
        for(int i=0;i<names.length;i++)if(names[i].equals(d))return i*22.5;
        try{return Double.parseDouble(d);}catch(NumberFormatException e){return Double.NaN;}
    }
    synchronized boolean announce(Event event){return event!=null&&announced.add(event.id);}
    static String label(String highway,String calming,String direction,boolean conditional){
        return label(highway,calming,direction,conditional,"","","");
    }
    static String label(String highway,String calming,String direction,boolean conditional,String ref,String legacy,String signals){
        return label(highway,calming,direction,conditional,ref,legacy,signals,Double.NaN);
    }
    /** @param routeBearing direction the route travels past the point, or NaN */
    static String label(String highway,String calming,String direction,boolean conditional,String ref,String legacy,String signals,double routeBearing){
        // Speed cameras are warned about unless mapped as facing the other way (owner: many cameras were
        // never shown or warned because they had no direction or a one-way one).
        if("speed_camera".equals(highway))return facesTravel(direction,routeBearing)?"Mapped speed camera":"";
        // Do not claim a mapped signal is operational. Exact node membership is also required.
        if(conditional||!(direction.isEmpty()||"both".equals(direction)))return "";
        if("traffic_signals".equals(highway))return "Mapped traffic lights";
        if("crossing".equals(highway))return CrossingType.label(CrossingType.kind(ref,legacy,signals));
        if(Arrays.asList("bump","hump","table","cushion","rumble_strip","chicane").contains(calming))return "Mapped traffic calming";
        return "";
    }
}
