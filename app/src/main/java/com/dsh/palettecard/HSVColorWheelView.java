package com.dsh.palettecard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * HSV 颜色选择器：
 * - 外圈是 Hue 色相环（0° 在顶部，顺时针增加）
 * - 内部是 S（横轴）× V（纵轴）方块；顶部 V=1，底部 V=0
 * 两部分都支持按住/滑动实时更新。
 */
@SuppressLint("ClickableViewAccessibility")
public class HSVColorWheelView extends View {

    public interface OnHsvChangedListener {
        void onHsvChanged(float hue, float saturation, float value);
    }

    private static final int DRAG_NONE = 0;
    private static final int DRAG_HUE = 1;
    private static final int DRAG_SQUARE = 2;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hueSquarePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint whiteGradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blackGradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint squareBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF squareRect = new RectF();
    private final float density;

    private SweepGradient sweepGradient;
    private LinearGradient whiteGradient;
    private LinearGradient blackGradient;
    private float centerX;
    private float centerY;
    private float outerRadius;
    private float innerRadius;
    private float ringRadius;
    private float squareCorner;

    private float hue;
    private float saturation;
    private float value = 1f;
    private int dragMode = DRAG_NONE;
    private OnHsvChangedListener listener;

    public HSVColorWheelView(Context context) {
        this(context, null);
    }

    public HSVColorWheelView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public HSVColorWheelView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        ringPaint.setStyle(Paint.Style.STROKE);
        squareBorderPaint.setStyle(Paint.Style.STROKE);
        squareBorderPaint.setStrokeWidth(dp(1f));
        squareBorderPaint.setColor(0x24000000);
        markerOutlinePaint.setStyle(Paint.Style.STROKE);
        markerOutlinePaint.setStrokeWidth(dp(1.5f));
        markerOutlinePaint.setColor(0x73000000);
        markerFillPaint.setStyle(Paint.Style.FILL);
        markerFillPaint.setColor(0xFFFFFFFF);
        markerHaloPaint.setStyle(Paint.Style.FILL);
        markerHaloPaint.setColor(0x33000000);
        squareCorner = dp(14f);
    }

    public void setOnHsvChangedListener(OnHsvChangedListener listener) {
        this.listener = listener;
    }

    public void setHsv(float hue, float saturation, float value) {
        this.hue = normalizeHue(hue);
        this.saturation = clamp01(saturation);
        this.value = clamp01(value);
        invalidate();
    }

    public float getHue() {
        return hue;
    }

    public float getSaturation() {
        return saturation;
    }

    public float getValue() {
        return value;
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        centerX = width / 2f;
        centerY = height / 2f;
        outerRadius = Math.max(0f, Math.min(width, height) / 2f - dp(10f));
        float ringWidth = Math.max(dp(16f), outerRadius * 0.28f);
        innerRadius = Math.max(0f, outerRadius - ringWidth);
        ringRadius = (outerRadius + innerRadius) / 2f;
        ringPaint.setStrokeWidth(ringWidth);

        float side = innerRadius * 1.30f;
        squareRect.set(
                centerX - side / 2f,
                centerY - side / 2f,
                centerX + side / 2f,
                centerY + side / 2f);

        if (outerRadius > 0f) {
            int[] ringColors = new int[]{
                    0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF,
                    0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
            };
            float[] positions = new float[]{0f, 1f / 6f, 2f / 6f, 3f / 6f, 4f / 6f, 5f / 6f, 1f};
            sweepGradient = new SweepGradient(centerX, centerY, ringColors, positions);
            ringPaint.setShader(sweepGradient);
            whiteGradient = new LinearGradient(
                    squareRect.left, squareRect.top, squareRect.right, squareRect.top,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            whiteGradientPaint.setShader(whiteGradient);
            blackGradient = new LinearGradient(
                    squareRect.left, squareRect.top, squareRect.left, squareRect.bottom,
                    0x00000000, 0xFF000000, Shader.TileMode.CLAMP);
            blackGradientPaint.setShader(blackGradient);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (outerRadius <= 0f || sweepGradient == null) {
            return;
        }

        // SweepGradient 默认从右侧开始，把画布逆时针旋转 90°，让 0° 红色落在顶部。
        int saveCount = canvas.save();
        canvas.rotate(-90f, centerX, centerY);
        canvas.drawCircle(centerX, centerY, ringRadius, ringPaint);
        canvas.restoreToCount(saveCount);

        // S × V 方块：从纯色开始叠加白色横向渐变和黑色纵向渐变。
        hueSquarePaint.setColor(0xFF000000
                | ColorSchemeEngine.hsvToRgb(hue, 1f, 1f));
        canvas.drawRoundRect(squareRect, squareCorner, squareCorner, hueSquarePaint);
        canvas.drawRoundRect(squareRect, squareCorner, squareCorner, whiteGradientPaint);
        canvas.drawRoundRect(squareRect, squareCorner, squareCorner, blackGradientPaint);
        canvas.drawRoundRect(squareRect, squareCorner, squareCorner, squareBorderPaint);

        // 色相环上的圆点
        double hueRadians = Math.toRadians(hue);
        float hueMarkerX = centerX + ringRadius * (float) Math.sin(hueRadians);
        float hueMarkerY = centerY - ringRadius * (float) Math.cos(hueRadians);
        float hueMarkerRadius = Math.min(dp(10f), ringPaint.getStrokeWidth() / 2.6f);
        drawMarker(canvas, hueMarkerX, hueMarkerY, hueMarkerRadius);

        // S/V 方块里的圆点
        float svMarkerX = squareRect.left + squareRect.width() * saturation;
        float svMarkerY = squareRect.top + squareRect.height() * (1f - value);
        drawMarker(canvas, svMarkerX, svMarkerY, Math.min(dp(8f), squareRect.width() / 9f));
    }

    private void drawMarker(Canvas canvas, float x, float y, float radius) {
        canvas.drawCircle(x, y, radius + dp(2.4f), markerHaloPaint);
        canvas.drawCircle(x, y, radius, markerFillPaint);
        canvas.drawCircle(x, y, radius, markerOutlinePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (outerRadius <= 0f) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragMode = hitTest(event.getX(), event.getY());
                if (dragMode == DRAG_NONE) {
                    return false;
                }
                updateFromTouch(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragMode == DRAG_NONE) {
                    return false;
                }
                updateFromTouch(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragMode = DRAG_NONE;
                return true;
            default:
                return true;
        }
    }

    private int hitTest(float x, float y) {
        if (x >= squareRect.left && x <= squareRect.right
                && y >= squareRect.top && y <= squareRect.bottom) {
            return DRAG_SQUARE;
        }
        float distance = (float) Math.hypot(x - centerX, y - centerY);
        float slop = dp(12f);
        if (distance >= innerRadius - slop && distance <= outerRadius + slop) {
            return DRAG_HUE;
        }
        return DRAG_NONE;
    }

    private void updateFromTouch(float x, float y) {
        if (dragMode == DRAG_HUE) {
            double degrees = Math.toDegrees(Math.atan2(x - centerX, centerY - y));
            hue = normalizeHue((float) degrees);
        } else if (dragMode == DRAG_SQUARE) {
            saturation = clamp01((x - squareRect.left) / squareRect.width());
            value = clamp01(1f - (y - squareRect.top) / squareRect.height());
        }
        invalidate();
        if (listener != null) {
            listener.onHsvChanged(hue, saturation, value);
        }
    }

    private float dp(float value) {
        return value * density;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static float normalizeHue(float hue) {
        float result = hue % 360f;
        return result < 0f ? result + 360f : result;
    }
}
