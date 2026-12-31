package com.dsh.palettecard;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * 配色方案导出图：上方输入色，下方该方案的圆形色块。
 * 沿用主色色卡的白底、圆角、低对比 HEX 标签视觉。
 */
public final class SchemeCardRenderer {

    private static final int MAX_CONTENT_WIDTH = 1472;
    private static final int HEX_TEXT_COLOR = 0xFF8B7D72;

    private SchemeCardRenderer() {
    }

    public static Bitmap render(int inputColor, int[] schemeColors) {
        return render(inputColor, schemeColors, ExportSettings.SHAPE_CIRCLE);
    }

    /**
     * @param swatchShape 方案色块形状：{@link ExportSettings#SHAPE_CIRCLE} 圆形，
     *                    {@link ExportSettings#SHAPE_ROUNDED_SQUARE} 小圆角方形。
     */
    public static Bitmap render(int inputColor, int[] schemeColors, int swatchShape) {
        if (schemeColors == null || schemeColors.length == 0) {
            throw new IllegalArgumentException("Scheme palette must not be empty");
        }

        float unit = 1f;
        int contentWidth = MAX_CONTENT_WIDTH;
        int margin = 64;
        int sectionGap = 28;
        int inputHeight = Math.round(contentWidth * 0.34f);
        int count = schemeColors.length;

        float circleGap = Math.max(8f, 20f * unit);
        float slotWidth = (contentWidth - circleGap * (count - 1)) / count;
        if (slotWidth <= 0f) {
            circleGap = 0f;
            slotWidth = contentWidth / (float) count;
        }
        float diameter = Math.min(slotWidth * 0.72f, 200f * unit);
        diameter = Math.min(diameter, slotWidth);
        float labelTextSize = Math.max(8f, Math.min(32f * unit, slotWidth * 0.20f));
        float labelGap = Math.max(8f, 18f * unit);

        Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        labelPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(labelTextSize);
        labelPaint.setColor(HEX_TEXT_COLOR);
        Paint.FontMetrics labelMetrics = labelPaint.getFontMetrics();
        float labelBlockHeight = labelMetrics.descent - labelMetrics.ascent;
        int paletteHeight = Math.max(
                1, Math.round(diameter + labelGap + labelBlockHeight));

        int cardWidth = contentWidth + margin * 2;
        int cardHeight = margin + inputHeight + sectionGap + paletteHeight + margin;
        Bitmap card = Bitmap.createBitmap(cardWidth, cardHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(card);
        canvas.drawColor(0xFFFFFFFF);

        float corner = 26f * unit;
        RectF inputRect = new RectF(
                margin, margin, margin + contentWidth, margin + inputHeight);
        Paint blockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        blockPaint.setColor(0xFF000000 | (inputColor & 0xFFFFFF));
        canvas.drawRoundRect(inputRect, corner, corner, blockPaint);
        Paint blockBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        blockBorderPaint.setStyle(Paint.Style.STROKE);
        blockBorderPaint.setStrokeWidth(2f * unit);
        blockBorderPaint.setColor(0x22000000);
        canvas.drawRoundRect(inputRect, corner, corner, blockBorderPaint);

        Paint inputLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        inputLabelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        inputLabelPaint.setTextAlign(Paint.Align.CENTER);
        inputLabelPaint.setTextSize(Math.min(inputHeight * 0.16f, contentWidth * 0.065f));
        inputLabelPaint.setColor(PalettePainter.labelColor(inputColor));
        Paint.FontMetrics inputMetrics = inputLabelPaint.getFontMetrics();
        float inputBaseline = inputRect.centerY()
                - (inputMetrics.ascent + inputMetrics.descent) / 2f;
        canvas.drawText(
                ColorSchemeEngine.formatHex(inputColor),
                inputRect.centerX(),
                inputBaseline,
                inputLabelPaint);

        float paletteTop = margin + inputHeight + sectionGap;
        Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint circleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        circleBorderPaint.setStyle(Paint.Style.STROKE);
        circleBorderPaint.setStrokeWidth(2f * unit);
        circleBorderPaint.setColor(0x22000000);
        boolean roundedSquare = swatchShape == ExportSettings.SHAPE_ROUNDED_SQUARE;
        float swatchCorner = roundedSquare
                ? diameter * ExportSettings.ROUNDED_CORNER_RATIO : diameter / 2f;
        float swatchRadius = diameter / 2f;
        RectF swatchRect = new RectF();
        float labelBaseline = paletteTop + diameter + labelGap - labelMetrics.ascent;
        for (int i = 0; i < count; i++) {
            float centerX = margin + i * (slotWidth + circleGap) + slotWidth / 2f;
            float centerY = paletteTop + diameter / 2f;
            circlePaint.setColor(0xFF000000 | (schemeColors[i] & 0xFFFFFF));
            swatchRect.set(
                    centerX - swatchRadius, centerY - swatchRadius,
                    centerX + swatchRadius, centerY + swatchRadius);
            canvas.drawRoundRect(swatchRect, swatchCorner, swatchCorner, circlePaint);
            canvas.drawRoundRect(swatchRect, swatchCorner, swatchCorner, circleBorderPaint);
            canvas.drawText(
                    ColorSchemeEngine.formatHex(schemeColors[i]),
                    centerX,
                    labelBaseline,
                    labelPaint);
        }
        return card;
    }
}
