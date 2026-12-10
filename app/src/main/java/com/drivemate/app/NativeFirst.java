package com.drivemate.app;

import java.util.List;

/** Local computation always runs first. Optional network work is invoked only for a missing local result. */
final class NativeFirst {
    interface Work<T> { T run() throws Exception; }
    private NativeFirst() { }
    static <T> T choose(Work<T> local, Work<T> fallback) throws Exception {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException("Request cancelled");
        Exception failure = null;
        try {
            T result = local.run();
            if (present(result)) return result;
        } catch (java.io.InterruptedIOException | InterruptedException cancelled) { throw cancelled;
        } catch (Exception e) { failure = e; }
        if(Thread.currentThread().isInterrupted())throw new InterruptedException("Request cancelled");
        T result = fallback.run();
        if (present(result)) return result;
        if (failure != null) throw failure;
        return result;
    }
    private static boolean present(Object value) {
        return value != null && (!(value instanceof List) || !((List<?>) value).isEmpty());
    }
}
