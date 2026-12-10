package com.drivemate.app;
import static org.junit.Assert.*;
import org.junit.Test;
public class MapNetworkPolicyTest {
    @Test public void anyWorkingConnectionExceptRoaming(){
        assertTrue(MapNetworkPolicy.allowed(true,true,false));
        assertFalse(MapNetworkPolicy.allowed(true,true,true));
        assertFalse(MapNetworkPolicy.allowed(true,false,false));
        assertFalse(MapNetworkPolicy.allowed(false,true,false));
    }
}
