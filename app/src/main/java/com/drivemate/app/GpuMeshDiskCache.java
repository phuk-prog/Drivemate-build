package com.drivemate.app;

import java.io.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.zip.CRC32;

/** Disposable, content-addressed cache of public display geometry, not routing data.
 * A malformed, stale or missing entry is always a cache miss. No source verification is bypassed. */
final class GpuMeshDiskCache {
    private static final int MAGIC=0x444d4758, VERSION=2; // 2: green area slot, all service roads thin, name lines not drawn
    private static final int MAX_ENTRY=8*1024*1024;
    private static final long DEFAULT_BUDGET=64L*1024*1024;
    private final File directory;
    private final long budget;
    GpuMeshDiskCache(File directory){this(directory,DEFAULT_BUDGET);}
    GpuMeshDiskCache(File directory,long budget){this.directory=directory;this.budget=Math.max(0,budget);}

    static String key(byte[] raw,int z,int x,int y){
        if(raw==null||raw.length==0)return null;
        try{
            MessageDigest d=MessageDigest.getInstance("SHA-256");
            byte[] hash=d.digest(raw);
            StringBuilder s=new StringBuilder(90);
            s.append(VERSION).append('-').append(z).append('-').append(x).append('-').append(y).append('-');
            for(byte b:hash){int v=b&255;s.append(Character.forDigit(v>>>4,16)).append(Character.forDigit(v&15,16));}
            return s.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){return null;}
    }

    private File file(String key){
        return key!=null&&key.matches("[0-9]+-[0-9]+-[0-9]+-[0-9]+-[a-f0-9]{64}")?new File(directory,key+".mesh"):null;
    }

    synchronized GlTessellator.Mesh[] get(String key){
        File f=file(key);
        if(f==null||!f.isFile())return null;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(f)))){
            long size=f.length();
            if(size<16||size>MAX_ENTRY+16L)throw new IOException("mesh size");
            if(in.readInt()!=MAGIC||in.readInt()!=VERSION)throw new IOException("mesh version");
            int length=in.readInt();
            if(length<0||length>MAX_ENTRY||size!=length+16L)throw new IOException("mesh length");
            byte[] body=new byte[length];in.readFully(body);
            CRC32 crc=new CRC32();crc.update(body);
            if((int)crc.getValue()!=in.readInt()||in.read()!=-1)throw new IOException("mesh checksum");
            try(DataInputStream payload=new DataInputStream(new ByteArrayInputStream(body))){
                if(!key.equals(payload.readUTF()))throw new IOException("mesh identity");
                GlTessellator.Mesh a=readMesh(payload),b=readMesh(payload);
                if(a.bridges||!b.bridges||payload.available()!=0)throw new IOException("mesh layers");
                f.setLastModified(System.currentTimeMillis());
                return new GlTessellator.Mesh[]{a,b};
            }
        }catch(IOException|RuntimeException ignored){f.delete();return null;}
    }

    synchronized void put(String key,GlTessellator.Mesh[] meshes){
        File f=file(key);
        if(f==null||meshes==null||meshes.length!=2||!meshes[0].complete||!meshes[1].complete
                ||meshes[0].bridges||!meshes[1].bridges
                ||(long)meshes[0].bytes()+meshes[1].bytes()>Math.min(MAX_ENTRY-512,budget))return;
        File temp=null;
        try{
            if(!directory.isDirectory()&&!directory.mkdirs())return;
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(DataOutputStream out=new DataOutputStream(bytes)){
                out.writeUTF(key);writeMesh(out,meshes[0]);writeMesh(out,meshes[1]);
            }
            byte[] body=bytes.toByteArray();if(body.length>MAX_ENTRY||body.length+16L>budget)return;
            CRC32 crc=new CRC32();crc.update(body);
            temp=File.createTempFile("mesh-", ".tmp",directory);
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                out.writeInt(MAGIC);out.writeInt(VERSION);out.writeInt(body.length);out.write(body);out.writeInt((int)crc.getValue());
            }
            if(temp.renameTo(f))prune();
        }catch(IOException|RuntimeException ignored){}finally{if(temp!=null)temp.delete();}
    }

    private void prune(){
        File[] files=directory.listFiles((d,n)->n.endsWith(".mesh"));
        if(files==null)return;
        long total=0;for(File f:files)total+=f.length();
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        for(File f:files){if(total<=budget)break;long n=f.length();if(f.delete())total-=n;}
    }

    private static void writeMesh(DataOutputStream out,GlTessellator.Mesh m)throws IOException{
        out.writeBoolean(m.bridges);
        for(double d:new double[]{m.originX,m.originY,m.scale,m.w,m.s,m.e,m.n})out.writeDouble(d);
        out.writeInt(m.mainIndexStart);out.writeInt(m.mainJointStart);out.writeInt(m.buildingAreaStart);
        shorts(out,m.areas);shorts(out,m.lines);
        out.writeInt(m.lineIndex.length);for(int i:m.lineIndex)out.writeInt(i);
        shorts(out,m.joints);shorts(out,m.buildings3d);
    }
    private static void shorts(DataOutputStream out,short[] a)throws IOException{
        out.writeInt(a.length);for(short s:a)out.writeShort(s);
    }
    private static int count(DataInputStream in,int stride,int bytes)throws IOException{
        int n=in.readInt();if(n<0||n%stride!=0||n>in.available()/bytes)throw new IOException("mesh array");return n;
    }
    private static short[] shorts(DataInputStream in,int stride)throws IOException{
        short[] a=new short[count(in,stride,2)];for(int i=0;i<a.length;i++)a[i]=in.readShort();return a;
    }
    private static GlTessellator.Mesh readMesh(DataInputStream in)throws IOException{
        GlTessellator.Mesh m=new GlTessellator.Mesh();
        m.bridges=in.readBoolean();m.originX=in.readDouble();m.originY=in.readDouble();m.scale=in.readDouble();
        m.w=in.readDouble();m.s=in.readDouble();m.e=in.readDouble();m.n=in.readDouble();
        for(double d:new double[]{m.originX,m.originY,m.scale,m.w,m.s,m.e,m.n})
            if(!Double.isFinite(d))throw new IOException("mesh coordinate");
        if(m.scale<=0||m.w>m.e||m.s>m.n)throw new IOException("mesh bounds");
        m.mainIndexStart=in.readInt();m.mainJointStart=in.readInt();m.buildingAreaStart=in.readInt();
        m.areas=shorts(in,9);m.lines=shorts(in,24);
        m.lineIndex=new int[count(in,6,4)];
        for(int i=0;i<m.lineIndex.length;i++){
            int v=in.readInt();if(v<0||v>=m.lines.length/6)throw new IOException("mesh index");m.lineIndex[i]=v;
        }
        m.joints=shorts(in,3);m.buildings3d=shorts(in,12);
        if(!offset(m.mainIndexStart,m.lineIndex.length,6)||!offset(m.mainJointStart,m.joints.length/3,1)
                ||!offset(m.buildingAreaStart,m.areas.length/3,3))throw new IOException("mesh LOD");
        for(int i=2;i<m.areas.length;i+=3)if(m.areas[i]<0||m.areas[i]>2)throw new IOException("area slot");
        for(int i=5;i<m.lines.length;i+=6)if(m.lines[i]<0||m.lines[i]>15)throw new IOException("line slot");
        for(int i=2;i<m.joints.length;i+=3)if(m.joints[i]<0||m.joints[i]>15)throw new IOException("joint slot");
        return m;
    }
    private static boolean offset(int i,int size,int stride){return i==-1||(i>=0&&i<=size&&i%stride==0);}
}
