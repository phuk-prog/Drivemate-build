package com.drivemate.app;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Accessibility audit of the main screen (quality-lab B11). Action labels and touch targets are enforced; typography findings remain reported.
 * For every visible view: clickable without a spoken label (TalkBack says nothing), touch target under 48 dp,
 * text under 12 sp, and text cut off (ellipsized) at the current font scale. Run at font scale 1.0 and 2.0 by
 * tools/run_unified_zoom_test.sh. One "A11yAudit: RESULT {...}" line and files/a11y/audit-<scale>.json.
 */
public class AccessibilityAuditTest {
    @Test public void mainScreen() throws Exception {
        Instrumentation ins = InstrumentationRegistry.getInstrumentation();
        Context app = ins.getTargetContext();
        MainActivity a = (MainActivity) ins.startActivitySync(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            SystemClock.sleep(4000);
            ins.waitForIdleSync();
            AtomicReference<JSONObject> out = new AtomicReference<>();
            ins.runOnMainSync(() -> {
                try { out.set(audit(a)); } catch (Exception e) { throw new RuntimeException(e); }
            });
            JSONObject r = out.get();
            assertNotNull(r);
            float scale = app.getResources().getConfiguration().fontScale;
            r.put("fontScale", scale);
            File dir = new File(app.getExternalFilesDir(null), "a11y");
            assertTrue(dir.isDirectory() || dir.mkdirs());
            try (FileOutputStream f = new FileOutputStream(new File(dir, "audit-" + scale + ".json"))) { f.write(r.toString(1).getBytes("UTF-8")); }
            JSONObject summary = new JSONObject(r.toString());
            for (String k : new String[]{"unlabelled", "smallTargets", "smallText", "cutOff"}) summary.put(k, r.getJSONArray(k).length());
            Log.i("A11yAudit", "RESULT " + summary);
            // The offending views by name (artifacts are not readable from chat sessions; the log is).
            for (String k : new String[]{"unlabelled", "smallTargets", "smallText", "cutOff"})
                for (int i = 0; i < r.getJSONArray(k).length(); i++) Log.i("A11yAudit", "ISSUE " + scale + " " + k + ": " + r.getJSONArray(k).getString(i));
            assertTrue("no views audited", r.getInt("viewsChecked") > 10);
            assertTrue("Clickable views need spoken labels: "+r.getJSONArray("unlabelled"),r.getJSONArray("unlabelled").length()==0);
            assertTrue("Clickable targets must be at least 48dp: "+r.getJSONArray("smallTargets"),r.getJSONArray("smallTargets").length()==0);
        } finally {
            ins.runOnMainSync(a::finish);
            SystemClock.sleep(800);
        }
    }

    static JSONObject audit(MainActivity a) throws Exception {
        float density = a.getResources().getDisplayMetrics().density;
        float scaled = a.getResources().getDisplayMetrics().scaledDensity;
        JSONArray unlabelled = new JSONArray(), smallTargets = new JSONArray(), smallText = new JSONArray(), cutOff = new JSONArray();
        int[] checked = {0};
        walk(a.getWindow().getDecorView(), v -> {
            if (v.getVisibility() != View.VISIBLE || !v.isShown() || v.getWidth() == 0 || v.getHeight() == 0) return;
            checked[0]++;
            String id = describe(v);
            boolean clickable = v.isClickable() || v.isLongClickable();
            CharSequence label = v.getContentDescription();
            if (label == null || label.length() == 0) label = v instanceof TextView ? ((TextView) v).getText() : null;
            // A text field's hint ("Where to?") is what TalkBack reads when it is empty.
            if ((label == null || label.length() == 0) && v instanceof TextView) label = ((TextView) v).getHint();
            if (clickable && (label == null || label.toString().trim().isEmpty()) && !hasLabelledChild(v)) unlabelled.put(id);
            if (clickable && !AccessibilityPolicy.targetFits(v.getWidth()/density,v.getHeight()/density))
                smallTargets.put(id + " " + Math.round(v.getWidth() / density) + "x" + Math.round(v.getHeight() / density) + "dp");
            if (v instanceof TextView && ((TextView) v).getText().length() > 0) {
                TextView t = (TextView) v;
                float sp = t.getTextSize() / scaled;
                if (sp < 12f - .01f) smallText.put(id + " " + Math.round(sp * 10) / 10f + "sp");
                android.text.Layout l = t.getLayout();
                if (l != null && l.getLineCount() > 0 && l.getEllipsisCount(l.getLineCount() - 1) > 0) cutOff.put(id);
            }
        });
        return new JSONObject().put("viewsChecked", checked[0]).put("unlabelled", unlabelled).put("smallTargets", smallTargets)
                .put("smallText", smallText).put("cutOff", cutOff);
    }

    interface Visit { void at(View v); }

    static void walk(View v, Visit visit) {
        visit.at(v);
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), visit); }
    }

    static boolean hasLabelledChild(View v) {
        if (!(v instanceof ViewGroup)) return false;
        boolean[] found = {false};
        walk(v, c -> {
            if (c == v || found[0]) return;
            CharSequence d = c.getContentDescription();
            if (d != null && d.length() > 0 || c instanceof TextView && ((TextView) c).getText().toString().trim().length() > 0) found[0] = true;
        });
        return found[0];
    }

    static String describe(View v) {
        String name = v.getClass().getSimpleName();
        if (v.getId() != View.NO_ID) try { name += "#" + v.getResources().getResourceEntryName(v.getId()); } catch (Exception ignored) { }
        if (v instanceof TextView) { String t = ((TextView) v).getText().toString(); if (!t.isEmpty()) name += " '" + (t.length() > 24 ? t.substring(0, 24) + "…" : t) + "'"; }
        CharSequence d = v.getContentDescription();
        if (d != null && d.length() > 0) name += " [" + d + "]";
        return name;
    }
}
