package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class GpsRulesTest {
    @Test public void fractionalNanosecondsAreNotComparedAgainstRoundedMilliseconds(){
        assertEquals(0,FixTiming.ageAtMillis(1000,1000999999L,1000,1000));
        assertEquals(Long.MAX_VALUE,FixTiming.ageAtMillis(1000,1001000000L,1000,1000));
        assertEquals(0,FixTiming.age(1000,1000999999L,1000,1000999999L));
    }
    @Test public void monotonicAgeSurvivesWallClockChanges(){
        assertEquals(1000,FixTiming.age(100000,1000000000L,500,2000000000L));
        assertEquals(Long.MAX_VALUE,FixTiming.age(1000,3000000000L,500,2000000000L));
        assertEquals(Long.MAX_VALUE,FixTiming.age(0,1000,500,2000));
    }
    @Test public void staleOrUnreliableSensorCannotSupplyHeading(){
        HeadingFusion h=new HeadingFusion();h.onSensorAzimuth(10,1000,3);h.onTrustedGpsBearing(30,1000);
        assertEquals(30,h.fusedHeading(1000),.01);assertTrue(Double.isNaN(h.fusedHeading(3001)));
        h.onSensorAzimuth(20,4000,1);assertTrue(Double.isNaN(h.fusedHeading(4000)));
        h.onSensorAzimuth(20,5000,3);assertTrue(Double.isNaN(h.fusedHeading(5000)));
        h.onTrustedGpsBearing(40,5000);assertEquals(40,h.fusedHeading(5000),.01);
    }
    @Test public void confidenceNamesNeverTurnAnEstimateIntoAGpsFix(){
        assertEquals(GpsConfidence.State.GOOD,GpsConfidence.state(1000,5,false));
        assertEquals(GpsConfidence.State.LOW_ACCURACY,GpsConfidence.state(1000,50,false));
        assertEquals(GpsConfidence.State.LOW_ACCURACY,GpsConfidence.state(4000,5,false));
        assertEquals(GpsConfidence.State.LOST,GpsConfidence.state(15001,5,false));
        assertEquals(GpsConfidence.State.ESTIMATED,GpsConfidence.state(Long.MAX_VALUE,5,true));
    }
    @Test public void recoveryWaitsForStallAndBoundsRetries(){
        assertFalse(ProviderRecoveryPolicy.networkNeeded(7999,0,Long.MAX_VALUE));
        assertTrue(ProviderRecoveryPolicy.networkNeeded(8000,0,Long.MAX_VALUE));
        assertFalse(ProviderRecoveryPolicy.networkNeeded(8000,0,1000));
        assertFalse(ProviderRecoveryPolicy.retry(29999,0));assertTrue(ProviderRecoveryPolicy.retry(30000,0));
    }
}
