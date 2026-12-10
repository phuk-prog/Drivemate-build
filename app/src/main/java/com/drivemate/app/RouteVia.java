package com.drivemate.app;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The road a route mostly uses, for the route card ("Via M65"), like Waze and Google. Taken only from the
 * provider's own instructions (road numbers first, else street names): the road followed for the longest
 * distance after an instruction wins. Empty when nothing covers at least a fifth of the route.
 */
final class RouteVia {
    private RouteVia() { }

    static final double MIN_SHARE = 0.2;

    /**
     * @param offsets metres along the route where each instruction starts, ascending
     * @param roads   the road followed after each instruction ("M65", "Burnley Road"), or empty
     */
    static String via(double[] offsets, String[] roads, double lengthMetres) {
        if (offsets == null || roads == null || offsets.length != roads.length || !(lengthMetres > 0)) return "";
        Map<String, Double> metres = new HashMap<>();
        for (int i = 0; i < offsets.length; i++) {
            String road = roads[i] == null ? "" : roads[i].trim();
            if (road.isEmpty()) continue;
            double end = i + 1 < offsets.length ? offsets[i + 1] : lengthMetres;
            double run = Math.max(0, Math.min(lengthMetres, end) - Math.max(0, offsets[i]));
            metres.merge(road, run, Double::sum);
        }
        String best = ""; double most = 0;
        for (Map.Entry<String, Double> e : metres.entrySet())
            if (e.getValue() > most || e.getValue() == most && e.getKey().compareTo(best) < 0) { most = e.getValue(); best = e.getKey(); }
        return most >= lengthMetres * MIN_SHARE ? best : "";
    }

    /** The first road number of an instruction ("M65/A56" → "M65"), else its street name. */
    static String road(String roadNumbers, String street) {
        String n = roadNumbers == null ? "" : roadNumbers.trim();
        if (!n.isEmpty()) return n.split("[/,; ]+")[0];
        return street == null ? "" : street.trim();
    }

    static String via(List<TomTomApi.Instruction> steps, double lengthMetres) {
        if (steps == null || steps.isEmpty()) return "";
        double[] offsets = new double[steps.size()]; String[] roads = new String[steps.size()];
        for (int i = 0; i < offsets.length; i++) {
            TomTomApi.Instruction s = steps.get(i);
            offsets[i] = s.routeOffsetMetres; roads[i] = road(s.roadNumbers, s.street);
        }
        return via(offsets, roads, lengthMetres);
    }
}
