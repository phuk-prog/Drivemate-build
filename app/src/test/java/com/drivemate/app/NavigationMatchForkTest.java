package com.drivemate.app;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class NavigationMatchForkTest {
    private final List<GeoMath.Point> path=Arrays.asList(new GeoMath.Point(53.4,-2.3),
            new GeoMath.Point(53.401,-2.3),new GeoMath.Point(53.402,-2.3),
            new GeoMath.Point(53.403,-2.3),new GeoMath.Point(53.404,-2.3));
    @Test public void forkDoesNotMutateOriginalAndPreservesConfirmation(){
        NavigationMatch original=new NavigationMatch(path);
        NavigationMatch.State first=original.match(path.get(0),5,0,Double.NaN,1000);
        assertTrue(first.confident);
        NavigationMatch fork=original.fork();
        NavigationMatch.State prepared=fork.match(new GeoMath.Point(53.4001,-2.3),5,4,0,2000);
        NavigationMatch.State direct=original.match(new GeoMath.Point(53.4001,-2.3),5,4,0,2000);
        assertEquals(direct.reason,prepared.reason);
        assertEquals(direct.progress.alongMetres,prepared.progress.alongMetres,0);
        assertEquals(direct.progress.offRouteMetres,prepared.progress.offRouteMetres,0);
        assertEquals(NavigationMatch.Reason.DUPLICATE,original.match(path.get(0),5,0,0,2000).reason);
    }
    @Test public void forkPreservesInstructionConfirmationButDoesNotShareMutation(){
        NavigationMatch original=new NavigationMatch(path);
        double[] offsets={0,100,200};
        assertEquals(0,original.instruction(offsets,20,0));
        NavigationMatch fork=original.fork();
        assertEquals(1,fork.instruction(offsets,20,0));
        assertEquals(1,original.instruction(offsets,20,0));
    }
}
