package com.drivemate.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Device-level launch smoke only. This does not measure route quality or app performance.
 */
@RunWith(AndroidJUnit4.class)
public final class Phase0AppLaunchSmokeTest {
    @Test
    public void launcherActivityOpensAndAttachesWindow() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());

        assertNotNull("Debug app must declare a launcher activity", launch);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);

        Activity activity = instrumentation.startActivitySync(launch);
        assertNotNull("Launcher intent must return an activity", activity);
        try {
            instrumentation.waitForIdleSync();
            assertEquals("Launcher must open DriveMate's main screen", MainActivity.class, activity.getClass());
            assertFalse("Main screen must remain open", activity.isFinishing());
            View decor = activity.getWindow().getDecorView();
            assertNotNull("Activity must create a window decor view", decor);
            assertTrue("Activity window must attach to the emulator display", decor.isAttachedToWindow());
        } finally {
            activity.finish();
            instrumentation.waitForIdleSync();
        }
    }
}
