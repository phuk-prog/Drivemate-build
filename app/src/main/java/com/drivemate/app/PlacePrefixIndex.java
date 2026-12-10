package com.drivemate.app;
import java.util.*;

/** Immutable per-cell search index: the original whole-text prefix lookups, plus any-order word lookups (see {@link AddressQuery}). */
final class PlacePrefixIndex {
    private static final class Entry {
        final String key;final int row;
        Entry(String key,int row){this.key=key;this.row=row;}
    }
    private final Entry[] names,postcodes;
    private final String[] lower;
    private Entry[] wordIndex;
    /** Rows read per query word at most, so a very common word cannot make one keystroke slow. */
    private static final int WORD_ROW_CAP=4000;
    PlacePrefixIndex(String[] name,String[] postcode){
        ArrayList<Entry> n=new ArrayList<>(),p=new ArrayList<>();
        lower=new String[name.length];
        for(int i=0;i<name.length;i++){
            lower[i]=name[i].toLowerCase(Locale.ROOT);
            n.add(new Entry(lower[i],i));
            if(postcode[i]!=null)p.add(new Entry(postcode[i].replace(" ","").toLowerCase(Locale.ROOT),i));
        }
        Comparator<Entry> byKey=Comparator.comparing((Entry e)->e.key);
        n.sort(byKey);p.sort(byKey);names=n.toArray(new Entry[0]);postcodes=p.toArray(new Entry[0]);
    }
    private static void collect(Entry[] entries,String query,int limit,TreeSet<Integer> rows){
        int lo=lower(entries,query);
        for(int i=lo;i<entries.length&&entries[i].key.startsWith(query);i++){
            rows.add(entries[i].row);
            if(rows.size()>limit)rows.pollLast();
        }
    }
    private static int lower(Entry[] entries,String query){
        int lo=0,hi=entries.length;
        while(lo<hi){int mid=(lo+hi)>>>1;if(entries[mid].key.compareTo(query)<0)lo=mid+1;else hi=mid;}
        return lo;
    }
    int[] find(String query,int limit){
        if(limit<=0)return new int[0];
        String q=query.trim().toLowerCase(Locale.ROOT);
        if(q.length()<2)return new int[0];
        TreeSet<Integer> rows=new TreeSet<>();
        collect(names,q,limit,rows);collect(postcodes,q.replace(" ",""),limit,rows);
        int[] out=new int[rows.size()];int i=0;for(int row:rows)out[i++]=row;return out;
    }
    private synchronized Entry[] wordIndex(){
        if(wordIndex==null){
            ArrayList<Entry> all=new ArrayList<>();
            for(int i=0;i<lower.length;i++)for(String w:new LinkedHashSet<>(AddressQuery.split(lower[i])))all.add(new Entry(w,i));
            all.sort(Comparator.comparing((Entry e)->e.key));
            wordIndex=all.toArray(new Entry[0]);
        }
        return wordIndex;
    }
    /** Best matches first: text that starts with the query, then the same words in order, then any order; ties by row. */
    int[] findRanked(String query,int limit){
        if(limit<=0)return new int[0];
        AddressQuery q=AddressQuery.parse(query);
        if(q.empty()||query.trim().length()<2)return new int[0];
        TreeSet<Integer> candidates=new TreeSet<>();
        // Whole-text prefix and postcode prefix lookups, as before.
        TreeSet<Integer> prefixRows=new TreeSet<>();
        String text=query.trim().toLowerCase(Locale.ROOT);
        collect(names,text,WORD_ROW_CAP,prefixRows);collect(postcodes,text.replace(" ",""),WORD_ROW_CAP,prefixRows);
        candidates.addAll(prefixRows);
        // Word lookups: rows holding a word that starts the most selective query word, then checked against the rest.
        Entry[] idx=wordIndex();
        for(String alt:q.words.get(q.anchor())){
            int read=0;
            for(int i=lower(idx,alt);i<idx.length&&idx[i].key.startsWith(alt)&&read<WORD_ROW_CAP;i++,read++){
                int row=idx[i].row;
                if(candidates.contains(row))continue;
                if(q.matches(AddressQuery.split(lower[row])))candidates.add(row);
            }
        }
        List<int[]> scored=new ArrayList<>();
        for(int row:candidates){
            List<String> words=AddressQuery.split(lower[row]);
            if(!prefixRows.contains(row)&&!q.matches(words))continue;
            scored.add(new int[]{prefixRows.contains(row)?0:q.tier(lower[row],words),row});
        }
        scored.sort((a,b)->a[0]!=b[0]?Integer.compare(a[0],b[0]):Integer.compare(a[1],b[1]));
        int n=Math.min(limit,scored.size());int[] out=new int[n];
        for(int i=0;i<n;i++)out[i]=scored.get(i)[1];
        return out;
    }
    /** Ranking tier of one row for a query (0 best); used to merge results from several cells. */
    int tier(String query,int row){
        AddressQuery q=AddressQuery.parse(query);
        return q.empty()?2:q.tier(lower[row],AddressQuery.split(lower[row]));
    }
}
