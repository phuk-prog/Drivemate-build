package com.drivemate.app;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import java.util.regex.*;
/** Highlight provider-supplied road numbers only; never infer them from a street name. */
final class DrivingRoadLabel {
    private static final Pattern REF=Pattern.compile("(?<![A-Za-z0-9])(?:M[0-9]{1,3}|A[0-9]{1,4}|B[0-9]{1,4})(?![A-Za-z0-9])");
    static CharSequence highlight(String raw){
        String s=raw==null?"":raw;SpannableString out=new SpannableString(s);Matcher m=REF.matcher(s);
        while(m.find())out.setSpan(new Shield(m.group().charAt(0)),m.start(),m.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return out;
    }
    /** Background and text colours of a UK road-number badge: blue motorway, white A/B road with a dark border. */
    static int[] colours(char kind){
        return kind=='M'?new int[]{0xff164d94,0xffffffff,0xffffffff}:new int[]{0xffffffff,0xff111111,0xff111111};
    }
    /**
     * A road number drawn as a small rounded sign (like a UK road sign), not as a flat highlight: the old plain
     * white box looked like selected text (owner report, "A590", 29 Nov 2026).
     */
    static final class Shield extends ReplacementSpan {
        final int background,text,border;
        Shield(char kind){int[] c=colours(kind);background=c[0];text=c[1];border=c[2];}
        private float pad(Paint p){return p.getTextSize()*.22f;}
        @Override public int getSize(Paint paint,CharSequence s,int start,int end,Paint.FontMetricsInt fm){
            Paint p=new Paint(paint);p.setFakeBoldText(true);
            if(fm!=null)paint.getFontMetricsInt(fm);
            return Math.round(p.measureText(s,start,end)+2*pad(paint)+p.getTextSize()*.12f);
        }
        @Override public void draw(Canvas c,CharSequence s,int start,int end,float x,int top,int y,int bottom,Paint paint){
            Paint p=new Paint(paint);p.setAntiAlias(true);p.setFakeBoldText(true);
            float pad=pad(paint),w=p.measureText(s,start,end),m=p.getTextSize()*.06f;
            Paint.FontMetrics f=p.getFontMetrics();
            RectF box=new RectF(x+m,y+f.ascent-pad*.35f,x+m+w+2*pad,y+f.descent+pad*.15f);
            float r=p.getTextSize()*.18f,stroke=Math.max(1.5f,p.getTextSize()*.06f);
            p.setStyle(Paint.Style.FILL);p.setColor(background);c.drawRoundRect(box,r,r,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(stroke);p.setColor(border);
            RectF inner=new RectF(box);inner.inset(stroke*1.6f,stroke*1.6f);c.drawRoundRect(inner,r*.7f,r*.7f,p);
            p.setStyle(Paint.Style.FILL);p.setColor(text);c.drawText(s,start,end,x+m+pad,y,p);
        }
    }
}
