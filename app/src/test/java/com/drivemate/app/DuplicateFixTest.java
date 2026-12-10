package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class DuplicateFixTest {
    @Test public void onlyNewerFixesPass() {
        assertTrue(LocationThresholds.newer(Long.MIN_VALUE, 1000));
        assertTrue(LocationThresholds.newer(1000, 2000));
        assertFalse(LocationThresholds.newer(2000, 2000));
        assertFalse(LocationThresholds.newer(2000, 1500));
        assertTrue("a clock reset is not stuck", LocationThresholds.newer(200_000, 1000));
    }
}
