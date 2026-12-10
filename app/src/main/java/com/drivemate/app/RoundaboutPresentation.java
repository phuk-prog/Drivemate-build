package com.drivemate.app;

import java.util.Collections;
import java.util.List;

/** One mapped entry-to-exit path for both roundabout cards, including short first exits. */
final class RoundaboutPresentation {
    private RoundaboutPresentation() { }
    static int entry(List<TomTomApi.Instruction> steps,int index) {
        if(index<0||index>=steps.size())return -1;
        if("ROUNDABOUT_EXIT".equals(steps.get(index).maneuver)) {
            if(index==0)return -1;
            index--;
        }
        return index+1<steps.size()&&steps.get(index).maneuver.startsWith("ROUNDABOUT")
                &&!"ROUNDABOUT_EXIT".equals(steps.get(index).maneuver)
                &&"ROUNDABOUT_EXIT".equals(steps.get(index+1).maneuver)?index:-1;
    }
    static List<GeoMath.Point> path(TomTomApi.Route route,int index) {
        int entry=entry(route.instructions,index);
        if(entry<0)return Collections.emptyList();
        double at=route.instructionOffsets[entry],exit=route.instructionOffsets[entry+1];
        if(!Double.isFinite(at)||!Double.isFinite(exit)||exit<=at)return Collections.emptyList();
        double previous=entry>0?route.instructionOffsets[entry-1]:0;
        double next=entry+2<route.instructions.size()?route.instructionOffsets[entry+2]:route.renderGeometry.length;
        double from=Math.max(previous,at-25),to=Math.min(next,exit+35);
        if(at-from<3||to-exit<3)return Collections.emptyList();
        return route.renderGeometry.slice(from,to);
    }
    static float[] trace(List<GeoMath.Point> path) {
        if(path==null||path.size()<3)return null;
        GeoMath.Point origin=path.get(0);
        double length=GeoMath.length(path);
        if(!Double.isFinite(length)||length<10)return null;
        double heading=Math.toRadians(GeoMath.bearingDegrees(origin,GeoMath.pointAtDistance(path,Math.min(10,length/4))));
        float[] xy=new float[path.size()*2];float minX=Float.POSITIVE_INFINITY,maxX=Float.NEGATIVE_INFINITY,minY=minX,maxY=maxX;
        for(int i=0;i<path.size();i++){
            GeoMath.Point p=path.get(i);
            double east=(p.lon-origin.lon)*111000*Math.cos(Math.toRadians(origin.lat)),north=(p.lat-origin.lat)*111000;
            float x=(float)(east*Math.cos(heading)-north*Math.sin(heading));
            float y=(float)(-east*Math.sin(heading)-north*Math.cos(heading));
            if(!Float.isFinite(x)||!Float.isFinite(y))return null;
            xy[i*2]=x;xy[i*2+1]=y;minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);
        }
        float scale=44/Math.max(1,Math.max(maxX-minX,maxY-minY));
        for(int i=0;i<xy.length;i+=2){xy[i]=32+(xy[i]-(minX+maxX)/2)*scale;xy[i+1]=32+(xy[i+1]-(minY+maxY)/2)*scale;}
        return xy;
    }
}
