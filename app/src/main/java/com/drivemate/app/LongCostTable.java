package com.drivemate.app;

/** Primitive open-addressed best-cost table for the routing hot loop.
 * Supports all signed edge identifiers including zero. No boxed Long/Double churn. */
final class LongCostTable {
    private long[] keys=new long[1024];
    private double[] values=new double[1024];
    private boolean[] used=new boolean[1024];
    private int size;
    int size(){return size;}
    private static int slot(long key,int mask){
        key^=key>>>33;key*=0xff51afd7ed558ccdL;key^=key>>>33;key*=0xc4ceb9fe1a85ec53L;key^=key>>>33;
        return ((int)key)&mask;
    }
    private int locate(long key){
        int mask=keys.length-1,i=slot(key,mask);
        while(used[i]&&keys[i]!=key)i=(i+1)&mask;
        return i;
    }
    double getOrDefault(long key,double fallback){
        int i=locate(key);return used[i]?values[i]:fallback;
    }
    void put(long key,double value){
        int i=locate(key);
        if(used[i]){values[i]=value;return;}
        if((size+1)*10L>keys.length*7L){grow();i=locate(key);}
        keys[i]=key;values[i]=value;used[i]=true;size++;
    }
    private void grow(){
        long[] oldKeys=keys;double[] oldValues=values;boolean[] oldUsed=used;
        keys=new long[oldKeys.length*2];values=new double[keys.length];used=new boolean[keys.length];
        for(int i=0;i<oldKeys.length;i++)if(oldUsed[i]){
            int j=locate(oldKeys[i]);keys[j]=oldKeys[i];values[j]=oldValues[i];used[j]=true;
        }
    }
}
