package com.drivemate.app;
import org.json.JSONObject;
import java.util.*;
/**
 * Independent explicit map-tag speed parsing; unknown and conditional values stay unknown.
 *
 * A limit is shown only when the tag states it unambiguously for the region's road rules ({@link Region}).
 * In the UK every posted limit is in mph, and a bare number ("maxspeed=30") is almost always a mapping
 * error meaning mph. Read as km/h (the OSM default) it would show a 19 mph sign, so in the UK a value
 * without a unit, or one that is not a posted UK limit, is unknown: never guessed in either unit.
 */
final class MappedSpeedLimits {
    private MappedSpeedLimits(){}

    /** Road rules for reading speed tags. Add a region rather than hard-coding a country's assumptions. */
    static final class Region {
        final boolean unitRequired;final Set<Integer> postedMph;
        Region(boolean unitRequired,Set<Integer> postedMph){this.unitRequired=unitRequired;this.postedMph=postedMph;}
    }
    /** Great Britain and Northern Ireland: posted limits in mph (Traffic Signs Regulations; 5-70 mph signs). */
    static final Region UK=new Region(true,Collections.unmodifiableSet(new HashSet<>(Arrays.asList(5,10,15,20,25,30,40,50,60,70))));
    /** OSM default reading (bare number = km/h) for regions without stricter rules. */
    static final Region DEFAULT=new Region(false,Collections.emptySet());
    /** DriveMate currently serves UK map data only. */
    static Region region(){return UK;}

    /** How sure the map is about a shown limit. Unknown limits are never shown. */
    enum Confidence {
        /** Posted sign or zone recorded by the mapper (maxspeed:type / source:maxspeed = sign or GB:zoneNN). */
        SIGNED,
        /** National speed limit applied by road type (GB:nsl_single, GB:nsl_dual, GB:nsl_restricted, GB:motorway, GB:urban): legal, but not a sign record. */
        IMPLIED,
        /** A clear value with no record of how it was established. */
        STATED,
        UNKNOWN
    }

    static int explicitLimit(JSONObject tags){return explicitLimit(tags,region());}

    static int explicitLimit(JSONObject tags,Region region){
        if(tags==null)return 0;
        Iterator<String> keys=tags.keys();
        while(keys.hasNext()){
            String k=keys.next();
            if(k.startsWith("maxspeed:") && !k.equals("maxspeed:type") && !k.equals("maxspeed:source"))return 0;
        }
        String raw=tags.optString("maxspeed","").trim().toLowerCase(Locale.UK);
        if(!raw.matches("[0-9]{1,3}(?:\\s*(?:mph|km/h|kmh))?"))return 0;
        boolean mph=raw.endsWith("mph"),unit=mph||raw.endsWith("km/h")||raw.endsWith("kmh");
        if(region.unitRequired&&!unit)return 0;
        try{int v=Integer.parseInt(raw.replaceAll("[^0-9]",""));
            if(mph&&!region.postedMph.isEmpty()&&!region.postedMph.contains(v))return 0;
            int kmh=mph?(int)Math.round(v*1.609344):v;return kmh>=5&&kmh<=140?kmh:0;
        }catch(NumberFormatException e){return 0;}
    }

    /** Confidence of the limit {@link #explicitLimit} would return for these tags. */
    static Confidence confidence(JSONObject tags){
        if(explicitLimit(tags)<=0)return Confidence.UNKNOWN;
        String type=tags.optString("maxspeed:type",tags.optString("source:maxspeed",tags.optString("maxspeed:source",""))).trim();
        if(type.equalsIgnoreCase("sign")||type.matches("(?i)GB:zone[0-9]+"))return Confidence.SIGNED;
        if(type.matches("(?i)GB:(nsl_single|nsl_dual|nsl_restricted|motorway|urban)"))return Confidence.IMPLIED;
        return Confidence.STATED;
    }
}
