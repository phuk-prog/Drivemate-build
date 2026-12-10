package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.File;
import java.util.List;
import org.junit.Test;

/** After-journey problem reports (B10): parked-only, privacy-limited, capped. */
public class ProblemReportTest {
    static final long NOON_2026_12_05 = 1796475000000L; // a time of day that must never appear

    @Test public void reportsOnlyWhenNotGuidingAndParked() {
        assertTrue(ProblemReport.canReport(false, true, 0));
        assertTrue(ProblemReport.canReport(false, true, 1.4));
        assertTrue(ProblemReport.canReport(false, false, 0));          // no speed reading: not moving as far as the phone knows
        assertFalse(ProblemReport.canReport(true, true, 0));           // guidance running
        assertFalse(ProblemReport.canReport(false, true, 1.5));        // moving
        assertFalse(ProblemReport.canReport(false, true, 20));
    }

    @Test public void locationIsRoundedToAbout100MetresAndNothingElseIsKept() {
        String r = ProblemReport.format(ProblemReport.Kind.SPEED_LIMIT, 52.636912345, -1.139798765, "30 not 40", "2.3.17", NOON_2026_12_05);
        assertEquals("2026-12-05 | 2.3.17 | SPEED_LIMIT | 52.637,-1.140 | 30 not 40", r);
        assertFalse(r.contains("52.6369"));
        assertFalse(r.matches(".*\\d{2}:\\d{2}.*"));                   // no time of day
    }

    @Test public void missingFixIsKeptWithoutALocation() {
        assertTrue(ProblemReport.format(ProblemReport.Kind.LANE, Double.NaN, Double.NaN, "", "2.3.17", NOON_2026_12_05).contains("| no-location |"));
        assertTrue(ProblemReport.format(ProblemReport.Kind.LANE, 95, 0, "", "2.3.17", NOON_2026_12_05).contains("| no-location |"));
    }

    @Test public void noteIsOneShortLineWithoutSeparators() {
        assertEquals("a b c", ProblemReport.cleanNote("a\n\tb | | c"));
        assertEquals("", ProblemReport.cleanNote(null));
        StringBuilder long_ = new StringBuilder();
        for (int i = 0; i < 400; i++) long_.append('x');
        assertEquals(ProblemReport.MAX_NOTE, ProblemReport.cleanNote(long_.toString()).length());
        String r = ProblemReport.format(ProblemReport.Kind.OTHER, 51, 0, "line1\nline2", "v", NOON_2026_12_05);
        assertEquals(1, r.split("\n").length);
        assertEquals(5, r.split(" \\| ").length);
    }

    @Test public void versionIsSanitised() {
        assertTrue(ProblemReport.format(ProblemReport.Kind.OTHER, 51, 0, "", "2.3 17;x", NOON_2026_12_05).contains("| 2.3_17_x |"));
        assertTrue(ProblemReport.format(ProblemReport.Kind.OTHER, 51, 0, "", null, NOON_2026_12_05).contains("| unknown |"));
    }

    @Test public void keepsNewestRecordsAndClears() throws Exception {
        File f = File.createTempFile("problems", ".txt");
        try {
            for (int i = 0; i < ProblemReport.MAX_RECORDS + 5; i++) ProblemReport.append(f, "r" + i);
            List<String> all = ProblemReport.read(f);
            assertEquals(ProblemReport.MAX_RECORDS, all.size());
            assertEquals("r5", all.get(0));
            assertEquals("r" + (ProblemReport.MAX_RECORDS + 4), all.get(all.size() - 1));
            ProblemReport.clear(f);
            assertTrue(ProblemReport.read(f).isEmpty());
        } finally { f.delete(); }
    }

    @Test public void exportSaysWhatIsInsideAndHandlesEmpty() {
        assertTrue(ProblemReport.export(java.util.Collections.<String>emptyList()).contains("No reports saved."));
        String out = ProblemReport.export(java.util.Arrays.asList("a", "b"));
        assertTrue(out.contains("no route or journey"));
        assertTrue(out.endsWith("a\nb\n"));
    }

    @Test public void everyKindHasALabel() {
        for (ProblemReport.Kind k : ProblemReport.Kind.values()) assertFalse(k.label.isEmpty());
        assertEquals(5, ProblemReport.Kind.values().length);
    }
}
