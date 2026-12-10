package com.drivemate.app;

import java.util.*;

/** Recognition hypotheses are search text, never verified destinations or navigation commands. */
final class VoiceSearchPolicy {
    static final int MAX_RESULTS=5,MAX_QUERY=100;
    private VoiceSearchPolicy(){}
    static List<String> alternatives(List<?> raw){
        List<String> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        if(raw==null)return out;
        // Bound work even if a third-party recognizer ignores EXTRA_MAX_RESULTS.
        for(int n=0;n<Math.min(raw.size(),20)&&out.size()<MAX_RESULTS;n++){
            Object item=raw.get(n);if(!(item instanceof String))continue;
            String value=(String)item;if(value.length()>400)continue;
            StringBuilder clean=new StringBuilder();boolean gap=false,invalid=false;
            for(int i=0;i<value.length();){
                int c=value.codePointAt(i);i+=Character.charCount(c);
                if(Character.isWhitespace(c)||Character.isSpaceChar(c)){gap=clean.length()>0;continue;}
                if(Character.isISOControl(c)||Character.getType(c)==Character.FORMAT||Character.getType(c)==Character.SURROGATE){invalid=true;break;}
                if(gap){clean.append(' ');gap=false;}clean.appendCodePoint(c);
            }
            String query=clean.toString();
            if(!invalid&&query.length()>=2&&query.length()<=MAX_QUERY&&seen.add(query.toLowerCase(Locale.ROOT)))out.add(query);
        }
        return out;
    }
    static final class Session {
        private boolean pending,offered;private long revision;
        boolean begin(boolean allowed){if(!allowed||pending)return false;revision++;offered=false;pending=true;return true;}
        boolean finish(boolean allowed){boolean accept=pending&&allowed;pending=false;offered=accept;return accept;}
        boolean pending(){return pending;}
        void restorePending(boolean value){pending=value;offered=false;revision++;}
        long revision(){return revision;}
        boolean choose(long expected,boolean allowed){
            boolean accept=allowed&&offered&&!pending&&revision==expected;
            if(revision==expected)offered=false;
            return accept;
        }
    }
}
