package com.dsh.palettecard;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;

/**
 * 限制最大高度的 ScrollView：
 * 正文折叠时按内容高度 wrap_content；展开后超过 maxHeight 时改为内部滚动，
 * 让下方的“展开全文 / 收起”按钮始终保持可见可点。
 */
public class MaxHeightScrollView extends ScrollView {

    private int maxHeight;

    public MaxHeightScrollView(Context context) {
        super(context);
    }

    public MaxHeightScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public MaxHeightScrollView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setMaxHeight(int maxHeightPx) {
        if (maxHeight != maxHeightPx) {
            maxHeight = maxHeightPx;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (maxHeight > 0) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            if (mode == MeasureSpec.UNSPECIFIED
                    || (mode == MeasureSpec.AT_MOST && size > maxHeight)) {
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
