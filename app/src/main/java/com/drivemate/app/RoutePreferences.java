package com.drivemate.app;

import java.io.IOException;
import java.util.Locale;

/** Hard exclusions of mapped road attributes, independent of Android and UI.
 * Unknown surface is not proof of paving. These options exclude mapped attributes only.
 * Missing road classification fails explicitly rather than silently ignoring a preference. */
public final class RoutePreferences {
    public static final String MOTORWAYS_KEY = "avoid_motorways";
    public static final String FERRIES_KEY = "avoid_ferries";
    public static final String UNPAVED_KEY = "avoid_unpaved";
    public static final String TOLLS_KEY = "avoid_tolls";
    public final boolean avoidMotorways, avoidFerries, avoidUnpaved, avoidTolls;
    public RoutePreferences(boolean motorways, boolean ferries, boolean unpaved) { this(motorways,ferries,unpaved,false); }
    public RoutePreferences(boolean motorways, boolean ferries, boolean unpaved, boolean tolls) {
        avoidMotorways=motorways; avoidFerries=ferries; avoidUnpaved=unpaved; avoidTolls=tolls;
    }
    public static final RoutePreferences NONE = new RoutePreferences(false,false,false,false);
    public boolean any(){return avoidMotorways||avoidFerries||avoidUnpaved||avoidTolls;}
    public enum Availability { NOT_REQUESTED, APPLIED, UNAVAILABLE_NEEDS_MAP_UPDATE }
    public Availability availability(boolean hasRoadTags){
        return !any()?Availability.NOT_REQUESTED:hasRoadTags?Availability.APPLIED:Availability.UNAVAILABLE_NEEDS_MAP_UPDATE;
    }
    /** Without inspecting a map, support must never be assumed. */
    public Availability availability(){return availability(false);}
    public static final class UnavailableException extends IOException {
        UnavailableException(){super("Route avoidance needs a regional map with road tags. No unrestricted route was substituted.");}
    }
    private static String clean(String s){return s==null?"":s.trim().toLowerCase(Locale.ROOT);}
    public boolean allows(String highway,String route,String surface,String tracktype)throws UnavailableException{
        return allows(highway,route,surface,tracktype,"");
    }
    /** @param toll the way's mapped toll tag: "yes" excludes it when tolls are avoided; "no" or untagged is allowed (a road with no tag is not known to be tolled). */
    public boolean allows(String highway,String route,String surface,String tracktype,String toll)throws UnavailableException{
        if(!any())return true;
        String h=clean(highway),r=clean(route),s=clean(surface),t=clean(tracktype);
        if(h.isEmpty()&&!r.equals("ferry"))throw new UnavailableException();
        if(avoidMotorways&&(h.equals("motorway")||h.equals("motorway_link")))return false;
        if(avoidFerries&&r.equals("ferry"))return false;
        if(avoidUnpaved&&(unpaved(s)||t.matches("grade[2-5]")))return false;
        if(avoidTolls&&clean(toll).equals("yes"))return false;
        return true;
    }
    private static boolean unpaved(String surface){
        // Mixed mapped surfaces must not become an accidental unrestricted edge.
        for(String s:surface.split(";"))switch(s.trim()){
            case "unpaved":case "gravel":case "fine_gravel":case "compacted":case "dirt":
            case "earth":case "ground":case "grass":case "grass_paver":case "sand":
            case "mud":case "pebblestone":case "woodchips":case "rock":case "rocks":case "clay":return true;
            default:break;
        }
        return false;
    }
    /** Only an unrestricted request may use a fallback that does not accept these options. */
    <T> T choose(NativeFirst.Work<T> local,NativeFirst.Work<T> unrestrictedFallback)throws Exception{
        return any()?local.run():NativeFirst.choose(local,unrestrictedFallback);
    }
    public String summary(){
        StringBuilder s=new StringBuilder();
        if(avoidMotorways)s.append("motorways");
        if(avoidFerries){if(s.length()>0)s.append(", ");s.append("ferries");}
        if(avoidUnpaved){if(s.length()>0)s.append(", ");s.append("mapped unpaved roads");}
        if(avoidTolls){if(s.length()>0)s.append(", ");s.append("toll roads");}
        return s.length()==0?"None":s.toString();
    }
}
