package com.drivemate.app;
import android.content.Context;
import android.content.pm.PackageManager;
import android.app.ActivityManager;
import android.os.Build;
import android.os.PowerManager;

/** Report capability, not a claim that any accelerator is faster or in use. */
final class ExecutionCapabilities {
    private ExecutionCapabilities(){}
    static String describe(Context context){
        PackageManager pm=context.getPackageManager();
        ActivityManager am=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        PowerManager power=(PowerManager)context.getSystemService(Context.POWER_SERVICE);
        boolean vk=pm.hasSystemFeature("android.hardware.vulkan.version");
        boolean nn=pm.hasSystemFeature("android.hardware.neuralnetworks");
        boolean audio=pm.hasSystemFeature("android.hardware.audio.low_latency");
        return "CPU logical processors "+Runtime.getRuntime().availableProcessors()
            +" / heap class "+(am==null?"unknown":am.getMemoryClass()+" MiB")
            +" / Vulkan advertised "+vk+" / neural-network feature advertised "+nn
            +" / low-latency audio advertised "+audio
            +" / power saver "+(power!=null&&power.isPowerSaveMode())
            +" / thermal "+(power!=null&&Build.VERSION.SDK_INT>=29?String.valueOf(power.getCurrentThermalStatus()):"unknown")
            +" / active: OpenGL ES and CPU; accelerator benefit unmeasured";
    }
}
