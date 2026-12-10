package com.drivemate.app;

/** Display-only smoothing. The location worker may prepare against an immutable
 * snapshot; the ordered owner commits it or recomputes after a reset/new fix. */
public final class VehicleFilter {
    private static final class State {
        final GeoMath.Point point; final long time;
        State(GeoMath.Point point,long time){this.point=point;this.time=time;}
    }
    static final class Prepared {
        private final State base,next;
        private Prepared(State base,State next){this.base=base;this.next=next;}
    }
    private volatile State state = new State(null,0);
    Prepared prepare(GeoMath.Point fix,long timestamp,float accuracyMetres,float speedMetresPerSecond){
        State base=state;
        GeoMath.Point previous=base.point,result=fix;
        if(previous!=null&&timestamp>=base.time&&timestamp-base.time<=12000&&!(accuracyMetres>65)){
            double gap=GeoMath.distance(previous,fix);
            if(!(gap>Math.max(50,speedMetresPerSecond*4+30))){
                double alpha=speedMetresPerSecond<2?.28:.64;
                result=new GeoMath.Point(previous.lat+(fix.lat-previous.lat)*alpha,
                        previous.lon+(fix.lon-previous.lon)*alpha);
            }
        }
        return new Prepared(base,new State(result,timestamp));
    }
    public GeoMath.Point apply(GeoMath.Point fix,long timestamp,float accuracyMetres,float speedMetresPerSecond){
        return applyPrepared(fix,timestamp,accuracyMetres,speedMetresPerSecond,null);
    }
    GeoMath.Point applyPrepared(GeoMath.Point fix,long timestamp,float accuracyMetres,float speedMetresPerSecond,Prepared prepared){
        Prepared p=prepared!=null&&prepared.base==state?prepared:prepare(fix,timestamp,accuracyMetres,speedMetresPerSecond);
        state=p.next;return state.point;
    }
    public void reset(){state=new State(null,0);}
}
