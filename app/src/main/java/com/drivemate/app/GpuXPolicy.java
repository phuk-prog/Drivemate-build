package com.drivemate.app;

/** GPU X policies: bounded lookahead, refresh divisors and optional visual detail.
 * Never change guidance, routing or the confirmed location. */
final class GpuXPolicy {
    private GpuXPolicy() {}
    static final long ROUTE_PREFETCH_MS = 8000;
    static final int MAX_PREFETCH_POINTS = 2;
    static final int MAX_FETCH_QUEUE = 64;

    /** Look ahead about 20 and 50 seconds; bounded even at motorway speed. */
    static double[] lookahead(double speedMps) {
        double speed = Double.isFinite(speedMps) ? Math.max(0, speedMps) : 0;
        return new double[]{Math.max(250, Math.min(1000, speed * 20)),
                Math.max(650, Math.min(2400, speed * 50))};
    }

    /** Use an integral display divisor, never exceed a thermal/battery cap. */
    static int swapInterval(float refreshHz, int cap) {
        float hz = Float.isFinite(refreshHz) && refreshHz >= 30 && refreshHz <= 240 ? refreshHz : 60;
        return Math.max(1, (int)Math.ceil(hz / Math.max(1, cap) - 0.001));
    }

    static int frameCap(float refreshHz, boolean moving, int heat, boolean saver, int quality) {
        int cap = moving ? Math.min(120, Math.max(30, Math.round(refreshHz))) : 30;
        if (quality >= 2) cap = Math.min(cap, 60);
        if (saver) cap = Math.min(cap, 20);
        if (heat >= 3) cap = Math.min(cap, 20);
        else if (heat >= 2) cap = Math.min(cap, 30);
        return cap;
    }

    /**
     * Lowest map zoom at which 3D buildings are drawn. Half a level earlier than before, so the buildings are
     * there at cruising zoom in the steep driver's-eye view, not only once zoomed right in. The quality governor
     * ({@link #quality}) still raises the bar when frames get slow or the phone runs hot, and the buildings are
     * dropped altogether at quality 2.
     */
    static double buildingMinZoom(int quality) {
        return quality <= 0 ? 16.0 : 17.0;
    }

    /** Optional scenery only. Hysteresis prevents rapid oscillation near the budget. */
    static int quality(int previous, double cpuMs, double frameBudgetMs, int heat) {
        if (heat >= 3) return 2;
        if (heat >= 2) return Math.max(1, previous);
        if (!Double.isFinite(cpuMs) || cpuMs <= 0) return previous;
        if (cpuMs > frameBudgetMs * .85) return Math.min(2, previous + 1);
        if (cpuMs < frameBudgetMs * .45) return Math.max(0, previous - 1);
        return previous;
    }
}
