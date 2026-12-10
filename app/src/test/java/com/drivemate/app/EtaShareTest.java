package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

public class EtaShareTest {
    @Test public void messageNamesPlaceArrivalAndTimeLeft() {
        assertEquals("I'm on my way to Town Hall. Arriving about 14:32 (12 min to go).",
                EtaShare.message("Town Hall", "14:32", "12 min"));
    }

    @Test public void leavesOutWhatIsNotKnown() {
        assertEquals("I'm on my way. Arriving about 9:05 PM.", EtaShare.message(null, " 9:05 PM ", "—"));
        assertEquals("I'm on my way to Home. Arriving about 08:10.", EtaShare.message("Home", "08:10", ""));
    }

    @Test public void noArrivalTimeMeansNothingToShare() {
        assertNull(EtaShare.message("Town Hall", "—", "12 min"));
        assertNull(EtaShare.message("Town Hall", "", "12 min"));
        assertNull(EtaShare.message("Town Hall", null, null));
    }

    @Test public void readsTheValueOutOfALabel() {
        assertEquals("14:32", EtaShare.value("ETA: 14:32"));
        assertEquals("12 min", EtaShare.value("Drive: 12 min"));
        assertEquals("—", EtaShare.value("ETA: —"));
        assertEquals("", EtaShare.value(null));
        assertEquals("2:05 PM", EtaShare.value("ETA: 2:05 PM"));
    }
}
