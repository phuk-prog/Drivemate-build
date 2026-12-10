package com.drivemate.app;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;
public class NativeFirstTest {
    @Test public void localResultNeverContactsFallback()throws Exception{
        AtomicInteger calls=new AtomicInteger();
        assertEquals("local",NativeFirst.choose(()->"local",()->{calls.incrementAndGet();return "online";}));
        assertEquals(0,calls.get());
        assertEquals(List.of("UK"),NativeFirst.choose(()->List.of("UK"),()->{throw new AssertionError("Network contacted");}));
    }
    @Test public void noLocalMatchAllowsFallback()throws Exception{
        assertEquals(List.of("fallback"),NativeFirst.choose(Collections::emptyList,()->List.of("fallback")));
        assertEquals("fallback",NativeFirst.choose(()->null,()->"fallback"));
        assertEquals("fallback",NativeFirst.choose(()->{throw new IOException("Missing area");},()->"fallback"));
    }
    @Test public void cancelledLocalSearchNeverContactsProvider()throws Exception{
        java.io.InterruptedIOException cancel = new java.io.InterruptedIOException("Cancelled");
        try {
            NativeFirst.choose(() -> { throw cancel; }, () -> { throw new AssertionError("Provider contacted"); });
            fail("Cancellation was swallowed");
        } catch (java.io.InterruptedIOException expected) {
            assertSame(cancel, expected);
        }
    }
    @Test public void unavailableFallbackPreservesLocalFailure()throws Exception{
        IOException reason=new IOException("No downloaded route coverage");
        try{NativeFirst.choose(()->{throw reason;},()->null);fail();}catch(IOException e){assertSame(reason,e);}
        assertNull(NativeFirst.choose(()->null,()->null));
    }
}
