package com.drivemate.app;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

/** Shared process policy. Never throttles confirmed positioning or guidance. */
final class DriveResourceController {
    private static DriveResourceController instance;
    static synchronized DriveResourceController get(Context context){
        if(instance==null)instance=new DriveResourceController(context.getApplicationContext());
        return instance;
    }
    final int memoryClass;
    private final PowerManager power;
    private volatile int thermal;
    private volatile boolean saver;
    private volatile long pressureUntil;
    private DriveResourceController(Context app){
        ActivityManager am=(ActivityManager)app.getSystemService(Context.ACTIVITY_SERVICE);
        memoryClass=am==null?192:am.getMemoryClass();
        power=(PowerManager)app.getSystemService(Context.POWER_SERVICE);refreshPower();
    }
    void refreshPower(){
        if(power==null)return;
        try{saver=power.isPowerSaveMode();if(Build.VERSION.SDK_INT>=29)thermal=power.getCurrentThermalStatus();}
        catch(RuntimeException ignored){}
    }
    void pressure(){pressureUntil=SystemClock.elapsedRealtime()+60000;}
    boolean underPressure(){return SystemClock.elapsedRealtime()<pressureUntil;}
    boolean optionalAllowed(){return !underPressure()&&ArchitecturePolicy.speculativeAllowed(thermal,saver);}
    int cacheCount(int normal){return underPressure()?Math.max(1,normal/2):normal;}
    long cacheBytes(long normal){return underPressure()?Math.max(1,normal/2):normal;}
}
