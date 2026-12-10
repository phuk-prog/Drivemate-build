package com.drivemate.app;
import java.io.*;
import java.nio.file.*;

/** Stores the exact catalog/signature pair as one atomic file, after caller verification. */
final class VerifiedCatalogStore {
    static final int MAX_CATALOG=4000000,MAX_SIGNATURE=4096;
    static final class Pair {final byte[] catalog,signature;Pair(byte[] c,byte[] s){catalog=c;signature=s;}}
    interface Mover {void move(Path from,Path to)throws IOException;}
    static Pair read(File directory)throws IOException{
        try(DataInputStream in=new DataInputStream(new FileInputStream(new File(directory,"verified-catalog.bin")))){
            if(in.readInt()!=0x444d4331)throw new IOException("Invalid catalog envelope");
            int c=in.readInt(),s=in.readInt();bounds(c,s);
            byte[] raw=new byte[c],sig=new byte[s];in.readFully(raw);in.readFully(sig);
            if(in.read()!=-1)throw new IOException("Unexpected catalog envelope bytes");
            return new Pair(raw,sig);
        }
    }
    private static void bounds(int c,int s)throws IOException{
        if(c<1||c>MAX_CATALOG||s<1||s>MAX_SIGNATURE)throw new IOException("Invalid catalog envelope size");
    }
    static void write(File directory,byte[] raw,byte[] sig)throws IOException{
        write(directory,raw,sig,(from,to)->Files.move(from,to,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING));
    }
    static void write(File directory,byte[] raw,byte[] sig,Mover mover)throws IOException{
        bounds(raw.length,sig.length);
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Catalog storage unavailable");
        Path stage=Files.createTempFile(directory.toPath(),"catalog-",".tmp");
        try{
            try(FileOutputStream file=new FileOutputStream(stage.toFile());DataOutputStream out=new DataOutputStream(file)){
                out.writeInt(0x444d4331);out.writeInt(raw.length);out.writeInt(sig.length);out.write(raw);out.write(sig);out.flush();file.getFD().sync();
            }
            // No delete-then-rename fallback: unsupported/failed atomic moves retain the previous pair.
            mover.move(stage,new File(directory,"verified-catalog.bin").toPath());
        }finally{Files.deleteIfExists(stage);}
    }
}
