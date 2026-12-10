package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class AccessibilityPolicyTest {
    @Test public void largeTextGetsFewerColumns(){
        assertEquals(3,AccessibilityPolicy.columns(330,1,6));
        assertEquals(1,AccessibilityPolicy.columns(330,2,6));
        assertEquals(3,AccessibilityPolicy.columns(600,2,6));
    }
    @Test public void targetsMustFitBothDimensions(){
        assertTrue(AccessibilityPolicy.targetFits(48,48));
        assertFalse(AccessibilityPolicy.targetFits(40,48));
        assertFalse(AccessibilityPolicy.targetFits(48,45));
        assertFalse(AccessibilityPolicy.targetFits(Double.NaN,48));
    }
}
