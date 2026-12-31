package com.dsh.palettecard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * 取色页里的图片：
 * - 单指拖动平移，双指捏合缩放（1x 到 6x，不裁切原图）
 * - 长按进入取色，拖动时显示不遮挡手指的放大镜
 * - 取色的是当前显示图片里的精确像素；图片缩放到较大倍率时也保持一致映射
 * - 取色期间图片不移动
 * - 1x 未放大时左右滑动可切换上一张 / 下一张图片
 */
@SuppressLint("ClickableViewAccessibility")
public class EyedropperImageView extends View {

    public interface OnColorPickedListener {
        void onColorPicked(int color);
    }

    public interface OnImageTapListener {
        void onImageTap();
    }

    public interface OnGestureLockListener {
        /** 图片缩放、平移或取色时，父级 ViewPager2 不应接管横向手势。 */
        void onGestureLockChanged(boolean locked);
    }

    private static final float MAX_ZOOM = 6f;
    private static final float MAGNIFIER_ZOOM = 3f;

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint magnifierBitmapPaint =
            new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticleDarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticleLightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path magnifierClipPath = new Path();
    private final RectF imageRect = new RectF();
    private final RectF magnifierRect = new RectF();
    private final RectF magnifierInnerRect = new RectF();

    private Bitmap bitmap;
    private float fitScale = 1f;
    private float zoom = 1f;
    private float translateX;
    private float translateY;
    private float displayLeft;
    private float displayTop;
    private float displayScale = 1f;
    private int viewWidth;
    private int viewHeight;

    private float magnifierWidth;
    private float magnifierHeight;
    private float magnifierCorner;
    private final float imageCorner;
    private final float magnifierGap;
    private final float magnifierMargin;
    private final int placeholderColor;
    private final float density;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private OnColorPickedListener colorPickedListener;
    private OnImageTapListener imageTapListener;
    private OnGestureLockListener gestureLockListener;

    private boolean pickingActive;
    private boolean ignoringUntilUp;
    private boolean scaling;
    private boolean sampleValid;
    private int activePointerId = -1;
    private int lastPointerCount;
    private float lastTouchX;
    private float lastTouchY;
    private float pickingTouchX;
    private float pickingTouchY;
    private float sampleBitmapX;
    private float sampleBitmapY;
    private boolean gestureLocked;

    public EyedropperImageView(Context context) {
        this(context, null);
    }

    public EyedropperImageView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public EyedropperImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        placeholderColor = getResources().getColor(R.color.placeholder, context.getTheme());
        imageCorner = dp(20);
        magnifierCorner = dp(18);
        magnifierGap = dp(30);
        magnifierMargin = dp(10);

