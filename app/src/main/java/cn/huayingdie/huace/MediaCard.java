package cn.huayingdie.huace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

final class MediaCard extends View {
    static final int UP = 0, RIGHT = 1, DOWN = 2, LEFT = 3, NONE = -1;

    interface Listener {
        void highlight(int direction);
        void swipe(int direction);
        void zoomChanged(boolean zoomed);
        default void openGrid() { }
    }

    private final Listener listener;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF destination = new RectF();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;
    private Bitmap bitmap;
    private int swipeDistanceDp;
    private boolean enabled, touching, panning, multiple;
    private boolean pinchFromFit, openGridOnRelease;
    private float pinchScale;
    private float downX, downY, lastX, lastY, dragX, dragY, offsetX, offsetY, zoom = 1;

    MediaCard(Context context, int swipeDistanceDp, Listener listener) {
        super(context);
        this.listener = listener;
        this.swipeDistanceDp = swipeDistanceDp;
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                pinchFromFit = zoom <= 1;
                pinchScale = 1;
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float factor = detector.getScaleFactor();
                pinchScale *= factor;
                changeZoom(zoom * factor, detector.getFocusX(), detector.getFocusY());
                openGridOnRelease = pinchFromFit && pinchScale < .76f && zoom <= 1;
                return true;
            }
        });
        scaleDetector.setQuickScaleEnabled(false);
        tapDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }

            @Override public boolean onDoubleTap(MotionEvent event) {
                changeZoom(zoom > 1 ? 1 : 2.8f, event.getX(), event.getY());
                panning = true;
                return true;
            }
        });
    }

    void setSwipeDistanceDp(int distanceDp) { swipeDistanceDp = distanceDp; }

    void setMedia(Bitmap bitmap, boolean enabled) {
        this.bitmap = bitmap;
        this.enabled = enabled;
        zoom = 1;
        offsetX = offsetY = 0;
        clearDrag();
        listener.zoomChanged(false);
        invalidate();
    }

    void enableSwipes(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) clearDrag();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        float factor = fit() * zoom;
        float width = bitmap.getWidth() * factor;
        float height = bitmap.getHeight() * factor;
        float x = (getWidth() - width) / 2 + offsetX + dragX * .32f;
        float y = (getHeight() - height) / 2 + offsetY + dragY * .32f;
        destination.set(x, y, x + width, y + height);
        canvas.drawBitmap(bitmap, null, destination, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!enabled) return false;
        int action = event.getActionMasked();
        float x = event.getX(), y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true;
            multiple = false;
            openGridOnRelease = false;
            panning = zoom > 1;
            downX = lastX = x;
            downY = lastY = y;
        }
        if (!touching) return false;
        if (event.getPointerCount() > 1) {
            multiple = true;
            dragX = dragY = 0;
            listener.highlight(NONE);
            invalidate();
        }
        if (bitmap != null) {
            scaleDetector.onTouchEvent(event);
            if (!multiple) tapDetector.onTouchEvent(event);
        }
        if (action == MotionEvent.ACTION_MOVE && !multiple) {
            if (panning) {
                offsetX += x - lastX;
                offsetY += y - lastY;
                constrain();
                lastX = x;
                lastY = y;
            } else {
                dragX = x - downX;
                dragY = y - downY;
                listener.highlight(direction(dragX, dragY, dragThreshold() * .52f));
            }
            invalidate();
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            int direction = action == MotionEvent.ACTION_UP && !multiple && !panning
                ? direction(x - downX, y - downY, dragThreshold()) : NONE;
            clearDrag();
            if (action == MotionEvent.ACTION_UP && multiple && openGridOnRelease) listener.openGrid();
            else if (direction != NONE) listener.swipe(direction);
            else if (action == MotionEvent.ACTION_UP && !multiple && !panning
                    && Math.hypot(x - downX, y - downY) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                performClick();
            }
        }
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }

    private float dragThreshold() {
        return Math.min(getWidth() * .25f, swipeDistanceDp * getResources().getDisplayMetrics().density);
    }

    static int direction(float dx, float dy, float threshold) {
        float horizontal = Math.abs(dx), vertical = Math.abs(dy);
        if (horizontal >= threshold && horizontal > vertical * 1.2f) return dx > 0 ? RIGHT : LEFT;
        if (vertical >= threshold && vertical > horizontal * 1.2f) return dy > 0 ? DOWN : UP;
        return NONE;
    }

    private void clearDrag() {
        touching = false;
        dragX = dragY = 0;
        listener.highlight(NONE);
        invalidate();
    }

    private float fit() {
        return Math.min((float) getWidth() / bitmap.getWidth(), (float) getHeight() / bitmap.getHeight());
    }

    private void changeZoom(float amount, float x, float y) {
        boolean wasZoomed = zoom > 1;
        float maxZoom = Math.max(5, Math.min(14, getWidth() / (bitmap.getWidth() * fit())));
        float next = Math.max(1, Math.min(maxZoom, amount));
        float delta = next / zoom;
        offsetX = (offsetX + getWidth() / 2f - x) * delta - getWidth() / 2f + x;
        offsetY = (offsetY + getHeight() / 2f - y) * delta - getHeight() / 2f + y;
        zoom = next;
        constrain();
        if (wasZoomed != (zoom > 1)) listener.zoomChanged(zoom > 1);
        invalidate();
    }

    private void constrain() {
        float maxX = Math.max(0, (bitmap.getWidth() * fit() * zoom - getWidth()) / 2);
        float maxY = Math.max(0, (bitmap.getHeight() * fit() * zoom - getHeight()) / 2);
        offsetX = Math.max(-maxX, Math.min(maxX, offsetX));
        offsetY = Math.max(-maxY, Math.min(maxY, offsetY));
    }
}
