package com.drivemate.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class RoutePreferencesTest {
    @Test public void defaultsLeaveLegacyMapsUsable()throws Exception{
        assertEquals(RoutePreferences.Availability.NOT_REQUESTED,RoutePreferences.NONE.availability());
        assertTrue(RoutePreferences.NONE.allows(null,null,null,null));
    }
    @Test public void supportComesFromActualMapTags(){
        RoutePreferences p=new RoutePreferences(true,false,false);
        assertEquals(RoutePreferences.Availability.UNAVAILABLE_NEEDS_MAP_UPDATE,p.availability());
        assertEquals(RoutePreferences.Availability.APPLIED,p.availability(true));
    }
    @Test public void motorwayLinksAreExcludedToo()throws Exception{
        RoutePreferences p=new RoutePreferences(true,false,false);
        assertFalse(p.allows("motorway","","asphalt",""));
        assertFalse(p.allows("motorway_link","","asphalt",""));
        assertTrue(p.allows("trunk","","asphalt",""));
    }
    @Test public void ferryAndSurfaceSelectionsAreIndependent()throws Exception{
        assertFalse(new RoutePreferences(false,true,false).allows("","ferry","",""));
        RoutePreferences p=new RoutePreferences(false,false,true);
        assertFalse(p.allows("track","","gravel",""));
        assertFalse(p.allows("track","","","grade3"));
        assertTrue(p.allows("residential","","asphalt",""));
        assertTrue(p.allows("residential","","","")); // Unknown is explicitly not a paving guarantee.
    }
    @Test(expected=RoutePreferences.UnavailableException.class) public void missingClassificationCannotSilentlyPass()throws Exception{
        new RoutePreferences(true,false,false).allows("","","asphalt","");
    }
    @Test public void tollAvoidanceExcludesOnlyWaysMappedAsTolled()throws Exception{
        RoutePreferences p=new RoutePreferences(false,false,false,true);
        assertTrue(p.any());
        assertFalse(p.allows("motorway","","asphalt","","yes"));
        assertFalse(p.allows("primary","","","","YES"));
        assertTrue(p.allows("motorway","","asphalt","","no"));
        assertTrue(p.allows("motorway","","asphalt","",""));   // untagged is not known to be tolled
        assertTrue(p.allows("motorway","","asphalt",""));
        assertTrue(new RoutePreferences(true,false,false).allows("primary","","","","yes")); // tolls only matter when asked
        assertEquals("toll roads",p.summary());
        assertEquals("motorways, toll roads",new RoutePreferences(true,false,false,true).summary());
    }
}
