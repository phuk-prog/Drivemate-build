package com.drivemate.app;

import java.util.List;

/** Advance notice only for explicit, adjacent, unambiguous route speed sections. */
final class SpeedChangeAwareness {
    static final class Change {
        final double offset;
        final int kmh;
        Change(double offset, int kmh) { this.offset=offset; this.kmh=kmh; }
    }
    private double lastOffset=Double.NaN;
    private int lastLimit=-1;
    private RouteIntelligence.SpeedSection previous;
    private double previousAlong=Double.NaN;
    private long previousAt=-1;
    private Change pendingEntry;
    private boolean entryConfirmed;
    synchronized void reset(){lastOffset=Double.NaN;lastLimit=-1;clearEntry();}
    synchronized void clearEntry(){previous=null;previousAlong=Double.NaN;previousAt=-1;pendingEntry=null;entryConfirmed=false;}
    /** Entry requires recent trusted fixes on explicitly adjacent sections. */
    synchronized void observeEntry(List<RouteIntelligence.SpeedSection> sections,RouteIntelligence.SpeedSection current,double along,long now){
        entryConfirmed=false;
        if(!Double.isFinite(along)||now<0){clearEntry();return;}
        if(previous!=null&&(now<previousAt||now-previousAt>12000||along<previousAlong||along-previousAlong>180))clearEntry();
        if(pendingEntry!=null&&(along-pendingEntry.offset>100||(current!=null&&current.kmh!=pendingEntry.kmh)))pendingEntry=null;
        if(current==null)return;
        if(previous!=null&&previous.kmh!=current.kmh){
            Change c=next(sections,previous,previousAlong,0);
            if(c!=null&&c.kmh==current.kmh&&Math.abs(c.offset-current.start)<=1&&along>=c.offset+3&&along-c.offset<=100)pendingEntry=c;
        }
        entryConfirmed=pendingEntry!=null&&current.kmh==pendingEntry.kmh;
        previous=current;previousAlong=along;previousAt=now;
    }
    synchronized Change pendingEntry(){return entryConfirmed?pendingEntry:null;}
    synchronized void entryAnnounced(){pendingEntry=null;entryConfirmed=false;}
    synchronized boolean shouldAnnounce(Change c){
        if(c==null || (Double.isFinite(lastOffset) && Math.abs(c.offset-lastOffset)<5 && c.kmh==lastLimit)) return false;
        lastOffset=c.offset;lastLimit=c.kmh;return true;
    }
    /** About 500 yd: where the single spoken heads-up is given. */
    static final double ANNOUNCE_METRES=460;

    /**
     * The one thing said about a limit change, e.g. "Speed limit increases to 40 in 500 yards at the junction."
     * Nothing is said again on entry: the limit sign on the map shows the new limit.
     */
    static String phrase(Change c,int currentKmh,double aheadMetres,boolean atJunction,boolean metric){
        if(c==null||!Double.isFinite(aheadMetres)||aheadMetres<0)return "";
        int shown=metric?c.kmh:(int)Math.round(c.kmh/1.609344);
        String verb=currentKmh<=0||currentKmh==c.kmh?"changes":c.kmh<currentKmh?"reduces":"increases";
        return "Speed limit "+verb+" to "+shown+" in "+NavigationUnits.spokenDistance(aheadMetres,metric)
                +(atJunction?" at the junction.":".");
    }
    static Change next(List<RouteIntelligence.SpeedSection> sections, RouteIntelligence.SpeedSection current,
                       double progress, double speedMps) {
        if(sections==null || current==null || !Double.isFinite(progress) || !Double.isFinite(current.end)) return null;
        double speed=Double.isFinite(speedMps)?Math.max(0,speedMps):0;
        // One heads-up about 500 yd before the change (further at motorway speed), like a sign ahead.
        double horizon=Math.max(ANNOUNCE_METRES, Math.min(900, speed*16));
        double distance=current.end-progress;
        if(distance<=0 || distance>horizon) return null;
        RouteIntelligence.SpeedSection next=null;
        for(RouteIntelligence.SpeedSection section:sections){
            if(section==current || !Double.isFinite(section.start) || !Double.isFinite(section.end)
                    || section.end<=section.start || section.kmh<5 || section.kmh>140) continue;
            if(section.start<current.end-1 && section.end>current.end-1 && section.kmh!=current.kmh) return null;
            if(Math.abs(section.start-current.end)>1 || section.end<section.start+6) continue;
            if(next!=null && next.kmh!=section.kmh) return null;
            next=section;
        }
        if(next==null || next.kmh==current.kmh) return null;
        for(RouteIntelligence.SpeedSection section:sections)
            if(section!=next && section!=current && section.start<next.start+6
                    && section.end>next.start+1 && section.kmh!=next.kmh) return null;
        return new Change(next.start,next.kmh);
    }
}
