package com.drivemate.app;

import java.util.*;
import org.json.*;

/**
 * Mapped speed cameras ahead while free driving (no planned route). Rows are OSM camera nodes
 * [id, lat_e6, lon_e6, tags]. A camera is announced only when it is ahead on the line of travel,
 * close to that line, not mapped as facing the other way, and has not been announced already.
 * Mapped locations only: no claim that a camera is operating, complete or current.
 */
final class FreeDriveCameras {
    static final class Hit {
        final long id;final double distance;final String maxspeed;
        Hit(long id,double distance,String maxspeed){this.id=id;this.distance=distance;this.maxspeed=maxspeed;}
        String label(boolean metric){
            return "Mapped speed camera ahead · "+NavigationUnits.turnDistance(distance,metric)+(maxspeed.isEmpty()?"":" · "+maxspeed);
        }
    }
    private static final double MIN_SPEED=3.0,MAX_OFF_LINE=25,MAX_ANGLE=20,MIN_DISTANCE=15;
    private final Set<Long> announced=new HashSet<>();
    void reset(){announced.clear();}
    /** Distance window grows with speed: about 25 s of travel, between 250 m and 700 m. */
    static double lookahead(double speed){return Math.max(250,Math.min(700,speed*25));}
    /** Nearest eligible camera ahead, or null. Does not mark it announced. */
    static Hit ahead(List<JSONArray> cameras,GeoMath.Point at,double bearing,double speed){
        if(cameras==null||at==null||!Double.isFinite(bearing)||!Double.isFinite(speed)||speed<MIN_SPEED)return null;
        double window=lookahead(speed);Hit best=null;
        for(JSONArray row:cameras){
            JSONObject tags=row.optJSONObject(3);if(tags==null||!"speed_camera".equals(tags.optString("highway")))continue;
            GeoMath.Point p=new GeoMath.Point(row.optLong(1)/1e6,row.optLong(2)/1e6);
            double d=GeoMath.distance(at,p);if(d<MIN_DISTANCE||d>window)continue;
            double diff=Math.abs(((GeoMath.bearingDegrees(at,p)-bearing)%360+540)%360-180);
            if(diff>MAX_ANGLE||d*Math.sin(Math.toRadians(diff))>MAX_OFF_LINE)continue;
            String direction=tags.optString("drivemate:direction",tags.optString("direction",""));
            if(!RouteRoadsideAwareness.facesTravel(direction,bearing))continue;
            if(best==null||d<best.distance)best=new Hit(row.optLong(0),d,tags.optString("maxspeed",""));
        }
        return best;
    }
    /** True once per camera: call when speaking so it is not repeated. */
    boolean announce(Hit hit){return hit!=null&&announced.add(hit.id);}
    boolean wasAnnounced(Hit hit){return hit!=null&&announced.contains(hit.id);}
}
