package com.drivemate.app;

import android.content.Context;
import android.view.View;
import android.widget.GridLayout;

/** Reflows visible trip controls instead of squeezing them into narrow fixed-height buttons. */
final class AccessibleActionGrid extends GridLayout {
    private int previousColumns=-1;
    private long previousVisible=-1;
    AccessibleActionGrid(Context context){super(context);}
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int available=Math.max(0,MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight());
        int count=0;long mask=0;
        for(int i=0;i<getChildCount();i++)if(getChildAt(i).getVisibility()!=View.GONE){count++;mask|=1L<<i;}
        int columns=AccessibilityPolicy.columns((int)(available/getResources().getDisplayMetrics().density),getResources().getConfiguration().fontScale,count);
        if(columns!=previousColumns||mask!=previousVisible){
            setColumnCount(Math.max(columns,Math.max(1,previousColumns)));
            previousColumns=columns;previousVisible=mask;
            int position=0;
            for(int i=0;i<getChildCount();i++){
                View child=getChildAt(i);int slot=child.getVisibility()==View.GONE?0:position++;
                GridLayout.LayoutParams p=new GridLayout.LayoutParams(GridLayout.spec(slot/columns),GridLayout.spec(slot%columns,1f));
                p.width=0;p.height=LayoutParams.WRAP_CONTENT;
                p.setGravity(android.view.Gravity.FILL_HORIZONTAL);
                child.setLayoutParams(p);
            }
            setColumnCount(columns);
        }
        super.onMeasure(widthSpec,heightSpec);
    }
}
