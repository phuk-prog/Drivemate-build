package com.drivemate.app;

/** Bounded additive recovery: never tear down a working receiver to enable a fallback. */
final class ProviderRecoveryPolicy {
    static final long CHECK_MS=5000,RETRY_MS=30000,STALL_MS=8000;
    private ProviderRecoveryPolicy(){}
    static boolean retry(long now,long last){return last<0||now<last||now-last>=RETRY_MS;}
    static boolean networkNeeded(long now,long subscribedAt,long goodFixAge){return now>=subscribedAt&&now-subscribedAt>=STALL_MS&&(goodFixAge<0||goodFixAge>=STALL_MS);}
}
