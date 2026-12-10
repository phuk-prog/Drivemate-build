package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

/** The hold that keeps guidance on screen through a brief off-line fix at speed (slip road beside a motorway). */
public class WeakFixHoldTest {
    private static final NavigationMatch.Reason OUT = NavigationMatch.Reason.OUTSIDE_WINDOW;

    private static boolean hold(WeakFixHold h, long t) {
        return h.hold(true, false, true, true, 15f, OUT, 22, t);
    }

    @Test public void holdsABriefLossAtSpeedForUpToFourSeconds() {
        WeakFixHold h = new WeakFixHold();
        for (long t = 1000; t <= 5000; t += 1000) assertTrue("held at " + t, hold(h, t));
        assertFalse("not held once four seconds have passed", hold(h, 6000));
    }

    @Test public void ambiguousMatchesAreHeldToo() {
        assertTrue(new WeakFixHold().hold(true, false, true, true, 15f, NavigationMatch.Reason.AMBIGUOUS, 10, 1000));
    }

    @Test public void aConfidentFixStartsTheHoldAgain() {
        WeakFixHold h = new WeakFixHold();
        assertTrue(hold(h, 1000));
        assertFalse(hold(h, 7000));
        h.reset();
        assertTrue(hold(h, 20000));
    }

    @Test public void neverHoldsBeforeGuidanceWasConfirmed() {
        assertFalse(new WeakFixHold().hold(false, false, true, true, 15f, OUT, 22, 1000));
    }

    @Test public void neverHoldsWhenSlowOrWithoutSpeed() {
        assertFalse(new WeakFixHold().hold(true, false, true, true, 5f, OUT, 22, 1000));
        assertFalse(new WeakFixHold().hold(true, false, true, false, 0f, OUT, 22, 1000));
    }

    @Test public void neverHoldsPoorAccuracyOrRecovering() {
        assertFalse(new WeakFixHold().hold(true, false, true, true, 15f, NavigationMatch.Reason.POOR_ACCURACY, 22, 1000));
        assertFalse(new WeakFixHold().hold(true, false, true, true, 15f, NavigationMatch.Reason.RECOVERING, 22, 1000));
    }

    @Test public void neverHoldsFarOffRouteOrNotANumber() {
        assertFalse(new WeakFixHold().hold(true, false, true, true, 15f, OUT, 80, 1000));
        assertFalse(new WeakFixHold().hold(true, false, true, true, 15f, OUT, Double.NaN, 1000));
    }

    @Test public void neverHoldsWhileReroutingOrOnAStaleFix() {
        assertFalse(new WeakFixHold().hold(true, true, true, true, 15f, OUT, 22, 1000));
        assertFalse(new WeakFixHold().hold(true, false, false, true, 15f, OUT, 22, 1000));
    }

    @Test public void anIneligibleFixEndsTheHold() {
        WeakFixHold h = new WeakFixHold();
        assertTrue(hold(h, 1000));
        assertFalse(h.hold(true, false, true, true, 15f, NavigationMatch.Reason.POOR_ACCURACY, 22, 2000));
        assertTrue("a fresh hold window starts afterwards", hold(h, 3000));
        assertTrue(hold(h, 7000));
        assertFalse(hold(h, 7001));
    }
}
