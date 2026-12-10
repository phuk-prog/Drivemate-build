package com.drivemate.app;

/** User-visible confidence, independent of a smooth marker or satellite count. */
final class GpsConfidence {
    enum State { GOOD, LOW_ACCURACY, ESTIMATED, LOST }
    private GpsConfidence(){}
    static State state(long age,float accuracy,boolean estimated){
        if(estimated)return State.ESTIMATED;
        if(age<0||age>LocationThresholds.GPS_LOST_AFTER_MS)return State.LOST;
        return age<=3000&&Float.isFinite(accuracy)&&accuracy>=0&&accuracy<=25?State.GOOD:State.LOW_ACCURACY;
    }
    static String label(State state){switch(state){case GOOD:return "Good fix";case LOW_ACCURACY:return "Low accuracy";case ESTIMATED:return "Estimated · no GPS";default:return "GPS lost · waiting for signal";}}
}
