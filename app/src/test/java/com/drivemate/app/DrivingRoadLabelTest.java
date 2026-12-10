package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class DrivingRoadLabelTest {
    @Test public void motorwayIsBlueSignAndOtherRoadsWhiteWithDarkBorder(){
        int[] m=DrivingRoadLabel.colours('M'),a=DrivingRoadLabel.colours('A'),b=DrivingRoadLabel.colours('B');
        assertEquals(0xff164d94,m[0]);assertEquals(0xffffffff,m[1]);
        assertEquals(0xffffffff,a[0]);assertEquals(0xff111111,a[1]);assertEquals(0xff111111,a[2]);
        assertArrayEquals(a,b);
    }
}
