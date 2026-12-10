package com.drivemate.app;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;

/** A shown limit must be unambiguous for UK road rules; anything else stays unknown (no sign). */
public class MappedSpeedLimitsTest {
    private static JSONObject t(String... kv) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
        return o;
    }

    @Test public void ukPostedMphLimitsAreShown() throws Exception {
        assertEquals(32, MappedSpeedLimits.explicitLimit(t("maxspeed", "20 mph")));
        assertEquals(48, MappedSpeedLimits.explicitLimit(t("maxspeed", "30 mph")));
        assertEquals(113, MappedSpeedLimits.explicitLimit(t("maxspeed", "70 mph")));
        assertEquals(48, MappedSpeedLimits.explicitLimit(t("maxspeed", "30 mph", "maxspeed:type", "GB:nsl_restricted")));
    }

    /** A bare "30" read as km/h would show a 19 mph sign. In the UK it is unknown, never guessed. */
    @Test public void ukBareNumbersAndNonPostedValuesAreUnknown() throws Exception {
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed", "30")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed", "50")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed", "35 mph")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed", "national")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed", "20 mph", "maxspeed:conditional", "30 mph @ (Mo-Fr)")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(t("maxspeed:forward", "20 mph")));
        assertEquals(0, MappedSpeedLimits.explicitLimit(null));
        // An explicit km/h value is unambiguous and kept.
        assertEquals(50, MappedSpeedLimits.explicitLimit(t("maxspeed", "50 km/h")));
    }

    @Test public void otherRegionsKeepTheOsmDefaultReading() throws Exception {
        assertEquals(50, MappedSpeedLimits.explicitLimit(t("maxspeed", "50"), MappedSpeedLimits.DEFAULT));
        assertEquals(56, MappedSpeedLimits.explicitLimit(t("maxspeed", "35 mph"), MappedSpeedLimits.DEFAULT));
    }

    @Test public void confidenceGrades() throws Exception {
        assertEquals(MappedSpeedLimits.Confidence.SIGNED, MappedSpeedLimits.confidence(t("maxspeed", "20 mph", "maxspeed:type", "GB:zone20")));
        assertEquals(MappedSpeedLimits.Confidence.SIGNED, MappedSpeedLimits.confidence(t("maxspeed", "40 mph", "source:maxspeed", "sign")));
        assertEquals(MappedSpeedLimits.Confidence.IMPLIED, MappedSpeedLimits.confidence(t("maxspeed", "60 mph", "maxspeed:type", "GB:nsl_single")));
        assertEquals(MappedSpeedLimits.Confidence.IMPLIED, MappedSpeedLimits.confidence(t("maxspeed", "30 mph", "maxspeed:type", "GB:urban")));
        assertEquals(MappedSpeedLimits.Confidence.STATED, MappedSpeedLimits.confidence(t("maxspeed", "30 mph")));
        assertEquals(MappedSpeedLimits.Confidence.UNKNOWN, MappedSpeedLimits.confidence(t("maxspeed", "30")));
    }
}
