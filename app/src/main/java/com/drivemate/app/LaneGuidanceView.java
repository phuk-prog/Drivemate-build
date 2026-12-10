package com.drivemate.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * Lane bar for the top of the instruction card, in the style of Waze's: every lane of the road in one row, each with
 * all its directions, thin dividers between lanes, and the lane you should use drawn bold and bright. Lanes that
 * also work are drawn lighter, and the rest are dimmed, so the choice reads at a glance. Nothing is drawn unless
 * the lane data is trusted.
 */
public final class LaneGuidanceView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RouteIntelligence.LaneSection section;
    public LaneGuidanceView(Context context){super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);}
    public void setSection(RouteIntelligence.LaneSection value){
        section=value;
        String phrase=value==null?"":IntelligentGuidance.lanePhrase(value);
        setContentDescription(value==null ? "" : "Lane guidance"+(phrase.isEmpty()?"":": "+phrase));
        invalidate();
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        if(section==null || !section.trusted())return;
        int count=section.lanes.size();
        float width=(float)getWidth()/count, height=getHeight();
        float scale=Math.min(width/42f,height/48f);
        if(scale<=0)return;
        // Thin dividers between lanes.
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(1f,getResources().getDisplayMetrics().density));
        paint.setColor(Color.argb(90,190,215,228));
        for(int i=1;i<count;i++)canvas.drawLine(width*i,height*.22f,width*i,height*.78f,paint);
        for(int i=0;i<count;i++){
            RouteIntelligence.Lane lane=section.lanes.get(i);
            canvas.save();canvas.translate(width*(i+.5f),height/2f);canvas.scale(scale,scale);
            if(lane.preferred){
                // The lane to be in: a lit cell behind a bold white arrow.
                paint.setStyle(Paint.Style.FILL);paint.setColor(Color.rgb(10,92,106));
                canvas.drawRoundRect(-19,-22,19,22,7,7,paint);
                paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2.4f);paint.setColor(Color.rgb(7,214,235));
                canvas.drawRoundRect(-19,-22,19,22,7,7,paint);
            }
            int dim=Color.rgb(111,133,148);
            for(String direction:lane.directions) if(!lane.recommended||!direction.equals(lane.direction))
                arrow(canvas,new RouteIntelligence.Lane(direction,false).symbol(),dim,2.6f);
            if(lane.recommended)arrow(canvas,lane.symbol(),lane.preferred?Color.WHITE:Color.rgb(196,236,232),lane.preferred?4.6f:3.4f);
            canvas.restore();
        }
    }
    private void arrow(Canvas c,String symbol,int color,float stroke){
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(stroke);
        paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);paint.setColor(color);
        Path path=new Path();path.moveTo(0,15);float x=0,y=-13,dx=0,dy=-1;
        switch(symbol){
            case "\u21b0": x=-13;y=-3;dx=-1;dy=0;path.lineTo(0,-3);break;
            case "\u21b1": x=13;y=-3;dx=1;dy=0;path.lineTo(0,-3);break;
            case "\u2196": x=-12;y=-13;dx=-.7f;dy=-.7f;path.lineTo(0,3);break;
            case "\u2197": x=12;y=-13;dx=.7f;dy=-.7f;path.lineTo(0,3);break;
            case "\u293a": case "\u293b":
                float side=symbol.equals("\u293a")?-1:1;
                path.lineTo(0,-6);path.quadTo(0,-17,side*8,-17);
                path.quadTo(side*16,-17,side*16,-6);x=side*16;y=6;dx=0;dy=1;break;
            default: break;
        }
        path.lineTo(x,y);c.drawPath(path,paint);
        Path head=new Path();head.moveTo(x-dx*6-dy*5,y-dy*6+dx*5);
        head.lineTo(x,y);head.lineTo(x-dx*6+dy*5,y-dy*6-dx*5);c.drawPath(head,paint);
    }
}
