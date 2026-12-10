package com.drivemate.app;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** Every turn the router may take must be legal: banned turns, mandatory turns and U-turns. */
public class TurnLegalityTest {
    private static final int NO = 1, ONLY = 2, NO_U = 3, ONLY_U = 4;
    private static final long PREV = 1, NEXT = 2, FROM_WAY = 10, LEFT = 20, STRAIGHT = 21, RIGHT = 22;

    private static List<long[]> rules(long[]... r) { return new ArrayList<>(Arrays.asList(r)); }

    @Test public void withNoRulesEveryForwardTurnIsAllowed() {
        List<long[]> none = Collections.emptyList();
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, LEFT, none));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, STRAIGHT, none));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, RIGHT, none));
    }

    @Test public void aUTurnIsNeverAllowedWithoutAnExplicitRule() {
        assertFalse(LocalRoutingPilot.allowed(PREV, PREV, LEFT, Collections.emptyList()));
        assertFalse(LocalRoutingPilot.allowed(PREV, PREV, FROM_WAY, rules(new long[]{LEFT, NO})));
    }

    @Test public void noLeftTurnBansOnlyThatTurn() {
        List<long[]> r = rules(new long[]{LEFT, NO});
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, LEFT, r));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, STRAIGHT, r));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, RIGHT, r));
    }

    @Test public void severalBansAllApply() {
        List<long[]> r = rules(new long[]{LEFT, NO}, new long[]{RIGHT, NO});
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, LEFT, r));
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, RIGHT, r));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, STRAIGHT, r));
    }

    @Test public void aMandatoryTurnForbidsEveryOtherExit() {
        List<long[]> r = rules(new long[]{STRAIGHT, ONLY});
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, STRAIGHT, r));
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, LEFT, r));
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, RIGHT, r));
    }

    @Test public void aBanBeatsAMandatoryRuleForTheSameExit() {
        List<long[]> r = rules(new long[]{STRAIGHT, ONLY}, new long[]{STRAIGHT, NO});
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, STRAIGHT, r));
    }

    @Test public void noUTurnRuleOnlyBansTheTurnBackOntoTheSameRoad() {
        List<long[]> r = rules(new long[]{FROM_WAY, NO_U});
        assertFalse(LocalRoutingPilot.allowed(PREV, PREV, FROM_WAY, r));
        assertTrue(LocalRoutingPilot.allowed(PREV, NEXT, FROM_WAY, r));
    }

    @Test public void anExplicitUTurnIsOnlyAllowedWhereTheRuleSaysSo() {
        List<long[]> r = rules(new long[]{FROM_WAY, ONLY_U});
        assertTrue(LocalRoutingPilot.allowed(PREV, PREV, FROM_WAY, r));
        assertFalse(LocalRoutingPilot.allowed(PREV, PREV, LEFT, r));
        assertFalse(LocalRoutingPilot.allowed(PREV, NEXT, LEFT, r));
    }
}
