package com.dsh.palettecard;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 导出设置：导出色卡中主色 / 方案色块使用的形状。
 * 与其它界面状态共用 palette_card 偏好文件，默认圆形（保持旧版导出效果）。
 */
public final class ExportSettings {

    public static final int SHAPE_CIRCLE = 0;
    public static final int SHAPE_ROUNDED_SQUARE = 1;
    /** “小圆角方形”的圆角半径占边长的比例，导出渲染与设置页预览共用。 */
    public static final float ROUNDED_CORNER_RATIO = 0.24f;

    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_SWATCH_SHAPE = "export_swatch_shape";

    private ExportSettings() {
    }

    public static int getSwatchShape(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int value = prefs.getInt(KEY_SWATCH_SHAPE, SHAPE_CIRCLE);
        return value == SHAPE_ROUNDED_SQUARE ? SHAPE_ROUNDED_SQUARE : SHAPE_CIRCLE;
    }

    public static void setSwatchShape(Context context, int shape) {
        int normalized = shape == SHAPE_ROUNDED_SQUARE
                ? SHAPE_ROUNDED_SQUARE : SHAPE_CIRCLE;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_SWATCH_SHAPE, normalized)
                .apply();
    }
}
