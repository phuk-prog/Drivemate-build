package com.drivemate.app;

import static org.junit.Assert.*;
import java.io.File;
import java.io.RandomAccessFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class GpuMeshDiskCacheTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static GlTessellator.Mesh[] fixture() {
        GlTessellator.Mesh a = new GlTessellator.Mesh(), b = new GlTessellator.Mesh();
        for (GlTessellator.Mesh m : new GlTessellator.Mesh[]{a,b}) {
            m.originX=.5; m.originY=.5; m.scale=60000;
            m.w=.4; m.s=.4; m.e=.6; m.n=.6;
            m.lines=new short[]{0,0,10,10,-1,5, 0,0,10,10,1,5,
                    10,10,0,0,-1,5, 10,10,0,0,1,5};
            m.lineIndex=new int[]{0,1,2,2,1,3};
            m.joints=new short[]{0,0,5,10,10,5};
            m.mainIndexStart=0; m.mainJointStart=0;
        }
        a.areas=new short[]{0,0,2,10,0,2,0,10,2};
        a.buildingAreaStart=0;
        a.buildings3d=new short[]{0,0,30,100,10,0,30,100,0,10,30,100};
        b.bridges=true;
        return new GlTessellator.Mesh[]{a,b};
    }

    private static String key(int x) {
        return GpuMeshDiskCache.key(new byte[]{1,2,3},14,x,5000);
    }

    @Test public void contentAndCoordinatesDetermineIdentity() {
        assertEquals(key(1),key(1));
        assertNotEquals(key(1),key(2));
        assertNotEquals(key(1),GpuMeshDiskCache.key(new byte[]{1,2,4},14,1,5000));
        assertNull(GpuMeshDiskCache.key(new byte[0],14,1,5000));
    }

    @Test public void completeGeometrySurvivesNewCacheInstance() throws Exception {
        File dir=temp.newFolder();
        GlTessellator.Mesh[] original=fixture();
        new GpuMeshDiskCache(dir).put(key(1),original);
        GlTessellator.Mesh[] restored=new GpuMeshDiskCache(dir).get(key(1));
        assertNotNull(restored);
        for(int i=0;i<2;i++){
            GlTessellator.Mesh a=original[i],b=restored[i];
            assertTrue(b.complete);
            assertEquals(a.bridges,b.bridges);
            assertEquals(a.originX,b.originX,0); assertEquals(a.originY,b.originY,0);
            assertEquals(a.scale,b.scale,0);
            assertEquals(a.w,b.w,0); assertEquals(a.s,b.s,0);
            assertEquals(a.e,b.e,0); assertEquals(a.n,b.n,0);
            assertEquals(a.mainIndexStart,b.mainIndexStart);
            assertEquals(a.mainJointStart,b.mainJointStart);
            assertEquals(a.buildingAreaStart,b.buildingAreaStart);
            assertArrayEquals(a.areas,b.areas); assertArrayEquals(a.lines,b.lines);
            assertArrayEquals(a.lineIndex,b.lineIndex); assertArrayEquals(a.joints,b.joints);
            assertArrayEquals(a.buildings3d,b.buildings3d);
        }
    }

    @Test public void damagedEntryIsDeletedAndCanBeRebuilt() throws Exception {
        File dir=temp.newFolder();
        GpuMeshDiskCache cache=new GpuMeshDiskCache(dir);
        cache.put(key(1),fixture());
        File entry=new File(dir,key(1)+".mesh");
        assertTrue(entry.isFile());
        try(RandomAccessFile f=new RandomAccessFile(entry,"rw")){
            f.seek(20); int value=f.read(); f.seek(20); f.write(value^0x40);
        }
        assertNull(cache.get(key(1)));
        assertFalse(entry.exists());
        cache.put(key(1),fixture());
        assertNotNull(cache.get(key(1)));
        try(RandomAccessFile f=new RandomAccessFile(entry,"rw")){f.setLength(12);}
        assertNull(cache.get(key(1)));
        assertFalse(entry.exists());
    }

    @Test public void incompleteAndOversizedEntriesAreNotStored() throws Exception {
        File dir=temp.newFolder();
        GpuMeshDiskCache cache=new GpuMeshDiskCache(dir);
        GlTessellator.Mesh[] partial=fixture(); partial[0].complete=false;
        cache.put(key(1),partial);
        assertNull(cache.get(key(1)));
        new GpuMeshDiskCache(dir,100).put(key(2),fixture());
        assertNull(cache.get(key(2)));
        assertNull(cache.get("../escape"));
    }

    @Test public void budgetPrunesOldEntries() throws Exception {
        File dir=temp.newFolder();
        new GpuMeshDiskCache(dir).put(key(1),fixture());
        File old=new File(dir,key(1)+".mesh");
        long bytes=old.length();
        assertTrue(bytes>0);
        assertTrue(old.setLastModified(1000));
        GpuMeshDiskCache bounded=new GpuMeshDiskCache(dir,bytes);
        bounded.put(key(2),fixture());
        assertNull(bounded.get(key(1)));
        assertNotNull(bounded.get(key(2)));
        long total=0;
        for(File f:dir.listFiles())total+=f.length();
        assertTrue(total<=bytes);
    }
}