        reticleDarkPaint.setStyle(Paint.Style.STROKE);
        reticleDarkPaint.setColor(0x99000000);
        reticleDarkPaint.setStrokeWidth(dp(3f));
        reticleLightPaint.setStyle(Paint.Style.STROKE);
        reticleLightPaint.setColor(0xFFFFFFFF);
        reticleLightPaint.setStrokeWidth(dp(1.4f));

        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        scaleDetector.setQuickScaleEnabled(false);
        gestureDetector = new GestureDetector(context, new GestureListener());
        gestureDetector.setIsLongpressEnabled(true);
        setClickable(true);
        setFocusable(true);
    }

    public void setBitmap(Bitmap bitmap) {
        this.bitmap = bitmap;
        resetTransform();
    }

    public void setOnColorPickedListener(OnColorPickedListener listener) {
        colorPickedListener = listener;
    }

    public void setOnImageTapListener(OnImageTapListener listener) {
        imageTapListener = listener;
    }

    public void setOnGestureLockListener(OnGestureLockListener listener) {
        gestureLockListener = listener;
        gestureLocked = shouldLockPager();
    }

    public void resetTransform() {
        zoom = 1f;
        translateX = 0f;
        translateY = 0f;
        pickingActive = false;
        ignoringUntilUp = false;
        sampleValid = false;
        activePointerId = -1;
        scaling = false;
        lastPointerCount = 0;
        updateFitScale();
        invalidate();
        notifyGestureLock();
    }

    /** 离开取色页或切换图片时结束进行中的取色，保留缩放与平移状态。 */
    public void cancelInteraction() {
        pickingActive = false;
        ignoringUntilUp = false;
        scaling = false;
        sampleValid = false;
        activePointerId = -1;
        lastPointerCount = 0;
        invalidate();
        notifyGestureLock();
    }

    private boolean shouldLockPager() {
        return pickingActive || zoom > 1.001f || scaling || lastPointerCount > 1;
    }

    private void notifyGestureLock() {
        boolean locked = shouldLockPager();
        if (locked == gestureLocked) {
            return;
        }
        gestureLocked = locked;
        if (gestureLockListener != null) {
            gestureLockListener.onGestureLockChanged(locked);
        }
    }

    private void updateFitScale() {
        if (bitmap == null || viewWidth <= 0 || viewHeight <= 0) {
            fitScale = 1f;
            return;
        }
        fitScale = Math.min(
                viewWidth / (float) bitmap.getWidth(),
                viewHeight / (float) bitmap.getHeight());
    }

    private void updateDisplayGeometry() {
        if (bitmap == null) {
            displayScale = 1f;
            displayLeft = 0f;
            displayTop = 0f;
            return;
        }
        updateFitScale();
        displayScale = fitScale * zoom;
        float displayedWidth = bitmap.getWidth() * displayScale;
        float displayedHeight = bitmap.getHeight() * displayScale;
        displayLeft = (viewWidth - displayedWidth) / 2f + translateX;
        displayTop = (viewHeight - displayedHeight) / 2f + translateY;
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        viewWidth = width;
        viewHeight = height;
        float maxWidth = Math.max(0f, width - magnifierMargin * 2f);
        float maxHeight = Math.max(0f, height - magnifierMargin * 2f);
        magnifierWidth = Math.min(dp(136), maxWidth);
        magnifierHeight = Math.min(dp(96), maxHeight);
        resetTransform();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }

        clipPath.reset();
        clipPath.addRoundRect(
                0f, 0f, viewWidth, viewHeight, imageCorner, imageCorner, Path.Direction.CW);
        int saveCount = canvas.save();
        canvas.clipPath(clipPath);
        canvas.drawColor(placeholderColor);

        if (bitmap != null) {
            updateDisplayGeometry();
            float displayedWidth = bitmap.getWidth() * displayScale;
            float displayedHeight = bitmap.getHeight() * displayScale;
            imageRect.set(
                    displayLeft,
                    displayTop,
                    displayLeft + displayedWidth,
                    displayTop + displayedHeight);
            canvas.drawBitmap(bitmap, null, imageRect, bitmapPaint);

            if (pickingActive && sampleValid && magnifierWidth > 0f && magnifierHeight > 0f) {
                drawMagnifier(canvas);
            }
        }
        canvas.restoreToCount(saveCount);
    }

    private void drawMagnifier(Canvas canvas) {
        float topAbove = pickingTouchY - magnifierHeight - magnifierGap;
        float topBelow = pickingTouchY + magnifierGap;
        float top;
        if (topAbove >= magnifierMargin) {
            top = topAbove;
        } else if (topBelow + magnifierHeight <= viewHeight - magnifierMargin) {
            top = topBelow;
        } else {
            top = clamp(
                    pickingTouchY - magnifierHeight / 2f,
                    magnifierMargin,
                    viewHeight - magnifierMargin - magnifierHeight);
        }
        float left = clamp(
                pickingTouchX - magnifierWidth / 2f,
                magnifierMargin,
                viewWidth - magnifierMargin - magnifierWidth);
        magnifierRect.set(left, top, left + magnifierWidth, top + magnifierHeight);

        magnifierClipPath.reset();
        magnifierClipPath.addRoundRect(
                magnifierRect, magnifierCorner, magnifierCorner, Path.Direction.CW);
        int saveCount = canvas.save();
        canvas.clipPath(magnifierClipPath);
        canvas.drawColor(placeholderColor);

        float magnifiedScale = displayScale * MAGNIFIER_ZOOM;
        float centerX = magnifierRect.centerX();
        float centerY = magnifierRect.centerY();
        canvas.save();
        canvas.translate(
                centerX - sampleBitmapX * magnifiedScale,
                centerY - sampleBitmapY * magnifiedScale);
        canvas.scale(magnifiedScale, magnifiedScale);
        canvas.drawBitmap(bitmap, 0f, 0f, magnifierBitmapPaint);
        canvas.restore();

        // 放大镜中心点：取色位置始终对应这里的圆环中心。
        canvas.drawCircle(centerX, centerY, dp(7f), reticleDarkPaint);
        canvas.drawCircle(centerX, centerY, dp(7f), reticleLightPaint);
        fillPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(centerX, centerY, dp(2.2f), fillPaint);

        canvas.restoreToCount(saveCount);

        // 白色描边 + 外侧细阴影线，方便在深浅图片上都看清放大镜。
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(0x66000000);
        strokePaint.setStrokeWidth(dp(1f));
        canvas.drawRoundRect(
                magnifierRect, magnifierCorner, magnifierCorner, strokePaint);
        magnifierInnerRect.set(magnifierRect);
        magnifierInnerRect.inset(dp(1f), dp(1f));
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(dp(2f));
        canvas.drawRoundRect(
                magnifierInnerRect,
                Math.max(0f, magnifierCorner - dp(1f)),
                Math.max(0f, magnifierCorner - dp(1f)),
                strokePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null) {
            return false;
        }
        int action = event.getActionMasked();

        if (ignoringUntilUp) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                ignoringUntilUp = false;
                notifyGestureLock();
            }
            return true;
        }

        if (pickingActive) {
            if (action == MotionEvent.ACTION_MOVE) {
                int pointerIndex = event.findPointerIndex(activePointerId);
                if (pointerIndex < 0 && event.getPointerCount() > 0) {
                    pointerIndex = 0;
                }
                if (pointerIndex >= 0) {
                    updatePickedSample(
                            event.getX(pointerIndex), event.getY(pointerIndex));
                }
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                endPicking();
                ignoringUntilUp = true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                endPicking();
            }
            notifyGestureLock();
            return true;
        }

        if (action == MotionEvent.ACTION_DOWN) {
            activePointerId = event.getPointerId(0);
            lastTouchX = event.getX();
            lastTouchY = event.getY();
            if (zoom > 1.001f || pickingActive) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        } else if (event.getPointerCount() == 1) {
            lastTouchX = event.getX();
            lastTouchY = event.getY();
        }
        lastPointerCount = event.getPointerCount();
        if (lastPointerCount > 1) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }

        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            activePointerId = -1;
            lastPointerCount = 0;
        }
        notifyGestureLock();
        return true;
    }

    private void startPicking() {
        if (bitmap == null || pickingActive || ignoringUntilUp || scaling
                || scaleDetector.isInProgress() || lastPointerCount > 1) {
            return;
        }
        if (!isInsideDisplayedImage(lastTouchX, lastTouchY)) {
            return;
        }
        pickingActive = true;
        sampleValid = false;
        pickingTouchX = lastTouchX;
        pickingTouchY = lastTouchY;
        getParent().requestDisallowInterceptTouchEvent(true);
        notifyGestureLock();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        updatePickedSample(lastTouchX, lastTouchY);
    }

    private void endPicking() {
        pickingActive = false;
        sampleValid = false;
        invalidate();
        notifyGestureLock();
    }

    private void updatePickedSample(float touchX, float touchY) {
        pickingTouchX = touchX;
        pickingTouchY = touchY;
        updateDisplayGeometry();
        if (bitmap == null || displayScale <= 0f
                || !isInsideDisplayedImage(touchX, touchY)) {
            sampleValid = false;
            invalidate();
            return;
        }
        int pixelX = clamp((int) Math.floor((touchX - displayLeft) / displayScale),
                0, bitmap.getWidth() - 1);
        int pixelY = clamp((int) Math.floor((touchY - displayTop) / displayScale),
                0, bitmap.getHeight() - 1);
        sampleBitmapX = pixelX + 0.5f;
        sampleBitmapY = pixelY + 0.5f;
        sampleValid = true;
        int argb = bitmap.getPixel(pixelX, pixelY);
        int color = compositeOver(placeholderColor, argb);
        if (colorPickedListener != null) {
            colorPickedListener.onColorPicked(color);
        }
        invalidate();
    }

    private boolean isInsideDisplayedImage(float x, float y) {
        if (bitmap == null || displayScale <= 0f) {
            return false;
        }
        updateDisplayGeometry();
        float displayedWidth = bitmap.getWidth() * displayScale;
        float displayedHeight = bitmap.getHeight() * displayScale;
        return x >= displayLeft
                && x <= displayLeft + displayedWidth
                && y >= displayTop
                && y <= displayTop + displayedHeight;
    }

    private void clampTranslation() {
        if (bitmap == null) {
            return;
        }
        float scale = fitScale * zoom;
        float maxX = Math.max(0f, (bitmap.getWidth() * scale - viewWidth) / 2f);
        float maxY = Math.max(0f, (bitmap.getHeight() * scale - viewHeight) / 2f);
        translateX = clamp(translateX, -maxX, maxX);
        translateY = clamp(translateY, -maxY, maxY);
    }

    private int compositeOver(int background, int foreground) {
        int alpha = (foreground >>> 24) & 0xFF;
        if (alpha == 255) {
            return foreground & 0xFFFFFF;
        }
        if (alpha == 0) {
            return background & 0xFFFFFF;
        }
        float ratio = alpha / 255f;
        int r = Math.round(((foreground >> 16) & 0xFF) * ratio
                + ((background >> 16) & 0xFF) * (1f - ratio));
        int g = Math.round(((foreground >> 8) & 0xFF) * ratio
                + ((background >> 8) & 0xFF) * (1f - ratio));
        int b = Math.round((foreground & 0xFF) * ratio
                + (background & 0xFF) * (1f - ratio));
        return (r << 16) | (g << 8) | b;
    }

    private void panBy(float distanceX, float distanceY) {
        translateX -= distanceX;
        translateY -= distanceY;
        clampTranslation();
        invalidate();
    }

    private float dp(float value) {
        return value * density;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public boolean performClick() {
        super.performClick();
        if (imageTapListener != null) {
            imageTapListener.onImageTap();
        }
        return true;
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent event) {
            return true;
        }

        @Override
        public boolean onScroll(
                MotionEvent firstEvent, MotionEvent currentEvent,
                float distanceX, float distanceY) {
            if (pickingActive || scaling || scaleDetector.isInProgress()
                    || currentEvent.getPointerCount() > 1) {
                return false;
            }
            if (zoom <= 1.001f) {
                // 1x 时横向手势留给父级 ViewPager2 滑动整张取色卡片。
                return true;
            }
            panBy(distanceX, distanceY);
            return true;
        }

        @Override
        public void onLongPress(MotionEvent event) {
            startPicking();
        }

        @Override
        public boolean onSingleTapUp(MotionEvent event) {
            return performClick();
        }
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(ScaleGestureDetector detector) {
            if (bitmap == null || pickingActive) {
                return false;
            }
            scaling = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            notifyGestureLock();
            return true;
        }

        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            if (bitmap == null || pickingActive) {
                return false;
            }
            updateDisplayGeometry();
            float oldScale = fitScale * zoom;
            if (oldScale <= 0f) {
                return false;
            }
            float focusX = detector.getFocusX();
            float focusY = detector.getFocusY();
            float bitmapX = (focusX - displayLeft) / oldScale;
            float bitmapY = (focusY - displayTop) / oldScale;
            float newZoom = clamp(zoom * detector.getScaleFactor(), 1f, MAX_ZOOM);
            zoom = newZoom;
            float newScale = fitScale * zoom;
            float newWidth = bitmap.getWidth() * newScale;
            float newHeight = bitmap.getHeight() * newScale;
            translateX = focusX - bitmapX * newScale + newWidth / 2f - viewWidth / 2f;
            translateY = focusY - bitmapY * newScale + newHeight / 2f - viewHeight / 2f;
            clampTranslation();
            invalidate();
            return true;
        }

        @Override
        public void onScaleEnd(ScaleGestureDetector detector) {
            scaling = false;
            notifyGestureLock();
        }
    }
}
