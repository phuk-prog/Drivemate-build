package com.drivemate.app;

/** Pure scheduling and bounded-search policy; never modifies confirmed navigation. */
final class ArchitecturePolicy {
    private ArchitecturePolicy() {}
    static int lowerBound(double[] sorted,double value) {
        int lo=0,hi=sorted.length;
        while(lo<hi){int mid=(lo+hi)>>>1;if(sorted[mid]<value)lo=mid+1;else hi=mid;}
        return lo;
    }
    static boolean speculativeAllowed(int thermal,boolean saver) {
        return thermal<2&&!saver;
    }
}
