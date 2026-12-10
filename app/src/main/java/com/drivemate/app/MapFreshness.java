package com.drivemate.app;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/** Dates are reported only from explicit metadata, never inferred from a download/release name. */
final class MapFreshness {
    private MapFreshness(){}
    static String date(String timestamp){
        if(timestamp==null||timestamp.trim().isEmpty())return "Unknown";
        try{return Instant.parse(timestamp).toString();}catch(DateTimeParseException bad){return "Unknown";}
    }
    static String date(long timestamp){return timestamp>0?Instant.ofEpochMilli(timestamp).toString():"Never";}
    static String displayStatus(String active,String available,boolean installed){
        if(available==null||available.isEmpty())return "Update availability unknown";
        if(available.equals(active))return "Active display matches checked catalog";
        return installed?"New display map downloaded · active after restart":"New display map available · current map remains active";
    }
    static boolean due(long lastSuccess,long now,long interval){return lastSuccess<=0||now<lastSuccess||now-lastSuccess>=interval;}
}
