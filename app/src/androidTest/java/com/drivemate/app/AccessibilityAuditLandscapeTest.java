package com.drivemate.app;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Landscape variant of the main-screen accessibility audit (quality-lab 4.2). The activity is rotated, which recreates it,
 * and the same audit runs on the new instance. Unlabelled clickable views must be zero; small targets, small text and cut-off
 * text are reported ("A11yAudit: LANDSCAPE ...") so a landscape-only problem is visible without blocking.
 * Tablet sizes are covered by running this class on a tablet-sized emulator profile, not by a separate test.
 */
public class AccessibilityAuditLandscapeTest {
    @Test public void mainScreenLandscape() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        Instrumentation.ActivityMonitor monitor = ins.addMonitor(MainActivity.class.getName(), null, false);
        MainActivity first = (MainActivity) ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        MainActivity a = first;
        try {
            SystemClock.sleep(3000);
            ins.runOnMainSync(() -> first.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            ins.waitForIdleSync();
            // Recreated on rotation: take the newest instance.
            for (int i = 0; i < 20; i++) {
                SystemClock.sleep(500);
                if (monitor.getLastActivity() instanceof MainActivity) a = (MainActivity) monitor.getLastActivity();
                if (a != first && a.getResources().getDisplayMetrics().widthPixels > a.getResources().getDisplayMetrics().heightPixels) break;
            }
            SystemClock.sleep(2500);
            ins.waitForIdleSync();
            final MainActivity shown = a;
            AtomicReference<JSONObject> out = new AtomicReference<>();
            ins.runOnMainSync(() -> {
                try { out.set(AccessibilityAuditTest.audit(shown)); } catch (Exception e) { throw new RuntimeException(e); }
            });
            JSONObject r = out.get();
            assertNotNull(r);
            boolean landscape = shown.getResources().getDisplayMetrics().widthPixels > shown.getResources().getDisplayMetrics().heightPixels;
            JSONObject summary = new JSONObject();
            for (String k : new String[]{"unlabelled", "smallTargets", "smallText", "cutOff"}) summary.put(k, r.getJSONArray(k).length());
            Log.i("A11yAudit", "LANDSCAPE " + landscape + " " + summary);
            for (String k : new String[]{"unlabelled", "smallTargets", "smallText", "cutOff"})
                for (int i = 0; i < r.getJSONArray(k).length(); i++) Log.i("A11yAudit", "LANDSCAPE ISSUE " + k + ": " + r.getJSONArray(k).getString(i));
            assertTrue("rotation did not happen", landscape);
            assertTrue("no views audited", r.getInt("viewsChecked") > 10);
            assertTrue("Clickable views need spoken labels: " + r.getJSONArray("unlabelled"), r.getJSONArray("unlabelled").length() == 0);
        } finally {
            final MainActivity last = a;
            ins.runOnMainSync(() -> { last.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED); last.finish(); });
            ins.removeMonitor(monitor);
            SystemClock.sleep(800);
        }
    }
}
