package com.dsh.palettecard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 设置页“色块形状”选项里的效果预览：用三枚品牌色环展示圆形或小圆角方形。
 * 圆角比例与导出渲染共用 {@link ExportSettings#ROUNDED_CORNER_RATIO}。
 */
public class SwatchShapePreviewView extends View {

    private static final int[] SWATCH_COLORS = {0xFFDE8FA9, 0xFFF1B18C, 0xFF8297DC};

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;

    private int shape = ExportSettings.SHAPE_CIRCLE;

    public SwatchShapePreviewView(Context context) {
        this(context, null);
    }

    public SwatchShapePreviewView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SwatchShapePreviewView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(dp(1f));
        outlinePaint.setColor(0x2E000000);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setShape(int shape) {
        int normalized = shape == ExportSettings.SHAPE_ROUNDED_SQUARE
                ? ExportSettings.SHAPE_ROUNDED_SQUARE : ExportSettings.SHAPE_CIRCLE;
        if (this.shape != normalized) {
            this.shape = normalized;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        int count = SWATCH_COLORS.length;
        float gap = dp(9f);
        float size = Math.min(dp(30f), Math.min(height, (width - gap * (count - 1)) / count));
        if (size <= 0f) {
            return;
        }
        float total = size * count + gap * (count - 1);
        float left = (width - total) / 2f;
        float top = (height - size) / 2f;
        float radius = shape == ExportSettings.SHAPE_ROUNDED_SQUARE
                ? size * ExportSettings.ROUNDED_CORNER_RATIO
                : size / 2f;
        for (int i = 0; i < count; i++) {
            float itemLeft = left + i * (size + gap);
            rect.set(itemLeft, top, itemLeft + size, top + size);
            fillPaint.setColor(SWATCH_COLORS[i]);
            canvas.drawRoundRect(rect, radius, radius, fillPaint);
            canvas.drawRoundRect(rect, radius, radius, outlinePaint);
        }
    }

    private float dp(float value) {
        return value * density;
    }
}
