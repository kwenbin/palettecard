package com.dsh.palettecard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * 暖象牙底色上的柔和环境色光晕：
 * 右上玫瑰、左侧长春花蓝、右下杏色、底部鼠尾草绿。
 * 所有光晕都收在内容区域内（不碰状态栏/导航栏），不会出现色差接缝。
 */
public class AmbientBackgroundView extends View {

    private static final int[] GLOW_COLORS = {
            0x66F3B3C9, // 玫瑰
            0x599FB4EC, // 长春花蓝
            0x4DF8C29C, // 杏色
            0x40A9C8B4  // 鼠尾草绿
    };

    private static final float[] GLOW_X = {0.96f, 0.02f, 0.96f, 0.05f};
    private static final float[] GLOW_Y = {0.30f, 0.57f, 0.73f, 0.86f};
    private static final float[] GLOW_RADIUS = {0.66f, 0.62f, 0.54f, 0.34f};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] centerX = new float[GLOW_COLORS.length];
    private final float[] centerY = new float[GLOW_COLORS.length];
    private final float[] radius = new float[GLOW_COLORS.length];
    private Shader[] shaders = new Shader[0];

    public AmbientBackgroundView(Context context) {
        this(context, null);
    }

    public AmbientBackgroundView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AmbientBackgroundView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        int count = GLOW_COLORS.length;
        shaders = new Shader[count];
        if (width <= 0 || height <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            float r = GLOW_RADIUS[i] * width;
            float x = GLOW_X[i] * width;
            float y = GLOW_Y[i] * height;
            // 让光晕完全落在内容区域内，顶部/底部边缘保持底色。
            if (r * 2f + 2f < height) {
                y = Math.max(r + 1f, Math.min(height - r - 1f, y));
            } else {
                r = Math.max(1f, Math.min(height, width) / 2f - 1f);
                y = height / 2f;
            }
            int color = GLOW_COLORS[i];
            int alpha = (color >>> 24) & 0xFF;
            int mid = ((int) (alpha * 0.42f) << 24) | (color & 0x00FFFFFF);
            int edge = color & 0x00FFFFFF;
            centerX[i] = x;
            centerY[i] = y;
            radius[i] = r;
            shaders[i] = new RadialGradient(
                    x, y, r,
                    new int[]{color, mid, edge},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        for (int i = 0; i < shaders.length; i++) {
            Shader shader = shaders[i];
            if (shader == null) {
                continue;
            }
            paint.setShader(shader);
            canvas.drawCircle(centerX[i], centerY[i], radius[i], paint);
        }
    }
}
