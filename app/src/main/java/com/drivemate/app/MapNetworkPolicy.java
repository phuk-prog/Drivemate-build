package com.drivemate.app;

/** When map areas may be downloaded: on any validated connection (Wi-Fi or mobile data), but never while roaming. */
final class MapNetworkPolicy {
    private MapNetworkPolicy(){}
    static boolean allowed(boolean connected,boolean validated,boolean roaming){return connected&&validated&&!roaming;}
    /** Current connection, from the platform; false when it cannot be read. */
    static boolean allowedNow(android.content.Context app){
        android.net.ConnectivityManager cm=(android.net.ConnectivityManager)app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
        if(cm==null)return false;
        android.net.Network n=cm.getActiveNetwork();android.net.NetworkCapabilities c=n==null?null:cm.getNetworkCapabilities(n);
        if(c==null)return false;
        return allowed(c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET),
            c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            !c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING));
    }
}
