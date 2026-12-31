package com.dsh.palettecard;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.Locale;

/**
 * 色条绘制逻辑，界面里的 PaletteStripView 和导出的色卡图片共用。
 */
public final class PalettePainter {

    private static final int DARK_LABEL = 0xFF211A16;
    private static final int LIGHT_LABEL = 0xFFFFFFFF;
    private static final double DARK_LABEL_LUMINANCE = relativeLuminance(0x211A16);

    private PalettePainter() {
    }

    public static void drawBars(
            Canvas canvas,
            float left,
            float top,
            float width,
            float height,
            int[] colors,
            float gap,
            float cornerRadius,
            float minTextSize) {
        if (canvas == null || colors == null || colors.length == 0 || width <= 0 || height <= 0) {
            return;
        }
        int count = colors.length;
        float actualGap = effectiveGap(width, count, gap);
        float barWidth = (width - actualGap * (count - 1)) / count;
        if (barWidth <= 0) {
            return;
        }

        Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(Math.max(1f, cornerRadius * 0.09f));
        edgePaint.setColor(0x26000000);

        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setLetterSpacing(0.02f);
        float textSize = Math.min(height * 0.16f, Math.max(minTextSize, barWidth * 0.25f));
        textPaint.setTextSize(textSize);
        Paint.FontMetrics fontMetrics = textPaint.getFontMetrics();

        RectF bounds = new RectF();
        float textBaselineOffset = -(fontMetrics.ascent + fontMetrics.descent) / 2f;
        for (int i = 0; i < count; i++) {
            int color = colors[i] & 0xFFFFFF;
            float barLeft = left + i * (barWidth + actualGap);
            bounds.set(barLeft, top, barLeft + barWidth, top + height);
            fillPaint.setColor(0xFF000000 | color);
            canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, fillPaint);
            // 很浅的色块在白色卡片上几乎隐形，加一圈极淡的描边保持边界清楚。
            if (relativeLuminance(color) > 0.78) {
                float inset = edgePaint.getStrokeWidth() / 2f;
                bounds.inset(inset, inset);
                canvas.drawRoundRect(
                        bounds,
                        Math.max(0f, cornerRadius - inset),
                        Math.max(0f, cornerRadius - inset),
                        edgePaint);
                bounds.inset(-inset, -inset);
            }

            textPaint.setColor(labelColor(color));
            float centerX = barLeft + barWidth / 2f;
            float centerY = top + height / 2f;
            canvas.save();
            canvas.rotate(90f, centerX, centerY);
            canvas.drawText(toHex(color), centerX, centerY + textBaselineOffset, textPaint);
            canvas.restore();
        }
    }

    public static float barWidth(float totalWidth, int count, float gap) {
        if (count <= 0 || totalWidth <= 0) {
            return 0f;
        }
        float actualGap = effectiveGap(totalWidth, count, gap);
        return (totalWidth - actualGap * (count - 1)) / count;
    }

    public static float effectiveGap(float totalWidth, int count, float gap) {
        if (count <= 1) {
            return 0f;
        }
        float safeGap = Math.max(0f, gap);
        if ((totalWidth - safeGap * (count - 1)) / count < 2f) {
            return 0f;
        }
        return safeGap;
    }

    public static int labelColor(int rgb) {
        double luminance = relativeLuminance(rgb & 0xFFFFFF);
        double contrastWithDark = (luminance + 0.05) / (DARK_LABEL_LUMINANCE + 0.05);
        double contrastWithLight = 1.05 / (luminance + 0.05);
        return contrastWithDark >= contrastWithLight ? DARK_LABEL : LIGHT_LABEL;
    }

    public static String toHex(int rgb) {
        return String.format(Locale.US, "#%06X", rgb & 0xFFFFFF);
    }

    private static double relativeLuminance(int rgb) {
        double r = linearize((rgb >> 16) & 0xFF);
        double g = linearize((rgb >> 8) & 0xFF);
        double b = linearize(rgb & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}
