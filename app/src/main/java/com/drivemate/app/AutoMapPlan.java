package com.drivemate.app;

import java.util.*;

/**
 * Which map areas to fetch by themselves: the area around the phone and its neighbours, never more than a
 * small, fixed amount in one pass (Wi-Fi only, decided by the caller). Pure: only the entries given are used.
 */
final class AutoMapPlan {
    static final int MAX_PACKS=4;
    static final long MAX_BYTES=60L*1024*1024;
    private AutoMapPlan(){}
    /** New areas to download, nearest first: the smallest area covering {@code here}, then packs sharing a border with it.
     *  Areas already installed (any version, by id) are skipped. Empty when {@code here} is outside the catalog. */
    static List<NativeRegionPacks.Entry> wanted(Collection<NativeRegionPacks.Entry> catalog,Set<String> installedIds,GeoMath.Point here){
        if(here==null||!Double.isFinite(here.lat)||!Double.isFinite(here.lon))return Collections.emptyList();
        List<NativeRegionPacks.Entry> covering=new ArrayList<>();
        for(NativeRegionPacks.Entry e:catalog)if(e.covers(here))covering.add(e);
        if(covering.isEmpty())return Collections.emptyList();
        covering.sort(Comparator.comparingDouble((NativeRegionPacks.Entry e)->area(e)).thenComparing(e->e.id));
        NativeRegionPacks.Entry home=covering.get(0);
        List<NativeRegionPacks.Entry> next=new ArrayList<>();
        for(NativeRegionPacks.Entry e:catalog)if(NativeRegionPacks.adjacent(home,e))next.add(e);
        next.sort(Comparator.comparingDouble((NativeRegionPacks.Entry e)->distance(e,here)).thenComparing(e->e.id));
        List<NativeRegionPacks.Entry> order=new ArrayList<>();order.add(home);order.addAll(next);
        List<NativeRegionPacks.Entry> out=new ArrayList<>();long total=0;
        for(NativeRegionPacks.Entry e:order){
            if(installedIds.contains(e.id))continue;
            if(out.size()>=MAX_PACKS||total+e.bytes>MAX_BYTES)break;
            out.add(e);total+=e.bytes;
        }
        return out;
    }
    private static double area(NativeRegionPacks.Entry e){return (e.bounds[2]-e.bounds[0])*(e.bounds[3]-e.bounds[1]);}
    private static double distance(NativeRegionPacks.Entry e,GeoMath.Point p){
        return GeoMath.distance(p,new GeoMath.Point((e.bounds[1]+e.bounds[3])/2,(e.bounds[0]+e.bounds[2])/2));
    }
}
