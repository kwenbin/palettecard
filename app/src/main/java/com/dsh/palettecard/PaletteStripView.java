package com.dsh.palettecard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * 竖条色卡。数量变化时自动等分宽度；轻点复制颜色，长按打开配色方案。
 */
@SuppressLint("ClickableViewAccessibility")
public class PaletteStripView extends View {

    public interface OnColorClickListener {
        void onColorClick(int index, int color);
    }

    public interface OnColorLongClickListener {
        void onColorLongClick(int index, int color);
    }

    private int[] colors = new int[0];
    private float gap;
    private float cornerRadius;
    private float minTextSize;
    private float pressedStrokeWidth;
    private int touchSlop;

    private OnColorClickListener colorClickListener;
    private OnColorLongClickListener colorLongClickListener;
    private int pressedIndex = -1;
    private boolean longPressFired;
    private float downX;
    private float downY;

    private final Paint pressedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pressedOutline = new RectF();
    private final Runnable longPressRunnable = () -> {
        if (pressedIndex >= 0 && pressedIndex < colors.length
                && colorLongClickListener != null) {
            int index = pressedIndex;
            pressedIndex = -1;
            longPressFired = true;
            invalidate();
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            colorLongClickListener.onColorLongClick(index, colors[index]);
        }
    };

    public PaletteStripView(Context context) {
        this(context, null);
    }

    public PaletteStripView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PaletteStripView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = getResources().getDisplayMetrics().density;
        gap = 7f * density;
        cornerRadius = 16f * density;
        minTextSize = 11f * density;
        pressedStrokeWidth = 2f * density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        pressedPaint.setStyle(Paint.Style.STROKE);
        pressedPaint.setStrokeWidth(pressedStrokeWidth);
        setClickable(true);
        setFocusable(true);
    }

    public void setPalette(int[] palette) {
        colors = palette == null ? new int[0] : palette.clone();
        pressedIndex = -1;
        StringBuilder description = new StringBuilder();
        description.append("色卡，共 ").append(colors.length).append(" 种主色");
        if (colors.length > 0) {
            description.append("：");
            for (int i = 0; i < colors.length; i++) {
                if (i > 0) {
                    description.append("、");
                }
                description.append(PalettePainter.toHex(colors[i]));
            }
            description.append("。轻点色块可复制，长按色块可打开配色方案；无障碍操作会复制全部色号。");
        }
        setContentDescription(description.toString());
        invalidate();
    }

    public int[] getPalette() {
        return colors.clone();
    }

    public void setOnColorClickListener(OnColorClickListener listener) {
        colorClickListener = listener;
    }

    public void setOnColorLongClickListener(OnColorLongClickListener listener) {
        colorLongClickListener = listener;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (colors.length == 0 || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        PalettePainter.drawBars(
                canvas, 0f, 0f, getWidth(), getHeight(),
                colors, gap, cornerRadius, minTextSize);

        if (pressedIndex >= 0 && pressedIndex < colors.length) {
            float barWidth = PalettePainter.barWidth(getWidth(), colors.length, gap);
            float actualGap = PalettePainter.effectiveGap(getWidth(), colors.length, gap);
            float left = pressedIndex * (barWidth + actualGap);
            pressedOutline.set(left, 0f, left + barWidth, getHeight());
            float inset = pressedStrokeWidth / 2f;
            pressedOutline.inset(inset, inset);
            int labelColor = PalettePainter.labelColor(colors[pressedIndex]);
            pressedPaint.setColor((labelColor & 0x00FFFFFF) | 0xB3000000);
            canvas.drawRoundRect(
                    pressedOutline,
                    Math.max(0f, cornerRadius - inset),
                    Math.max(0f, cornerRadius - inset),
                    pressedPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isClickable() || colors.length == 0) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                removeCallbacks(longPressRunnable);
                longPressFired = false;
                downX = event.getX();
                downY = event.getY();
                pressedIndex = indexAt(downX);
                if (pressedIndex >= 0 && colorLongClickListener != null) {
                    postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout());
                }
                invalidate();
                return pressedIndex >= 0;
            case MotionEvent.ACTION_MOVE:
                if (pressedIndex >= 0
                        && (Math.abs(event.getX() - downX) > touchSlop
                        || Math.abs(event.getY() - downY) > touchSlop)) {
                    pressedIndex = -1;
                    removeCallbacks(longPressRunnable);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPressRunnable);
                int selected = pressedIndex;
                boolean wasLongPress = longPressFired;
                pressedIndex = -1;
                longPressFired = false;
                invalidate();
                if (!wasLongPress && selected >= 0 && selected < colors.length) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (colorClickListener != null) {
                        colorClickListener.onColorClick(selected, colors[selected]);
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPressRunnable);
                pressedIndex = -1;
                longPressFired = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(longPressRunnable);
        super.onDetachedFromWindow();
    }

    private int indexAt(float x) {
        if (colors.length == 0 || getWidth() <= 0) {
            return -1;
        }
        float barWidth = PalettePainter.barWidth(getWidth(), colors.length, gap);
        float actualGap = PalettePainter.effectiveGap(getWidth(), colors.length, gap);
        if (barWidth <= 0) {
            return -1;
        }
        for (int i = 0; i < colors.length; i++) {
            float left = i * (barWidth + actualGap);
            if (x >= left && x <= left + barWidth) {
                return i;
            }
        }
        return -1;
    }
}
