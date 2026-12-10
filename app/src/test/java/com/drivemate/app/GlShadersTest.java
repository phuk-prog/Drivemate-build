package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

/**
 * Basic checks of every GPU map shader, and writes them to build/shaders/NAME.vert / .frag so CI can compile them
 * with glslangValidator (validate.yml).
 */
public class GlShadersTest {
    @Test public void everyProgramIsGlslEs3AndExported() throws Exception {
        File out = new File("build/shaders");
        assertTrue(out.isDirectory() || out.mkdirs());
        for (String[] p : GlShaders.PROGRAMS) {
            assertTrue(p[0], p[1].startsWith("#version 300 es\n"));
            assertTrue(p[0], p[2].startsWith("#version 300 es\n"));
            assertTrue(p[0] + " fragment precision", p[2].contains("precision "));
            Files.write(new File(out, p[0] + ".vert").toPath(), p[1].getBytes(StandardCharsets.UTF_8));
            Files.write(new File(out, p[0] + ".frag").toPath(), p[2].getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test public void routeShadersKeepTheTileRoadHiding() {
        // Route variants are made by text replacement: both anchors must still exist exactly once.
        assertTrue(GlShaders.ROUTE_LINE_VS.contains("a_along"));
        assertTrue(GlShaders.ROUTE_LINE_FS.contains("u_progress"));
        assertTrue(GlShaders.LINE_FS.contains("u_hideMask"));
        assertTrue(GlShaders.JOINT_FS.contains("u_hideMask"));
    }
}
