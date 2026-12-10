package com.drivemate.app;

import android.os.Process;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Workload-specific Android scheduling hints; no core affinity or vendor SDK. */
final class DriveWorkers {
    private DriveWorkers() {}
    static ThreadFactory factory(String name,int priority) {
        AtomicInteger serial=new AtomicInteger();
        return task->new Thread(()->{
            try{Process.setThreadPriority(priority);}catch(RuntimeException ignored){}
            task.run();
        },name+"-"+serial.incrementAndGet());
    }
    static ExecutorService serial(String name,int priority) {
        return Executors.newSingleThreadExecutor(factory(name,priority));
    }
    /** Only for replaceable requests with generation-checked results. Never for guidance or downloads. */
    static ThreadPoolExecutor latest(String name,int priority) {
        return new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1),factory(name,priority),new ThreadPoolExecutor.DiscardOldestPolicy());
    }
    static final int NORMAL=Process.THREAD_PRIORITY_DEFAULT;
    static final int BACKGROUND=Process.THREAD_PRIORITY_BACKGROUND;
    static final int NAVIGATION=Process.THREAD_PRIORITY_FOREGROUND;
}
