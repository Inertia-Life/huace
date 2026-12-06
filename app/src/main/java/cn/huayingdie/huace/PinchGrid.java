package cn.huayingdie.huace;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.GridView;

import java.util.HashSet;
import java.util.Set;

class PinchGrid extends GridView {
    interface ResizeListener { void resizeBy(int step, int position); }
    interface RangeSelector {
        boolean enabled();
        boolean isSelected(int position);
        boolean setSelected(int position, boolean selected);
        void changed();
    }

    private final ScaleGestureDetector scale;
    private ResizeListener resizeListener;
    private RangeSelector rangeSelector;
    private boolean pinching;
    private float accumulated;
    private final int touchSlop, edgeSize, maxScroll;
    private final Set<Integer> changedInDrag = new HashSet<>();
    private int anchor = INVALID_POSITION, rangeEnd;
    private float downX, downY, pointerX, pointerY;
    private boolean armed, scrolling, dragging;
    private boolean armedSelect, selectingInDrag;
    private final Runnable scrollOnEdge = this::scrollRange;

    PinchGrid(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        float density = context.getResources().getDisplayMetrics().density;
        edgeSize = Math.round(52 * density);
        maxScroll = Math.max(1, Math.round(14 * density));
        scale = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                accumulated = 1;
                return resizeListener != null;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                accumulated *= detector.getScaleFactor();
                int step = accumulated >= 1.16f ? -1 : accumulated <= .86f ? 1 : 0;
                if (step != 0) {
                    int position = pointToPosition((int) detector.getFocusX(), (int) detector.getFocusY());
                    resizeListener.resizeBy(step, position == INVALID_POSITION ? getFirstVisiblePosition() : position);
                    accumulated = 1;
                }
                return true;
            }
        });
        scale.setQuickScaleEnabled(false);
    }

    void setResizeListener(ResizeListener listener) { resizeListener = listener; }

    void setRangeSelector(RangeSelector selector) { rangeSelector = selector; }

    void armRangeSelection(int position) {
        anchor = position;
        armedSelect = !rangeSelector.isSelected(position);
        armed = true;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            finishRange();
            pinching = false;
            scrolling = false;
            downX = event.getX();
            downY = event.getY();
            anchor = pointToPosition((int) downX, (int) downY);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
            pinching = true;
            if (!dragging) cancelGridTouch(event);
            finishRange();
        }
        scale.onTouchEvent(event);
        if (pinching) return true;
        if (action == MotionEvent.ACTION_MOVE && rangeSelector != null && rangeSelector.enabled()) {
            pointerX = event.getX();
            pointerY = event.getY();
            float dx = Math.abs(pointerX - downX);
            float dy = Math.abs(pointerY - downY);
            if (!dragging && anchor != INVALID_POSITION && !scrolling) {
                if ((armed && Math.max(dx, dy) >= touchSlop) || (dx >= touchSlop && dx > dy * 1.12f)) {
                    cancelGridTouch(event);
                    dragging = true;
                    rangeEnd = anchor;
                    selectingInDrag = armed ? armedSelect : !rangeSelector.isSelected(anchor);
                    if (rangeSelector.setSelected(anchor, selectingInDrag)) {
                        changedInDrag.add(anchor);
                        rangeSelector.changed();
                    }
                } else if (dy >= touchSlop && !armed) {
                    scrolling = true;
                }
            }
            if (dragging) {
                updateRange(positionNear(pointerX, pointerY));
                removeCallbacks(scrollOnEdge);
                if (edgeStep() != 0) postOnAnimation(scrollOnEdge);
                return true;
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean handled = dragging;
            if (dragging && action == MotionEvent.ACTION_UP) updateRange(positionNear(event.getX(), event.getY()));
            finishRange();
            if (handled) return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private void cancelGridTouch(MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
    }

    private void finishRange() {
        dragging = false;
        armed = false;
        changedInDrag.clear();
        removeCallbacks(scrollOnEdge);
    }

    @Override protected void onDetachedFromWindow() {
        finishRange();
        super.onDetachedFromWindow();
    }

    private void updateRange(int position) {
        if (position == INVALID_POSITION || position == rangeEnd) return;
        int oldStart = Math.min(anchor, rangeEnd), oldEnd = Math.max(anchor, rangeEnd);
        int newStart = Math.min(anchor, position), newEnd = Math.max(anchor, position);
        restoreRange(oldStart, newStart);
        restoreRange(newEnd + 1, oldEnd + 1);
        changeRange(newStart, oldStart);
        changeRange(oldEnd + 1, newEnd + 1);
        rangeEnd = position;
        rangeSelector.changed();
    }

    private void restoreRange(int start, int end) {
        for (int i = start; i < end; i++) {
            if (changedInDrag.remove(i)) rangeSelector.setSelected(i, !selectingInDrag);
        }
    }

    private void changeRange(int start, int end) {
        for (int i = start; i < end; i++) {
            if (rangeSelector.setSelected(i, selectingInDrag)) changedInDrag.add(i);
        }
    }

    private int positionNear(float x, float y) {
        int position = pointToPosition((int) x, (int) y);
        if (position != INVALID_POSITION) return position;
        // Gaps and an incomplete last row still select the nearest visible item.
        float best = Float.MAX_VALUE;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            float dx = Math.max(0, Math.max(child.getLeft() - x, x - child.getRight()));
            float dy = Math.max(0, Math.max(child.getTop() - y, y - child.getBottom()));
            float distance = dx * dx + dy * dy;
            if (distance < best) {
                best = distance;
                position = getFirstVisiblePosition() + i;
            }
        }
        return position;
    }

    private int edgeStep() {
        float proportion = 0;
        if (pointerY < edgeSize && pointerY < downY - touchSlop) proportion = (pointerY - edgeSize) / edgeSize;
        else if (pointerY > getHeight() - edgeSize && pointerY > downY + touchSlop) {
            proportion = (pointerY - getHeight() + edgeSize) / edgeSize;
        }
        return Math.round(maxScroll * Math.max(-1, Math.min(1, proportion)));
    }

    private void scrollRange() {
        if (!dragging || rangeSelector == null || !rangeSelector.enabled()) return;
        int step = edgeStep();
        if (step == 0 || !canScrollVertically(step)) return;
        scrollListBy(step);
        updateRange(positionNear(pointerX, Math.max(0, Math.min(getHeight() - 1, pointerY))));
        postOnAnimation(scrollOnEdge);
    }
}
