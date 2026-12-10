package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class RouteViaTest {
    @Test public void longestRoadWins() {
        double[] at = {0, 400, 1200, 18000, 30000};
        String[] roads = {"Railway Terrace", "A590", "M6", "M65", "Burnley Road"};
        assertEquals("M6", RouteVia.via(at, roads, 31000));
    }
    @Test public void sameRoadInSeveralStepsAddsUp() {
        double[] at = {0, 3000, 4000, 7000};
        String[] roads = {"A6", "Mill Lane", "A6", "High Street"};
        assertEquals("A6", RouteVia.via(at, roads, 9000));
    }
    @Test public void nothingWhenNoRoadCoversAFifth() {
        double[] at = {0, 100, 200, 300, 400, 500};
        String[] roads = {"a", "b", "c", "d", "e", "f"};
        assertEquals("", RouteVia.via(at, roads, 600));
        assertEquals("", RouteVia.via(new double[0], new String[0], 1000));
    }
    @Test public void roadNumberBeforeStreet() {
        assertEquals("M65", RouteVia.road("M65/A56", "Colne Road"));
        assertEquals("Colne Road", RouteVia.road("", "Colne Road"));
    }
}
