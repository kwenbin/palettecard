package com.dsh.palettecard;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;

/**
 * 根据图片宽高比测量自身高度，同时允许设置最大高度；竖图超过上限时在视图内
 * 居中缩放显示，保证完整原图不被裁切。
 */
public class AspectImageView extends android.widget.ImageView {

    private int maxHeight;

    public AspectImageView(Context context) {
        super(context);
    }

    public AspectImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setMaxHeight(int maxHeight) {
        int normalized = Math.max(0, maxHeight);
        if (this.maxHeight != normalized) {
            this.maxHeight = normalized;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        Drawable drawable = getDrawable();

        if (drawable == null || widthMode == MeasureSpec.UNSPECIFIED) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        int intrinsicWidth = drawable.getIntrinsicWidth();
        int intrinsicHeight = drawable.getIntrinsicHeight();
        if (intrinsicWidth <= 0 || intrinsicHeight <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        int targetHeight = Math.round(widthSize * (intrinsicHeight / (float) intrinsicWidth));
        if (maxHeight > 0) {
            targetHeight = Math.min(targetHeight, maxHeight);
        }
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        if (heightMode == MeasureSpec.EXACTLY) {
            targetHeight = MeasureSpec.getSize(heightMeasureSpec);
        } else if (heightMode == MeasureSpec.AT_MOST) {
            targetHeight = Math.min(targetHeight, MeasureSpec.getSize(heightMeasureSpec));
        }
        setMeasuredDimension(widthSize, Math.max(0, targetHeight));
    }
}
