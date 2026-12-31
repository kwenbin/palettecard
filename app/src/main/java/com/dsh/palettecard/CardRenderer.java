package com.dsh.palettecard;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * 把“原图 + 色卡”合成一张可保存/分享的图片。
 * 使用纯 Android Canvas 绘制，输出 PNG/JPEG 均可。
 */
public final class CardRenderer {

    private static final int MAX_CONTENT_WIDTH = 1472;
    private static final int MAX_IMAGE_HEIGHT = 3000;
    private static final int HEX_TEXT_COLOR = 0xFF8B7D72;

    private CardRenderer() {
    }

    public static Bitmap render(Bitmap source, int[] colors) {
        return render(source, colors, ExportSettings.SHAPE_CIRCLE);
    }

    /**
     * @param swatchShape 主色色块形状：{@link ExportSettings#SHAPE_CIRCLE} 圆形，
     *                    {@link ExportSettings#SHAPE_ROUNDED_SQUARE} 小圆角方形。
     */
    public static Bitmap render(Bitmap source, int[] colors, int swatchShape) {
        if (source == null || source.isRecycled() || source.getWidth() <= 0 || source.getHeight() <= 0) {
            throw new IllegalArgumentException("Invalid source bitmap");
        }
        if (colors == null || colors.length == 0) {
            throw new IllegalArgumentException("Palette must not be empty");
        }

        float aspect = source.getHeight() / (float) source.getWidth();
        int imageWidth = MAX_CONTENT_WIDTH;
        int imageHeight = Math.round(imageWidth * aspect);
        if (imageHeight > MAX_IMAGE_HEIGHT) {
            imageHeight = MAX_IMAGE_HEIGHT;
            imageWidth = Math.max(1, Math.round(imageHeight / aspect));
        }

        float unit = imageWidth / (float) MAX_CONTENT_WIDTH;
        int margin = Math.max(20, Math.round(64f * unit));
        int sectionGap = Math.max(12, Math.round(28f * unit));

        // 导出图里的色卡是圆形色块，HEX 以更柔和的暖灰色写在圆外下方。
        int count = colors.length;
        float circleGap = Math.max(8f, 20f * unit);
        float slotWidth = (imageWidth - circleGap * (count - 1)) / count;
        if (slotWidth <= 0f) {
            circleGap = 0f;
            slotWidth = imageWidth / (float) count;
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

        int cardWidth = imageWidth + margin * 2;
        int cardHeight = margin + imageHeight + sectionGap + paletteHeight + margin;
        Bitmap card = Bitmap.createBitmap(cardWidth, cardHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(card);
        canvas.drawColor(Color.WHITE);

        Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float imageCorner = Math.max(10f, 26f * unit);
        RectF imageRect = new RectF(margin, margin, margin + imageWidth, margin + imageHeight);
        Path imageClip = new Path();
        imageClip.addRoundRect(imageRect, imageCorner, imageCorner, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(imageClip);
        canvas.drawBitmap(source, null, imageRect, bitmapPaint);
        canvas.restore();

        float paletteTop = margin + imageHeight + sectionGap;
        Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint circleBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        circleBorderPaint.setStyle(Paint.Style.STROKE);
        circleBorderPaint.setStrokeWidth(Math.max(1f, 2f * unit));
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
            circlePaint.setColor(0xFF000000 | (colors[i] & 0xFFFFFF));
            swatchRect.set(
                    centerX - swatchRadius, centerY - swatchRadius,
                    centerX + swatchRadius, centerY + swatchRadius);
            canvas.drawRoundRect(swatchRect, swatchCorner, swatchCorner, circlePaint);
            canvas.drawRoundRect(swatchRect, swatchCorner, swatchCorner, circleBorderPaint);
            canvas.drawText(
                    PalettePainter.toHex(colors[i]), centerX, labelBaseline, labelPaint);
        }
        return card;
    }
}
