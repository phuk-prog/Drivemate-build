package com.drivemate.app;

/** Immutable cumulative route timing. Interpolates only within the current segment;
 * a fast road behind the driver cannot erase slow roads still ahead. */
public final class RouteTiming {
    private final double[] metres,seconds;
    public RouteTiming(double[] metres,double[] seconds){
        if(metres==null||seconds==null||metres.length==0||metres.length!=seconds.length)
            throw new IllegalArgumentException("Missing route timing");
        this.metres=metres.clone();this.seconds=seconds.clone();
        for(int i=0;i<metres.length;i++){
            if(!Double.isFinite(metres[i])||!Double.isFinite(seconds[i])||metres[i]<0||seconds[i]<0
                    ||i>0&&(metres[i]<metres[i-1]||seconds[i]<seconds[i-1]))
                throw new IllegalArgumentException("Invalid cumulative route timing");
        }
        if(metres[0]!=0||seconds[0]!=0)throw new IllegalArgumentException("Timing must start at zero");
    }
    static RouteTiming proportional(double length,int duration){
        return Double.isFinite(length)&&length>0&&duration>0
                ?new RouteTiming(new double[]{0,length},new double[]{0,duration})
                :new RouteTiming(new double[]{0},new double[]{0});
    }
    double length(){return metres[metres.length-1];}
    public long remainingSeconds(double along){
        if(!Double.isFinite(along))throw new IllegalArgumentException("Invalid route progress");
        double total=seconds[seconds.length-1];
        if(along<=0)return (long)Math.ceil(total);
        if(along>=length())return 0;
        int lo=0,hi=metres.length-1;
        while(lo+1<hi){int mid=(lo+hi)>>>1;if(metres[mid]<=along)lo=mid;else hi=mid;}
        double span=metres[hi]-metres[lo];
        double elapsed=seconds[lo]+(span>0?(along-metres[lo])/span:0)*(seconds[hi]-seconds[lo]);
        return Math.max(0,(long)Math.ceil(total-elapsed));
    }
}
