package com.drivemate.app;

/** Pure policies shared by the GPU route renderer and its JVM regression tests. */
final class GpuRoutePolicy {
    private GpuRoutePolicy() {}

    /** Route width in dp, bounded at all zooms, with a distinct casing and separation halo. */
    static float widthDp(double zoom,int pass){
        double z=Double.isFinite(zoom)?zoom:16;
        float fill=(float)Math.max(2,Math.min(10,2+(z-8)*.65));
        float edge=(float)Math.max(.65,Math.min(2,0.65+(z-10)*.17));
        return fill+(pass==0?edge*2:pass==1?edge:0);
    }
    /** Negative is reserved for the uncut, travelled-route underlay. */
    static float progress(double metres) {
        return Double.isFinite(metres) ? (float) Math.min(Float.MAX_VALUE, Math.max(0, metres)) : 0f;
    }

    /** First segment whose end reaches the confirmed progress. Sorted cumulative metres. */
    static int firstSegment(float[] ends, float progress) {
        int lo = 0, hi = ends.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (ends[mid] < progress) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }
}
