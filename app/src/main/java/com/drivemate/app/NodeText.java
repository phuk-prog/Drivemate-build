package com.drivemate.app;

import java.util.ArrayList;
import java.util.List;

/** Reads a tile's "nodes" array straight from its JSON bytes into working arrays, with no per-value objects.
 *  Accepts only the exact compiled shape (integers, plain cell-key strings); anything else returns null and the
 *  caller parses the same text with org.json, so behaviour never depends on this fast path. */
final class NodeText {
    private static final class Fail extends RuntimeException{Fail(){super(null,null,false,false);}}
    private final byte[] b;private int i;private final int end;
    private final String[] cellText=new String[32];private final byte[][] cellBytes=new byte[32][];private int cells;
    private NodeText(byte[] b,int from,int end){this.b=b;i=from;this.end=end;}

    static List<DmTileEngine.Node> parse(byte[] text,int from,int end,String key){
        try{return new NodeText(text,from,end).nodes(key);}catch(Fail|ArrayIndexOutOfBoundsException bad){return null;}
    }
    private void ws(){while(i<end&&b[i]<=' ')i++;}
    private void expect(char c){ws();if(i>=end||b[i]!=c)throw new Fail();i++;}
    private boolean more(){ws();if(i>=end)throw new Fail();if(b[i]==','){i++;return true;}return false;}
    private long num(){
        ws();boolean neg=false;if(i<end&&b[i]=='-'){neg=true;i++;}
        int start=i;long v=0;
        while(i<end&&b[i]>='0'&&b[i]<='9'){v=v*10+(b[i]-'0');i++;if(i-start>18)throw new Fail();}
        if(i==start)throw new Fail();
        if(i<end&&(b[i]=='.'||b[i]=='e'||b[i]=='E'))throw new Fail();
        return neg?-v:v;
    }
    private String cell(){
        ws();if(i>=end||b[i]!='"')throw new Fail();int s=++i;
        while(i<end&&b[i]!='"'){if(b[i]=='\\')throw new Fail();i++;}
        if(i>=end)throw new Fail();int len=i-s;i++;
        for(int c=0;c<cells;c++){byte[] t=cellBytes[c];if(t.length==len){int k=0;while(k<len&&t[k]==b[s+k])k++;if(k==len)return cellText[c];}}
        String v=new String(b,s,len,java.nio.charset.StandardCharsets.UTF_8);
        if(cells<cellText.length){cellText[cells]=v;cellBytes[cells]=java.util.Arrays.copyOfRange(b,s,s+len);cells++;}
        return v;
    }
    private List<DmTileEngine.Node> nodes(String key){
        List<DmTileEngine.Node> out=new ArrayList<>();
        expect('[');ws();
        if(i<end&&b[i]==']'){i++;return out;}
        do{
            expect('[');long id=num();expect(',');long lat=num();expect(',');long lon=num();expect(',');
            if(lat<Integer.MIN_VALUE||lat>Integer.MAX_VALUE||lon<Integer.MIN_VALUE||lon>Integer.MAX_VALUE)throw new Fail();
            expect('[');ws();
            long[] eid=new long[4],dst=new long[4],way=new long[4];String[] cl=new String[4];double[] len=new double[4],sec=new double[4];int n=0;
            if(i<end&&b[i]==']')i++;
            else{do{
                if(n==eid.length){int c=n*2;eid=java.util.Arrays.copyOf(eid,c);dst=java.util.Arrays.copyOf(dst,c);way=java.util.Arrays.copyOf(way,c);cl=java.util.Arrays.copyOf(cl,c);len=java.util.Arrays.copyOf(len,c);sec=java.util.Arrays.copyOf(sec,c);}
                expect('[');eid[n]=num();expect(',');dst[n]=num();expect(',');cl[n]=cell();expect(',');way[n]=num();expect(',');len[n]=num()/1000.0;expect(',');sec[n]=num()/1000.0;expect(']');n++;
            }while(more());expect(']');}
            expect(',');expect('[');ws();
            long[][] rules;
            if(i<end&&b[i]==']'){i++;rules=new long[0][];}
            else{
                List<long[]> r=new ArrayList<>();
                do{expect('[');long x=num();expect(',');long y=num();expect(',');long z=num();expect(']');r.add(new long[]{x,y,z});}while(more());
                expect(']');rules=r.toArray(new long[0][]);
            }
            expect(']');
            out.add(new DmTileEngine.Node(id,(int)lat,(int)lon,key,java.util.Arrays.copyOf(eid,n),java.util.Arrays.copyOf(dst,n),java.util.Arrays.copyOf(cl,n),java.util.Arrays.copyOf(way,n),java.util.Arrays.copyOf(len,n),java.util.Arrays.copyOf(sec,n),rules));
        }while(more());
        expect(']');ws();if(i!=end)throw new Fail();
        return out;
    }
}
