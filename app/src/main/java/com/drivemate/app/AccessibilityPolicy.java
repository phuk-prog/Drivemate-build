package com.drivemate.app;

/** Shared dimensions and action-grid decisions, independent of Android views. */
public final class AccessibilityPolicy {
    private AccessibilityPolicy(){}
    public static final int MIN_TARGET_DP=48;
    public static final int MIN_TEXT_SP=12;
    public static int columns(int availableDp,float fontScale,int visible){
        if(visible<=0)return 1;
        double scale=Float.isFinite(fontScale)&&fontScale>0?Math.max(1,fontScale):1;
        return Math.max(1,Math.min(visible,(int)(Math.max(0,availableDp)/(96*scale))));
    }
    public static boolean targetFits(double widthDp,double heightDp){
        return Double.isFinite(widthDp)&&Double.isFinite(heightDp)&&widthDp>=MIN_TARGET_DP-0.5&&heightDp>=MIN_TARGET_DP-0.5;
    }
}
