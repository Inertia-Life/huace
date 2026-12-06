package cn.huayingdie.huace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ReviewGrid extends PinchGrid {
    private final List<Gallery.Media> files;
    private final Adapter cells = new Adapter();
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private final GradientDrawable selection = new GradientDrawable();
    private int columns, current;
    private boolean closed;
    private boolean selecting;
    private Set<Uri> selected = Set.of();

    ReviewGrid(Context context, List<Gallery.Media> files, int columns) {
        super(context);
        this.files = files;
        selection.setColor(Color.TRANSPARENT);
        selection.setStroke(dp(2), 0xffd7e9b7);
        setHorizontalSpacing(dp(3));
        setStretchMode(STRETCH_COLUMN_WIDTH);
        setColumns(columns);
        setAdapter(cells);
        setOnScrollListener(new OnScrollListener() {
            @Override public void onScroll(AbsListView view, int first, int visible, int total) { }

            @Override public void onScrollStateChanged(AbsListView view, int state) {
                if (state != SCROLL_STATE_IDLE || ReviewGrid.this.columns != 1 || getChildCount() == 0) return;
                View first = getChildAt(0);
                int position = getFirstVisiblePosition();
                if (first.getTop() >= 0) return;
                if (-first.getTop() > first.getHeight() / 2 && position + 1 < files.size()) position++;
                setSelection(position);
            }
        });
    }

    int columns() { return columns; }

    int maxColumns() {
        int width = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels - dp(32);
        return Math.max(1, (width + dp(3)) / dp(29));
    }

    void setColumns(int count) {
        columns = Math.max(1, Math.min(maxColumns(), count));
        setNumColumns(columns);
        setVerticalSpacing(columns == 1 ? 0 : dp(3));
    }

    void refresh(int current, int anchor) {
        this.current = current;
        cells.notifyDataSetChanged();
        if (!files.isEmpty()) setSelection(Math.min(anchor, files.size() - 1));
    }

    void clearThumbnails() { cache.evictAll(); }

    void updateSelection(boolean selecting, Set<Uri> selected) {
        this.selecting = selecting;
        this.selected = selected;
        for (int i = 0; i < getChildCount(); i++) {
            if (getChildAt(i) instanceof Cell cell) cell.showSelection();
        }
    }

    void close() {
        closed = true;
        thumbnails.shutdownNow();
        cache.evictAll();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width > 0 && height > 0 && (width != oldWidth || height != oldHeight)) post(() -> {
            if (closed || getVisibility() != VISIBLE) return;
            if (columns > maxColumns()) setColumns(maxColumns());
            cells.notifyDataSetChanged();
        });
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return files.size(); }
        @Override public Gallery.Media getItem(int position) { return files.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View view, ViewGroup parent) {
            Cell cell = view instanceof Cell reused ? reused : new Cell();
            boolean full = columns == 1;
            int width = Math.max(dp(22), (getWidth() - (columns - 1) * dp(3)) / columns);
            int height = full ? Math.max(width, getHeight()) : width;
            cell.setLayoutParams(new AbsListView.LayoutParams(-1, height));
            cell.bind(getItem(position), full ? Math.max(width, height) : width, full, position == current);
            return cell;
        }
    }

    private final class Cell extends FrameLayout {
        private final ImageView picture;
        private final TextView badge;
        private final TextView check;
        private CancellationSignal request;
        private String shownKey;
        private Gallery.Media file;

        Cell() {
            super(ReviewGrid.this.getContext());
            setBackgroundColor(0xff1b3028);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            picture = new ImageView(getContext());
            addView(picture, new FrameLayout.LayoutParams(-1, -1));
            badge = new TextView(getContext());
            badge.setText("▶");
            badge.setTextColor(0xfff0f1df);
            badge.setBackgroundColor(0xb3101f1a);
            badge.setGravity(Gravity.CENTER);
            badge.setTextSize(11);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(badge, new FrameLayout.LayoutParams(dp(24), dp(20), Gravity.BOTTOM | Gravity.END));
            check = new TextView(getContext());
            check.setTextSize(15);
            check.setGravity(Gravity.CENTER);
            check.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(check, new FrameLayout.LayoutParams(dp(25), dp(25), Gravity.TOP | Gravity.END));
        }

        void bind(Gallery.Media file, int size, boolean full, boolean selected) {
            this.file = file;
            showSelection();
            setForeground(selected ? selection.getConstantState().newDrawable() : null);
            picture.setScaleType(full ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            badge.setVisibility(file.video() ? VISIBLE : GONE);
            int pixels = Math.min(1800, size);
            String key = file.uri() + "/" + pixels + "/" + full;
            if (key.equals(shownKey) && picture.getDrawable() != null) return;
            if (request != null) request.cancel();
            shownKey = key;
            Bitmap cached = cache.get(key);
            picture.setImageBitmap(cached);
            if (cached != null || closed) return;
            CancellationSignal signal = new CancellationSignal();
            request = signal;
            thumbnails.execute(() -> {
                Bitmap bitmap = decode(file, pixels, full, signal);
                if (bitmap == null || signal.isCanceled()) return;
                cache.put(key, bitmap);
                ReviewGrid.this.post(() -> { if (!closed && request == signal) picture.setImageBitmap(bitmap); });
            });
        }

        void showSelection() {
            if (file == null) return;
            boolean active = selected.contains(file.uri());
            check.setVisibility(selecting ? VISIBLE : GONE);
            check.setText(active ? "✓" : "○");
            check.setTextColor(active ? 0xff10231e : 0xfff0f1df);
            check.setBackgroundColor(active ? 0xffd7e9b7 : 0xc7101f1a);
            setContentDescription(file.name() + (selecting ? (active ? "，已选" : "，未选") : ""));
        }
    }

    private Bitmap decode(Gallery.Media file, int pixels, boolean full, CancellationSignal signal) {
        try {
            signal.throwIfCanceled();
            if (full && !file.video()) {
                Bitmap original = decodeFullImage(file, pixels);
                if (original != null) return original;
                signal.throwIfCanceled();
            }
            return getContext().getContentResolver().loadThumbnail(file.uri(), new Size(pixels, pixels), signal);
        } catch (Exception unavailable) {
            return null;
        }
    }

    private Bitmap decodeFullImage(Gallery.Media file, int pixels) {
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(getContext().getContentResolver(), file.uri());
            return ImageDecoder.decodeBitmap(source, (decoder, info, input) -> {
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                double ratio = Math.min(1, (double) pixels / Math.max(width, height));
                decoder.setTargetSize(Math.max(1, (int) (width * ratio)), Math.max(1, (int) (height * ratio)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        } catch (Exception unavailable) {
            return null;
        }
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
