package com.drivemate.app;

import org.junit.Test;

import java.io.File;
import java.util.List;

import static org.junit.Assert.*;

public class CrashLogTest {
    @Test public void recordKeepsClassesAndAppFramesButNotMessageOrTime() {
        Throwable t = new IllegalStateException("No road near 53.4808,-2.2426 at 12 Oak Street");
        String r = CrashLog.format(t, "2.3.17", 1764892800000L);
        assertTrue(r.startsWith("2025-12-05 | 2.3.17 | java.lang.IllegalStateException | "));
        assertFalse(r.contains("Oak Street"));
        assertFalse(r.contains("53.48"));
        assertFalse(r.matches(".*\\d{2}:\\d{2}.*"));
    }

    @Test public void rootCauseIsReportedAndVersionIsSanitised() {
        Throwable t = new RuntimeException("outer", new ArithmeticException("inner secret"));
        String r = CrashLog.format(t, "2.3 17;\n", 0L);
        assertTrue(r.contains("java.lang.RuntimeException | java.lang.ArithmeticException"));
        assertFalse(r.contains("secret"));
        assertEquals(1, r.split("\n").length);
    }

    @Test public void logIsCappedAndClearable() throws Exception {
        File f = File.createTempFile("crash", ".txt");
        try {
            for (int i = 0; i < CrashLog.MAX_RECORDS + 5; i++) CrashLog.append(f, "r" + i);
            List<String> all = CrashLog.read(f);
            assertEquals(CrashLog.MAX_RECORDS, all.size());
            assertEquals("r5", all.get(0));
            CrashLog.clear(f);
            assertTrue(CrashLog.read(f).isEmpty());
            assertTrue(CrashLog.report(CrashLog.read(f)).contains("No crashes recorded."));
        } finally { f.delete(); }
    }
}
