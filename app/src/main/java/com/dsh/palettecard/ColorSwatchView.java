package com.dsh.palettecard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * 配色方案卡片里的单个圆形色块：柔和投影环 + 圆形颜色 + 下方 HEX 标签。
 */
public class ColorSwatchView extends View {

    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final float density;
    private final float scaledDensity;

    private int color = 0xFFFFFFFF;
    private String hex = "#FFFFFF";

    public ColorSwatchView(Context context) {
        this(context, null);
    }

    public ColorSwatchView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ColorSwatchView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        haloPaint.setStyle(Paint.Style.FILL);
        haloPaint.setColor(0x12000000);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(dp(1f));
        outlinePaint.setColor(0x2E000000);
        textPaint.setColor(0xCC4E433B);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setClickable(true);
        setFocusable(true);
    }

    public void setColor(int color) {
        this.color = color & 0xFFFFFF;
        this.hex = ColorSchemeEngine.formatHex(this.color);
        setContentDescription(getContext().getString(R.string.scheme_swatch_desc, hex));
        invalidate();
    }

    public int getColor() {
        return color;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        float diameter = Math.min(dp(44f), Math.min(width - dp(6f), height - dp(22f)));
        if (diameter <= 0) {
            return;
        }
        float centerX = width / 2f;
        float centerY = dp(3f) + diameter / 2f;
        float radius = diameter / 2f;

        // 两层极淡的外扩圆，给色块一点悬浮的柔软阴影。
        haloPaint.setAlpha(0x0E);
        canvas.drawCircle(centerX, centerY + dp(1.6f), radius + dp(2.4f), haloPaint);
        haloPaint.setAlpha(0x16);
        canvas.drawCircle(centerX, centerY + dp(0.6f), radius + dp(1.2f), haloPaint);

        circlePaint.setColor(0xFF000000 | color);
        canvas.drawCircle(centerX, centerY, radius, circlePaint);
        canvas.drawCircle(centerX, centerY, radius, outlinePaint);

        float textSize = dpSp(10.5f);
        textPaint.setTextSize(textSize);
        float availableWidth = Math.max(1f, width - dp(4f));
        float measuredWidth = textPaint.measureText(hex);
        if (measuredWidth > availableWidth) {
            textPaint.setTextSize(textSize * availableWidth / measuredWidth);
        }
        Paint.FontMetrics fontMetrics = textPaint.getFontMetrics();
        float baseline = height - dp(3f) - fontMetrics.descent;
        canvas.drawText(hex, centerX, baseline, textPaint);
    }

    private float dp(float value) {
        return value * density;
    }

    private float dpSp(float value) {
        return value * scaledDensity;
    }
}
