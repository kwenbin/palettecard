package com.dsh.palettecard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewParent;
import android.widget.ImageView;

/**
 * 全屏查看贴图用的缩放图片：
 * - 双指捏合缩放（1x–4.5x），放大后可单指拖动；
 * - 双击在 1x 与 2.4x 之间切换；
 * - 长按回调给外层弹出“存入主色取色 / 保存到相册”；
 * - 1x 未放大时横向手势留给父级 ViewPager2 翻页。
 */
public class ZoomImageView extends ImageView {

    public interface OnLongPressListener {
        void onLongPress();
    }

    private static final float MAX_SCALE = 4.5f;
    private static final float DOUBLE_TAP_SCALE = 2.4f;

    private final Matrix matrix = new Matrix();
    private final Matrix baseMatrix = new Matrix();
    private final RectF drawableRect = new RectF();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    private float scale = 1f;
    private boolean hasBitmap;
    private OnLongPressListener longPressListener;

    public ZoomImageView(Context context) {
        this(context, null);
    }

    public ZoomImageView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ZoomImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        scaleDetector.setQuickScaleEnabled(false);
        gestureDetector = new GestureDetector(context, new GestureListener());
        gestureDetector.setIsLongpressEnabled(true);
        setClickable(true);
        setFocusable(true);
    }

    public void setOnLongPressListener(OnLongPressListener listener) {
        longPressListener = listener;
    }

    /** 设置要显示的位图并复位到适应屏幕的 1x 状态。 */
    public void setBitmapAndReset(Bitmap bitmap) {
        hasBitmap = bitmap != null;
        setImageBitmap(bitmap);
        resetToBase();
    }

    public boolean isZoomed() {
        return scale > 1.02f;
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        resetToBase();
    }

    private void computeBaseMatrix() {
        baseMatrix.reset();
        Drawable drawable = getDrawable();
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (drawable == null || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        float drawableWidth = drawable.getIntrinsicWidth();
        float drawableHeight = drawable.getIntrinsicHeight();
        if (drawableWidth <= 0f || drawableHeight <= 0f) {
            return;
        }
        float fit = Math.min(viewWidth / drawableWidth, viewHeight / drawableHeight);
        float dx = (viewWidth - drawableWidth * fit) / 2f;
        float dy = (viewHeight - drawableHeight * fit) / 2f;
        baseMatrix.postScale(fit, fit);
        baseMatrix.postTranslate(dx, dy);
    }

    private void resetToBase() {
        computeBaseMatrix();
        matrix.set(baseMatrix);
        scale = 1f;
        setImageMatrix(matrix);
    }

    private void fixBounds() {
        Drawable drawable = getDrawable();
        if (drawable == null) {
            return;
        }
        drawableRect.set(0f, 0f, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        matrix.mapRect(drawableRect);
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        float dx = 0f;
        float dy = 0f;
        if (drawableRect.width() <= viewWidth) {
            dx = viewWidth / 2f - drawableRect.centerX();
        } else if (drawableRect.left > 0f) {
            dx = -drawableRect.left;
        } else if (drawableRect.right < viewWidth) {
            dx = viewWidth - drawableRect.right;
        }
        if (drawableRect.height() <= viewHeight) {
            dy = viewHeight / 2f - drawableRect.centerY();
        } else if (drawableRect.top > 0f) {
            dy = -drawableRect.top;
        } else if (drawableRect.bottom < viewHeight) {
            dy = viewHeight - drawableRect.bottom;
        }
        if (dx != 0f || dy != 0f) {
            matrix.postTranslate(dx, dy);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!hasBitmap) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        ViewParent parent = getParent();
        if (action == MotionEvent.ACTION_DOWN && parent != null) {
            parent.requestDisallowInterceptTouchEvent(isZoomed());
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (parent != null && (scaleDetector.isInProgress() || event.getPointerCount() > 1 || isZoomed())) {
            parent.requestDisallowInterceptTouchEvent(true);
        }
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(ScaleGestureDetector detector) {
            return hasBitmap;
        }

        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            if (!hasBitmap) {
                return false;
            }
            float newScale = clamp(scale * detector.getScaleFactor(), 1f, MAX_SCALE);
            float factor = newScale / scale;
            if (Math.abs(factor - 1f) < 0.0001f) {
                return true;
            }
            matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
            scale = newScale;
            if (scale <= 1.001f) {
                matrix.set(baseMatrix);
                scale = 1f;
            } else {
                fixBounds();
            }
            setImageMatrix(matrix);
            return true;
        }
    }

    private final class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(MotionEvent event) {
            return true;
        }

        @Override
        public void onLongPress(MotionEvent event) {
            if (longPressListener != null) {
                longPressListener.onLongPress();
            }
        }

        @Override
        public boolean onScroll(MotionEvent firstEvent, MotionEvent currentEvent,
                float distanceX, float distanceY) {
            if (!isZoomed()) {
                return false;
            }
            matrix.postTranslate(-distanceX, -distanceY);
            fixBounds();
            setImageMatrix(matrix);
            return true;
        }

        @Override
        public boolean onDoubleTap(MotionEvent event) {
            if (!hasBitmap) {
                return false;
            }
            if (scale > 1.01f) {
                matrix.set(baseMatrix);
                scale = 1f;
                setImageMatrix(matrix);
                return true;
            }
            matrix.postScale(DOUBLE_TAP_SCALE, DOUBLE_TAP_SCALE, event.getX(), event.getY());
            scale = DOUBLE_TAP_SCALE;
            fixBounds();
            setImageMatrix(matrix);
            return true;
        }

        @Override
        public boolean onSingleTapConfirmed(MotionEvent event) {
            return performClick();
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
