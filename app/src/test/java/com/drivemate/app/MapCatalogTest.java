package com.drivemate.app;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import static org.junit.Assert.*;

/** The catalog below was built and signed by the map repo's tools/map_catalog.py with a throwaway test key,
 *  so this also proves the Python signature and the phone's check agree. */
public class MapCatalogTest {
    static final String PUB="MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEeiCo7mv5ISqVpBMLqnK60kasO0fOy7FTp5pSz/qwbNpGm2sWVfHm9zclMBRWGPl/w0xAaX/U+xoU1jz+pD10Gw==";
    static final String SIG="MEUCIQCCDQKUNuBN+fZp5zX5KwgfHULgyVtchXaacuZHVXnl0QIgfYNGGA/X10bdny8Sp4Q7eiPziegdjGS7FunHmAB6W8M=";
    static final String CAT="ewogImZvcm1hdCI6ICJkcml2ZW1hdGUtbWFwLWNhdGFsb2ctdjEiLAogImdlbmVyYXRlZCI6ICIyMDI2LTEyLTAxVDA1OjMwOjAwWiIsCiAicmVnaW9ucyI6IFsKICB7CiAgICJhc3NldCI6ICJ1ay0xMi0xMS56aXAiLAogICAiYm91bmRzIjogWwogICAgLTIuMjQ4LAogICAgNTMuMTUyLAogICAgLTEuNzUyLAogICAgNTMuNDQ4CiAgIF0sCiAgICJieXRlcyI6IDEyMDAwMDAwLAogICAiaWQiOiAidWstMTItMTEiLAogICAibWFuaWZlc3RTaGEyNTYiOiAiY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjYyIsCiAgICJwYXJlbnRTb3VyY2VTaGEyNTYiOiAiYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYSIsCiAgICJyb2FkVmFsaWRhdGVkIjogZmFsc2UsCiAgICJzaGEyNTYiOiAiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYiIsCiAgICJ0YWciOiAiZG1yZWdpb24tdWstMjAyNjEyMDEiCiAgfQogXSwKICJyZWdpb25zVGFnIjogImRtcmVnaW9uLXVrLTIwMjYxMjAxIiwKICJzb3VyY2UiOiB7CiAgInNoYTI1NiI6ICJhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhIiwKICAidGFnIjogInVrLW1hcC0yMDI2MTIwMVQwMzQ0MDBaLTAxMjM0NTY3ODlhYiIKIH0sCiAidGlsZXMiOiB7CiAgImFzc2V0IjogInVuaXRlZC1raW5nZG9tLnBtdGlsZXMiLAogICJieXRlcyI6IDE4NzIzMzY1NTQsCiAgInNoYTI1NiI6ICJkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkZGRkIiwKICAidGFnIjogInRpbGVzLTIwMjYxMjAxVDA0MDBaIgogfQp9Cg==";
    static byte[] cat(){return Base64.getDecoder().decode(CAT);}

    @Test public void acceptsPythonSignedCatalog()throws Exception{
        assertTrue(MapCatalog.verify(cat(),SIG,PUB));
        MapCatalog.Snapshot s=MapCatalog.parse(cat());
        assertEquals("tiles-20261201T0400Z",s.tiles.tag);
        assertEquals(1872336554L,s.tiles.bytes);
        assertEquals(1,s.regions.size());
        assertTrue(s.regions.get(0).covers(new GeoMath.Point(53.3,-2.0)));
        assertEquals("https://github.com/phuk-prog/Drivemate-map/releases/download/tiles-20261201T0400Z/united-kingdom.pmtiles",s.tiles.url());
    }
    @Test public void rejectsTamperedCatalogOrWrongKey()throws Exception{
        byte[] bad=new String(cat(),StandardCharsets.UTF_8).replace("1872336554","1872336555").getBytes(StandardCharsets.UTF_8);
        assertFalse(MapCatalog.verify(bad,SIG,PUB));
        assertFalse(MapCatalog.verify(cat(),SIG,MapCatalog.PUBLIC_KEY));
        assertFalse(MapCatalog.verify(cat(),"not-a-signature",PUB));
    }
    @Test public void rejectsRegionFromAnotherSourceOrValidatedClaim()throws Exception{
        String text=new String(cat(),StandardCharsets.UTF_8);
        try{MapCatalog.parse(text.replaceFirst("\"parentSourceSha256\": \"a{64}\"","\"parentSourceSha256\": \""+"e".repeat(64)+"\"").getBytes(StandardCharsets.UTF_8));fail("other source");}catch(java.io.IOException expected){}
        try{MapCatalog.parse(text.replace("\"roadValidated\": false","\"roadValidated\": true").getBytes(StandardCharsets.UTF_8));fail("validated claim");}catch(java.io.IOException expected){}
        try{MapCatalog.parse(text.replace("united-kingdom.pmtiles","../x.pmtiles").getBytes(StandardCharsets.UTF_8));fail("asset");}catch(java.io.IOException expected){}
    }
}
