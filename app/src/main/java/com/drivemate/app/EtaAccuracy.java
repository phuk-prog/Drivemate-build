package com.drivemate.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Predicted versus actual trip time for finished trips (quality-lab 4.4). Numbers only: no places, coordinates or
 * times of day; the file stays on the device (tools/eta_report.py reads a copy pulled with adb). Only trips that
 * ended by arriving count, and a trip that was paused, resumed or implausibly short is ignored.
 */
final class EtaAccuracy {
    static final int MAX_SAMPLES=500;
    static final double MIN_PREDICTED=120;
    private double predicted=Double.NaN;private long startedMs=-1;
    synchronized void begin(double predictedSeconds,long nowMs){predicted=predictedSeconds;startedMs=nowMs;}
    synchronized void cancel(){predicted=Double.NaN;startedMs=-1;}
    /** Signed error in percent (positive = arrived later than predicted) as a JSON line, or null when not countable. */
    synchronized String finish(boolean arrived,long nowMs,long distanceMetres){
        double p=predicted;long s=startedMs;cancel();
        if(!arrived||!Double.isFinite(p)||p<MIN_PREDICTED||s<0||nowMs<=s)return null;
        double actual=(nowMs-s)/1000.0;
        return line(p,actual,distanceMetres);
    }
    static String line(double predicted,double actual,long distanceMetres){
        return String.format(Locale.ROOT,"{\"predicted_s\":%d,\"actual_s\":%d,\"distance_m\":%d,\"error_pct\":%.1f}",
            Math.round(predicted),Math.round(actual),Math.round(distanceMetres/100.0)*100,(actual-predicted)*100.0/predicted);
    }
    /** Appends one line, keeping the newest MAX_SAMPLES. */
    static void append(File file,String line)throws IOException{
        if(line==null)return;
        List<String> lines=new ArrayList<>(read(file));lines.add(line);
        while(lines.size()>MAX_SAMPLES)lines.remove(0);
        File tmp=new File(file.getPath()+".tmp");
        try(Writer w=new OutputStreamWriter(new FileOutputStream(tmp),StandardCharsets.UTF_8)){for(String l:lines)w.write(l+"\n");}
        if(!tmp.renameTo(file)){file.delete();if(!tmp.renameTo(file))throw new IOException("Cannot save ETA log");}
    }
    static List<String> read(File file)throws IOException{
        List<String> out=new ArrayList<>();if(!file.isFile())return out;
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(file),StandardCharsets.UTF_8))){
            String l;while((l=r.readLine())!=null)if(l.startsWith("{")&&l.endsWith("}"))out.add(l);
        }
        return out;
    }
    /** Percentile (0..100) by nearest rank over absolute errors; NaN when empty. */
    static double percentile(List<Double> errors,double p){
        if(errors.isEmpty())return Double.NaN;
        List<Double> a=new ArrayList<>();for(double e:errors)a.add(Math.abs(e));Collections.sort(a);
        int rank=(int)Math.ceil(p/100.0*a.size());return a.get(Math.max(0,Math.min(a.size()-1,rank-1)));
    }
}
