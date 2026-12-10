package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

/**
 * Voice instruction timing as a driver experiences it: one GPS fix per second at a steady speed towards a
 * manoeuvre, through the real {@link NavigationSpeechState}. Quality-lab backlog B09.
 *
 * Budgets are the time left to the manoeuvre when each call starts, worst case over fix phase, from
 * 10 mph to 78 mph (4.5-35 m/s). Measured 30 Nov 2026: at 70 mph the approach call comes ~390 m before the
 * turn, ahead of the first motorway exit countdown marker (300 yards / 274 m).
 */
public class SpeechTimingTest {
    static final double EARLY_SECONDS = 28, APPROACH_SECONDS = 10, NOW_SECONDS = 2;

    /** Seconds before the manoeuvre at which each call is spoken, or NaN if it never is. */
    static double[] drive(float speed, double phase) {
        NavigationSpeechState state = new NavigationSpeechState();
        double[] at = {Double.NaN, Double.NaN, Double.NaN};   // early, approach, now
        int calls = 0;
        for (double d = 3000 + phase * speed; d > 0; d -= speed) {
            NavigationSpeechState.Turn t = state.turn(1, d, speed, DrivingVoicePolicy.FULL, "");
            int slot = t == NavigationSpeechState.Turn.EARLY ? 0 : t == NavigationSpeechState.Turn.APPROACH ? 1
                    : t == NavigationSpeechState.Turn.NOW ? 2 : -1;
            if (slot < 0) continue;
            assertTrue("each call once: " + t + " at " + speed + " m/s", Double.isNaN(at[slot]));
            at[slot] = d / speed; calls++;
        }
        assertEquals("early, approach and now at " + speed + " m/s", 3, calls);
        return at;
    }

    @Test public void everyCallLeavesEnoughTimeAtEverySpeed() {
        double worstEarly = 1e9, worstApproach = 1e9, worstNow = 1e9;
        for (float speed = 4.5f; speed <= 35f; speed += 0.5f)
            for (double phase = 0; phase < 1; phase += 0.1) {
                double[] t = drive(speed, phase);
                assertTrue("order early > approach > now", t[0] > t[1] && t[1] > t[2]);
                worstEarly = Math.min(worstEarly, t[0]); worstApproach = Math.min(worstApproach, t[1]); worstNow = Math.min(worstNow, t[2]);
            }
        assertTrue("early worst " + worstEarly, worstEarly >= EARLY_SECONDS);
        assertTrue("approach worst " + worstApproach, worstApproach >= APPROACH_SECONDS);
        assertTrue("now worst " + worstNow, worstNow >= NOW_SECONDS);
    }

    @Test public void motorwayApproachCallPrecedesTheExitCountdownMarkers() {
        float seventyMph = 31.3f;
        assertTrue(NavigationMatch.approachDistance(seventyMph) > 274);      // 300-yard marker
        assertTrue(NavigationMatch.earlyDistance(seventyMph) > 800);         // about half a mile
    }

    /** Voice modes: normal skips only the early call; alerts-only and silent speak no turn instructions. */
    @Test public void voiceModesSpeakTheDesignedCalls() {
        assertEquals("[APPROACH, NOW]", spoken(DrivingVoicePolicy.NORMAL).toString());
        assertEquals("[]", spoken(DrivingVoicePolicy.ALERTS_ONLY).toString());
        assertEquals("[]", spoken(DrivingVoicePolicy.SILENT).toString());
        assertEquals("[EARLY, APPROACH, NOW]", spoken(DrivingVoicePolicy.FULL).toString());
    }

    private static java.util.List<NavigationSpeechState.Turn> spoken(int mode) {
        NavigationSpeechState state = new NavigationSpeechState();
        java.util.List<NavigationSpeechState.Turn> out = new java.util.ArrayList<>();
        for (double d = 2000; d > 0; d -= 13.4) {
            NavigationSpeechState.Turn t = state.turn(1, d, 13.4f, mode, "");
            if (t != NavigationSpeechState.Turn.NONE) out.add(t);
        }
        return out;
    }
}
