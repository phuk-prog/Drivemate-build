package com.drivemate.app;
import android.content.Context;
import android.content.SharedPreferences;

/** Existing private preference schema. Android apply() updates memory immediately
 * and persists asynchronously; no independent writer can reorder settings. */
final class DriveSettingsRepository {
    private final SharedPreferences prefs;
    DriveSettingsRepository(Context context){prefs=context.getApplicationContext().getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);}
    SharedPreferences preferences(){return prefs;}
    RoutePreferences routePreferences(){
        return new RoutePreferences(prefs.getBoolean(RoutePreferences.MOTORWAYS_KEY,false),
                prefs.getBoolean(RoutePreferences.FERRIES_KEY,false),prefs.getBoolean(RoutePreferences.UNPAVED_KEY,false),
                prefs.getBoolean(RoutePreferences.TOLLS_KEY,false));
    }
    void setRoutePreferences(RoutePreferences options){
        prefs.edit().putBoolean(RoutePreferences.MOTORWAYS_KEY,options.avoidMotorways)
                .putBoolean(RoutePreferences.FERRIES_KEY,options.avoidFerries)
                .putBoolean(RoutePreferences.UNPAVED_KEY,options.avoidUnpaved)
                .putBoolean(RoutePreferences.TOLLS_KEY,options.avoidTolls).apply();
    }
    void rememberArea(double lat,double lon,long now){
        prefs.edit().putFloat("last_map_lat",(float)(Math.round(lat*100.0)/100.0))
                .putFloat("last_map_lon",(float)(Math.round(lon*100.0)/100.0))
                .putLong("last_map_at",now).apply();
    }
    void rememberTrip(TomTomApi.Destination d,long now){
        if(d==null||d.point==null)return;
        prefs.edit().putString("unfinished_title",d.title).putString("unfinished_address",d.address==null?"":d.address)
                .putString("unfinished_lat",Double.toString(d.point.lat)).putString("unfinished_lon",Double.toString(d.point.lon))
                .putLong("unfinished_at",now).apply();
    }
    void forgetTrip(){prefs.edit().remove("unfinished_title").remove("unfinished_address").remove("unfinished_lat").remove("unfinished_lon").remove("unfinished_at").apply();}
}
