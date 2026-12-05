package cn.huayingdie.huace;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.GridView;

class PinchGrid extends GridView {
    interface ResizeListener { void resizeBy(int step, int position); }

    private final ScaleGestureDetector scale;
    private ResizeListener resizeListener;
    private boolean pinching;
    private float accumulated;

    PinchGrid(Context context) {
        super(context);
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

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) pinching = false;
        if (action == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
            pinching = true;
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        }
        scale.onTouchEvent(event);
        return pinching || super.dispatchTouchEvent(event);
    }
}
