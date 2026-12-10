package com.drivemate.app;

/** A route's traffic timestamp is source evidence; an incident icon or network connection is not. */
public final class TrafficTimingPolicy {
    private TrafficTimingPolicy(){}
    public static final long MAX_AGE_MS=480000;
    public static boolean fresh(boolean trafficSource,long fetched,long now){
        return trafficSource&&fetched>0&&now>=fetched&&now-fetched<=MAX_AGE_MS;
    }
    public static String label(boolean trafficSource,long fetched,long now){
        if(!trafficSource)return "Estimate · no live traffic";
        if(!fresh(true,fetched,now))return "Traffic outdated · ETA estimated";
        long minutes=(now-fetched)/60000;
        return minutes==0?"Traffic estimate · updated just now":"Traffic estimate · updated "+minutes+" min ago";
    }
}
