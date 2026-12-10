package com.drivemate.app;

import static org.junit.Assert.*;

import org.junit.Test;

public class ExternalDestinationTest {
    @Test public void plainGeoPosition() {
        ExternalDestination d = ExternalDestination.parse("geo:53.4084,-2.9916");
        assertTrue(d.hasPoint());
        assertEquals(53.4084, d.lat, 1e-9);
        assertEquals(-2.9916, d.lon, 1e-9);
        assertNull(d.label);
        assertNull(d.query);
        assertTrue(ExternalDestination.parse("geo:53.4,-2.99?z=15").hasPoint());
        assertTrue(ExternalDestination.parse("geo:53.4,-2.99;u=35").hasPoint());
    }

    @Test public void geoWithAPlaceNameKeepsTheNameForThePosition() {
        ExternalDestination d = ExternalDestination.parse("geo:0,0?q=53.4084,-2.9916(Town%20Hall)");
        assertTrue(d.hasPoint());
        assertEquals("Town Hall", d.label);
        ExternalDestination e = ExternalDestination.parse("geo:53.4,-2.99?q=The+Cavern+Club");
        assertTrue(e.hasPoint());
        assertEquals("The Cavern Club", e.label);
    }

    @Test public void addressTextBecomesASearch() {
        ExternalDestination d = ExternalDestination.parse("geo:0,0?q=10%20Downing%20Street%2C%20London");
        assertFalse(d.hasPoint());
        assertEquals("10 Downing Street, London", d.query);
        ExternalDestination n = ExternalDestination.parse("google.navigation:q=SW1A+2AA&mode=d");
        assertFalse(n.hasPoint());
        assertEquals("SW1A 2AA", n.query);
    }

    @Test public void googleNavigationPosition() {
        ExternalDestination d = ExternalDestination.parse("google.navigation:q=51.5014,-0.1419");
        assertTrue(d.hasPoint());
        assertEquals(51.5014, d.lat, 1e-9);
        assertEquals(-0.1419, d.lon, 1e-9);
    }

    @Test public void rejectsAnythingElse() {
        for (String bad : new String[]{null, "", "geo:", "geo:0,0", "geo:91,0", "geo:0,181", "geo:abc,def",
                "http://example.com/?q=1,2", "javascript:alert(1)", "geo:0,0?q=", "geo:0,0?q=%0A%0A",
                "google.navigation:", "google.navigation:q="})
            assertNull(String.valueOf(bad), ExternalDestination.parse(bad));
    }

    @Test public void textIsSingleLineShortAndPlain() {
        ExternalDestination d = ExternalDestination.parse("geo:0,0?q=Line%20one%0ALine%20two");
        assertEquals("Line one Line two", d.query);
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 400; i++) many.append('x');
        assertEquals(100, ExternalDestination.parse("geo:0,0?q=" + many).query.length());
    }
}
