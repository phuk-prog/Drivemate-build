package com.drivemate.app;
import android.app.Instrumentation;
import android.content.*;
import android.net.ConnectivityManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.os.SystemClock;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicReference;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;
@android.annotation.TargetApi(29) // This instrumentation gate runs on API 34.
public class TomTomFallbackDeviceTest {
    private static EditText edit(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){EditText found=edit(group.getChildAt(i));if(found!=null)return found;}}
        return null;
    }
    private static View findDialog(){
        for(View root:WindowInspector.getGlobalWindowViews())
            if(root.isShown()&&root.getWidth()>0&&root.findViewById(android.R.id.button1)!=null&&edit(root)!=null)return root;
        return null;
    }
    private static View awaitDialog(Instrumentation ins){
        AtomicReference<View> found=new AtomicReference<>();long end=SystemClock.elapsedRealtime()+5000;
        while(SystemClock.elapsedRealtime()<end){
            ins.runOnMainSync(()->found.set(findDialog()));
            if(found.get()!=null)return found.get();
            SystemClock.sleep(50);
        }
        throw new AssertionError("Key-entry dialog was not visibly laid out within 5 seconds");
    }
    private static boolean containsText(View view,String text){
        if(view instanceof TextView&&text.contentEquals(((TextView)view).getText()))return true;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)if(containsText(group.getChildAt(i),text))return true;}
        return false;
    }
    @Test public void optionalKeyCanBeEnabledAndRemovedOffline()throws Exception{
        Instrumentation ins=InstrumentationRegistry.getInstrumentation();Context app=ins.getTargetContext();
        assertNull(((ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetwork());
        assertEquals("Emulator must grant location permission before opening the key dialog",android.content.pm.PackageManager.PERMISSION_GRANTED,
                app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION));
        SharedPreferences prefs=app.getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);
        prefs.edit().remove("incident_enhancement_key").putBoolean("incident_enhancement_consent",false).commit();
        MainActivity activity=(MainActivity)ins.startActivitySync(new Intent(app,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            java.lang.reflect.Method key=MainActivity.class.getDeclaredMethod("onlineKey");key.setAccessible(true);
            java.lang.reflect.Method dialog=MainActivity.class.getDeclaredMethod("showKeyDialog");dialog.setAccessible(true);
            assertEquals("",key.invoke(activity));
            ins.runOnMainSync(()->{try{dialog.invoke(activity);}catch(Exception failure){throw new RuntimeException(failure);}});
            View first=awaitDialog(ins);
            ins.runOnMainSync(()->{
                assertTrue("Key dialog title is missing",containsText(first,"Optional TomTom fallback and traffic"));
                EditText input=edit(first);assertNotNull("No API key entry",input);assertTrue(input.isShown());
                View enable=first.findViewById(android.R.id.button1);assertTrue(enable.isShown());assertTrue(enable.isEnabled());
                input.setText("synthetic-test-key");assertTrue(enable.performClick());
            });
            ins.waitForIdleSync();assertTrue(prefs.getBoolean("incident_enhancement_consent",false));assertEquals("synthetic-test-key",key.invoke(activity));
            ins.runOnMainSync(()->{try{dialog.invoke(activity);}catch(Exception failure){throw new RuntimeException(failure);}});
            View second=awaitDialog(ins);
            ins.runOnMainSync(()->{
                View disable=second.findViewById(android.R.id.button3);assertTrue(disable.isShown());assertTrue(disable.isEnabled());
                assertTrue(disable.performClick());
            });
            ins.waitForIdleSync();assertEquals("",key.invoke(activity));assertFalse(prefs.contains("incident_enhancement_key"));assertFalse(prefs.getBoolean("incident_enhancement_consent",true));
        }finally{prefs.edit().remove("incident_enhancement_key").putBoolean("incident_enhancement_consent",false).commit();ins.runOnMainSync(activity::finish);}
    }
}
