package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DriveTraceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @After public void tearDown() { DriveTrace.end(); }

    private static List<String> lines(File f) throws Exception {
        return Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
    }

    @Test public void doesNothingUnlessStarted() {
        assertFalse(DriveTrace.isActive());
        DriveTrace.fix(1, 2, 3, 4, 5, "MATCHED", true, 6, 7, "x");
        DriveTrace.voice("START", "x");
        DriveTrace.note("TRIP_END", "x");
        assertFalse(DriveTrace.isActive());
    }

    @Test public void writesHeaderFixVoiceAndNoteRows() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# test");
        assertTrue(DriveTrace.isActive());
        DriveTrace.fix(53.382607, -2.201061, 7, 8.5, 90, "OUTSIDE_WINDOW", false, 120.4, 18.2, "Turn right, St Margarets Road");
        DriveTrace.voice("DROPPED", "Mapped zebra crossing ahead");
        DriveTrace.note("POSITION_LOST", "Position not confirmed on route");
        DriveTrace.end();
        assertFalse(DriveTrace.isActive());
        List<String> l = lines(f);
        assertEquals("# test", l.get(0));
        assertEquals(DriveTrace.COLUMNS, l.get(1));
        assertTrue(l.get(2), l.get(2).contains(",FIX,53.382607,-2.201061,7,8.5,90,OUTSIDE_WINDOW,no,120,18.2,"));
        assertTrue(l.get(2), l.get(2).endsWith("\"Turn right, St Margarets Road\""));
        assertTrue(l.get(3), l.get(3).contains(",VOICE:DROPPED,,,,,,,,,,Mapped zebra crossing ahead"));
        assertTrue(l.get(4), l.get(4).contains(",POSITION_LOST,"));
    }

    @Test public void startingAgainReplacesTheEarlierTrace() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# one");
        DriveTrace.voice("START", "first");
        DriveTrace.begin(f, "# two");
        DriveTrace.voice("START", "second");
        DriveTrace.end();
        String all = String.join("\n", lines(f));
        assertTrue(all.contains("# two"));
        assertFalse(all.contains("first"));
        assertTrue(all.contains("second"));
    }

    @Test public void csvQuotesAndNumbersAreSafe() {
        assertEquals("plain", DriveTrace.csv("plain"));
        assertEquals("\"a, b\"", DriveTrace.csv("a, b"));
        assertEquals("\"say \"\"hi\"\"\"", DriveTrace.csv("say \"hi\""));
        assertEquals("a b", DriveTrace.csv("a\nb"));
        assertEquals("", DriveTrace.csv(null));
        assertEquals("", DriveTrace.num(Double.NaN, 1));
        assertEquals("", DriveTrace.num(Double.POSITIVE_INFINITY, 1));
        assertEquals("12.35", DriveTrace.num(12.345678, 2));
    }

    @Test public void fileSizeIsCappedWithANote() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# cap");
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 100; i++) pad.append('x');
        for (int i = 0; i < 20000; i++) DriveTrace.voice("START", "row-" + i + " " + pad);
        DriveTrace.end();
        assertTrue(f.length() <= DriveTrace.MAX_BYTES + 200);
        assertTrue(String.join("\n", lines(f)).contains("size limit reached"));
    }

    @Test public void exportKeepsTheHeaderAndTheNewestRows() throws Exception {
        File f = folder.newFile("trace.csv");
        DriveTrace.begin(f, "# long");
        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < 60; i++) pad.append('y');
        for (int i = 0; i < 8000; i++) DriveTrace.voice("START", "row-" + i + " " + pad);
        DriveTrace.end();
        String out = DriveTrace.export(f);
        assertTrue(out.length() <= DriveTrace.SHARE_CHARS + 100);
        assertTrue(out.startsWith("# long"));
        assertTrue(out.contains(DriveTrace.COLUMNS));
        assertTrue(out.contains("older rows omitted"));
        assertTrue(out.contains("row-7999 "));
        assertFalse(out.contains("row-0 "));
    }

    @Test public void exportOfAMissingFileIsEmpty() {
        assertEquals("", DriveTrace.export(new File(folder.getRoot(), "none.csv")));
        assertEquals("", DriveTrace.export(null));
    }
}
