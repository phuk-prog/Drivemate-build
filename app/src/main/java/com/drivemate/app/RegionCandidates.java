package com.drivemate.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Try independent verified regions without treating a failed candidate as usable coverage. */
final class RegionCandidates {
    private RegionCandidates(){}
    interface Loader<T>{T load()throws Exception;}
    static void checkCancelled()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Regional work cancelled");
    }
    static void requireRecoverable(Exception failure,Predicate<Exception> recoverable)throws Exception{
        if(failure instanceof InterruptedException){Thread.currentThread().interrupt();throw failure;}
        if(failure instanceof InterruptedIOException)throw failure;
        checkCancelled();
        if(!recoverable.test(failure))throw failure;
    }
    static <T> List<T> collect(List<Loader<T>> candidates,Predicate<Exception> recoverable)throws Exception{
        List<T> verified=new ArrayList<>();Exception last=null;
        for(Loader<T> candidate:candidates){
            checkCancelled();
            try{T value=candidate.load();checkCancelled();if(value==null)throw new IllegalStateException("Null regional candidate");verified.add(value);}
            catch(Exception failure){requireRecoverable(failure,recoverable);last=failure;}
        }
        if(!verified.isEmpty())return verified;
        throw new IOException("No usable verified region covers the journey. Check or download the routing area. No external fallback.",last);
    }
}
