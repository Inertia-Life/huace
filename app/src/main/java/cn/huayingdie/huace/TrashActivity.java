package cn.huayingdie.huace;

import android.Manifest.permission;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.VideoView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class TrashActivity extends Activity {
    private static final int BG = 0xff101f1a, TILE = 0xff1b3028, TEXT = 0xfff0f1df, MUTED = 0xffb2c4b5;
    private static final int ACCENT = 0xffd7e9b7;
    private static final int RESTORE_REQUEST = 20, PURGE_REQUEST = 21, PURGE_GROUP_SIZE = 250;
    private final ExecutorService operations = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private TrashStore store;
    private List<TrashStore.Entry> entries = List.of();
    private TrashGrid grid;
    private EntryAdapter adapter;
    private TextView status, fewer, more, back, select, delete;
    private boolean busy, selecting;
    private final Set<Uri> selected = new HashSet<>();
    private Uri pending;
    private List<Uri> purgeQueue = List.of(), pendingGroup = List.of(), pendingGrants = List.of();
    private int purgeTotal, purgeRemoved;
    private int columns;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new TrashStore(this);
        columns = state != null ? state.getInt("columns", 4) : getPreferences(MODE_PRIVATE).getInt("columns", 4);
        if (state != null && state.getString("entry") != null) {
            pending = Uri.parse(state.getString("entry"));
            busy = true;
        }
        if (state != null) {
            selecting = state.getBoolean("selecting");
            selected.addAll(savedUris(state, "selected"));
            pendingGroup = savedUris(state, "pendingGroup");
            pendingGrants = savedUris(state, "pendingGrants");
            purgeTotal = state.getInt("purgeTotal");
            purgeRemoved = state.getInt("purgeRemoved");
            busy |= !pendingGroup.isEmpty();
        }
        buildScreen();
        reload("", state == null ? 0 : state.getInt("first"));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("columns", columns);
        out.putInt("first", grid.getFirstVisiblePosition());
        if (pending != null) out.putString("entry", pending.toString());
        out.putBoolean("selecting", selecting);
        if (selected.size() <= PURGE_GROUP_SIZE) saveUris(out, "selected", selected);
        if (!pendingGroup.isEmpty()) {
            saveUris(out, "pendingGroup", pendingGroup);
            saveUris(out, "pendingGrants", pendingGrants);
            out.putInt("purgeTotal", purgeTotal);
            out.putInt("purgeRemoved", purgeRemoved);
        }
    }

    private static void saveUris(Bundle out, String key, Iterable<Uri> uris) {
        ArrayList<String> values = new ArrayList<>();
        for (Uri uri : uris) values.add(uri.toString());
        out.putStringArrayList(key, values);
    }

    private static List<Uri> savedUris(Bundle state, String key) {
        List<String> values = state.getStringArrayList(key);
        if (values == null) return List.of();
        List<Uri> uris = new ArrayList<>(values.size());
        for (String value : values) uris.add(Uri.parse(value));
        return uris;
    }

    @Override protected void onDestroy() {
        images.shutdownNow();
        operations.shutdown();
        super.onDestroy();
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(dp(12) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8) + bars.bottom);
            return insets;
        });
        LinearLayout header = new LinearLayout(this);
        back = control("返回", this::back);
        header.addView(back, new LinearLayout.LayoutParams(dp(56), dp(46)));
        TextView title = label("花册回收站", 22, TEXT);
        title.setPadding(dp(10), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(46), 1));
        more = control("−", () -> resize(columns + 1, grid.getFirstVisiblePosition()));
        more.setContentDescription("缩小照片，增加列数");
        header.addView(more, new LinearLayout.LayoutParams(dp(45), dp(46)));
        fewer = control("＋", () -> resize(columns - 1, grid.getFirstVisiblePosition()));
        fewer.setContentDescription("放大照片，减少列数");
        header.addView(fewer, new LinearLayout.LayoutParams(dp(45), dp(46)));
        root.addView(header);

        LinearLayout toolbar = new LinearLayout(this);
        status = label("", 13, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        toolbar.addView(status, new LinearLayout.LayoutParams(0, dp(42), 1));
        select = control("选择", this::selectAllOrStart);
        toolbar.addView(select, new LinearLayout.LayoutParams(dp(98), dp(38)));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(42)));
        FrameLayout body = new FrameLayout(this);
        grid = new TrashGrid();
        grid.setId(View.generateViewId());
        grid.setVerticalSpacing(columns == 1 ? 0 : dp(3));
        grid.setHorizontalSpacing(dp(3));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setNumColumns(columns);
        adapter = new EntryAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (busy) return;
            TrashStore.Entry entry = entries.get(position);
            if (selecting) toggle(entry.uri());
            else openEntry(entry);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!busy) {
                selecting = true;
                grid.armRangeSelection(position);
                selected.add(entries.get(position).uri());
                updateSelection();
            }
            return true;
        });
        grid.setRangeSelector(new PinchGrid.RangeSelector() {
            @Override public boolean enabled() { return selecting && !busy; }
            @Override public boolean isSelected(int position) { return selected.contains(entries.get(position).uri()); }
            @Override public boolean setSelected(int position, boolean checked) {
                Uri uri = entries.get(position).uri();
                return checked ? selected.add(uri) : selected.remove(uri);
            }
            @Override public void changed() { updateSelection(); }
        });
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScroll(AbsListView list, int first, int visible, int total) { }

            @Override public void onScrollStateChanged(AbsListView list, int state) {
                if (state != SCROLL_STATE_IDLE || columns != 1 || grid.getChildCount() == 0) return;
                View first = grid.getChildAt(0);
                int position = grid.getFirstVisiblePosition();
                if (first.getTop() >= 0) return;
                if (-first.getTop() > first.getHeight() / 2 && position + 1 < entries.size()) position++;
                grid.setSelection(position);
            }
        });
        body.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        TextView empty = label("回收站里还没有照片或视频", 16, MUTED);
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        grid.setEmptyView(empty);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        delete = control("永久删除", this::confirmSelectedPurge);
        delete.setTextColor(0xffffc9bc);
        delete.setBackgroundColor(0xff412d29);
        root.addView(delete, new LinearLayout.LayoutParams(-1, dp(46)));
        setContentView(root);
        root.requestApplyInsets();
    }

    private void reload(String message, int position) {
        entries = store.list();
        if (!selected.isEmpty()) {
            Set<Uri> present = new HashSet<>();
            for (TrashStore.Entry entry : entries) present.add(entry.uri());
            selected.retainAll(present);
        }
        if (entries.isEmpty()) selecting = false;
        adapter.notifyDataSetChanged();
        if (!entries.isEmpty()) grid.setSelection(Math.min(position, entries.size() - 1));
        showStatus(message);
    }

    private void showStatus(String message) {
        if (busy) status.setText("正在处理…");
        else if (!message.isEmpty()) status.setText(message);
        else status.setText(selecting ? "已选 " + selected.size() + " 项" : entries.size() + " 项 · 双指调整照片大小");
        back.setText(selecting ? "取消" : "返回");
        back.setEnabled(!busy);
        select.setText(!selecting ? "选择" : selected.size() == entries.size() ? "☑ 取消全选" : "☐ 全选");
        select.setEnabled(!busy && !entries.isEmpty());
        delete.setVisibility(selecting ? View.VISIBLE : View.GONE);
        delete.setEnabled(!busy && !selected.isEmpty());
        delete.setAlpha(delete.isEnabled() ? 1 : .48f);
        more.setEnabled(!busy && !entries.isEmpty() && columns < maxColumns());
        fewer.setEnabled(!busy && !entries.isEmpty() && columns > 1);
    }

    @Override public void onBackPressed() { back(); }

    private void back() {
        if (busy) return;
        if (!selecting) { finish(); return; }
        selecting = false;
        selected.clear();
        updateSelection();
    }

    private void selectAllOrStart() {
        if (!selecting) selecting = true;
        else if (selected.size() == entries.size()) selected.clear();
        else for (TrashStore.Entry entry : entries) selected.add(entry.uri());
        updateSelection();
    }

    private void toggle(Uri uri) {
        if (!selected.add(uri)) selected.remove(uri);
        updateSelection();
    }

    private void updateSelection() {
        for (int i = 0; i < grid.getChildCount(); i++) {
            if (grid.getChildAt(i) instanceof Cell cell) cell.updateCheck();
        }
        showStatus("");
    }

    private int maxColumns() {
        int width = grid.getWidth() == 0 ? getResources().getDisplayMetrics().widthPixels - dp(24) : grid.getWidth();
        return Math.max(4, width / dp(25));
    }

    private boolean resize(int requested, int position) {
        if (busy || entries.isEmpty()) return false;
        int next = Math.max(1, Math.min(requested, maxColumns()));
        if (columns == next) return false;
        columns = next;
        grid.setNumColumns(columns);
        grid.setVerticalSpacing(columns == 1 ? 0 : dp(3));
        adapter.notifyDataSetChanged();
        grid.setSelection(Math.max(0, position));
        getPreferences(MODE_PRIVATE).edit().putInt("columns", columns).apply();
        showStatus("");
        return true;
    }

    private final class TrashGrid extends PinchGrid {
        TrashGrid() {
            super(TrashActivity.this);
            setResizeListener((step, position) -> resize(columns + step, position));
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            if (width != oldWidth || height != oldHeight) post(() -> {
                if (columns > maxColumns()) resize(maxColumns(), getFirstVisiblePosition());
                else adapter.notifyDataSetChanged();
            });
        }
    }

    private final class EntryAdapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public TrashStore.Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View view, ViewGroup parent) {
            Cell cell = view instanceof Cell reused ? reused : new Cell();
            int width = Math.max(dp(22), (grid.getWidth() - (columns - 1) * dp(3)) / columns);
            int height = columns == 1 ? Math.max(grid.getHeight(), width) : width;
            cell.setLayoutParams(new AbsListView.LayoutParams(-1, height));
            cell.bind(getItem(position), columns == 1 ? Math.max(width, height) : width);
            return cell;
        }
    }

    private final class Cell extends FrameLayout {
        private final ImageView picture;
        private final TextView marker;
        private final TextView check;
        private TrashStore.Entry bound;
        private Future<?> task;
        private String key;

        Cell() {
            super(TrashActivity.this);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            setBackgroundColor(TILE);
            picture = new ImageView(TrashActivity.this);
            addView(picture, new FrameLayout.LayoutParams(-1, -1));
            marker = label("", 12, TEXT);
            marker.setGravity(Gravity.CENTER);
            marker.setBackgroundColor(0x99101f1a);
            addView(marker, new FrameLayout.LayoutParams(dp(28), dp(23), Gravity.BOTTOM | Gravity.END));
            check = label("", 15, TEXT);
            check.setGravity(Gravity.CENTER);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(check, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.END));
        }

        void bind(TrashStore.Entry entry, int pixels) {
            if (task != null) task.cancel(true);
            bound = entry;
            updateCheck();
            picture.setScaleType(columns == 1 ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            picture.setImageDrawable(null);
            marker.setText(entry.video() ? "▶" : "图");
            marker.setVisibility(View.VISIBLE);
            String wanted = entry.uri() + "/" + entry.removed() + "/" + Math.min(1800, pixels);
            key = wanted;
            Bitmap hit = cache.get(wanted);
            if (hit != null) {
                picture.setImageBitmap(hit);
                marker.setVisibility(entry.video() ? View.VISIBLE : View.GONE);
                return;
            }
            task = images.submit(() -> {
                Bitmap bitmap = preview(entry, Math.min(1800, pixels));
                if (bitmap == null) return;
                cache.put(wanted, bitmap);
                runOnUiThread(() -> {
                    if (isDestroyed() || !wanted.equals(key)) return;
                    picture.setImageBitmap(bitmap);
                    marker.setVisibility(entry.video() ? View.VISIBLE : View.GONE);
                });
            });
        }

        void updateCheck() {
            if (bound == null) return;
            boolean checked = selected.contains(bound.uri());
            check.setVisibility(selecting ? View.VISIBLE : View.GONE);
            check.setText(checked ? "✓" : "○");
            check.setTextColor(checked ? BG : TEXT);
            check.setBackgroundColor(checked ? ACCENT : 0xb3101f1a);
            setContentDescription(bound.name() + (selecting ? (checked ? "，已选" : "，未选") : ""));
        }
    }

    private Bitmap preview(TrashStore.Entry entry, int pixels) {
        Size size = new Size(pixels, pixels);
        try {
            if (entry.backup() == null) return getContentResolver().loadThumbnail(entry.uri(), size, null);
            if (entry.video()) return ThumbnailUtils.createVideoThumbnail(entry.backup(), size, null);
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(entry.backup()), (decoder, info, source) -> {
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                double scale = Math.min(1, (double) pixels / Math.max(width, height));
                decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
            });
        } catch (Exception unavailable) {
            return null;
        }
    }

    private void openEntry(TrashStore.Entry entry) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(BG);
        MediaCard detail = new MediaCard(this, 72, new MediaCard.Listener() {
            @Override public void highlight(int direction) { }
            @Override public void swipe(int direction) { }
            @Override public void zoomChanged(boolean zoomed) { }
        });
        stage.addView(detail, new FrameLayout.LayoutParams(-1, -1));
        TextView placeholder = label("正在载入…", 14, MUTED);
        placeholder.setGravity(Gravity.CENTER);
        stage.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
        content.addView(stage, new LinearLayout.LayoutParams(-1, dp(270)));
        String details = entry.album().label() + " · " + DateFormat.getDateInstance().format(new Date(entry.removed()));
        TextView metadata = label(details + (entry.backup() == null ? "\n旧记录 · 由系统保留" : ""), 13, MUTED);
        metadata.setPadding(dp(18), dp(6), dp(18), dp(6));
        content.addView(metadata, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(entry.name()).setView(content)
            .setPositiveButton("恢复", (ignored, which) -> restore(entry))
            .setNeutralButton("永久删除", (ignored, which) -> confirmPurge(List.of(entry)))
            .setNegativeButton("关闭", null).create();
        if (entry.video()) {
            TextView play = control("播放视频", () -> {
                dialog.dismiss();
                play(entry);
            });
            FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(dp(100), dp(42), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            position.bottomMargin = dp(8);
            stage.addView(play, position);
        }
        dialog.show();
        images.execute(() -> {
            Bitmap bitmap = preview(entry, 2800);
            runOnUiThread(() -> {
                if (isDestroyed() || !dialog.isShowing()) return;
                if (bitmap == null) placeholder.setText("暂时无法预览");
                else {
                    placeholder.setVisibility(View.GONE);
                    detail.setMedia(bitmap, true);
                }
            });
        });
    }

    private void play(TrashStore.Entry entry) {
        VideoView video = new VideoView(this);
        FrameLayout holder = new FrameLayout(this);
        holder.setMinimumHeight(dp(340));
        holder.addView(video, new FrameLayout.LayoutParams(-1, dp(340), Gravity.CENTER));
        AlertDialog dialog = new AlertDialog.Builder(this).setView(holder).setNegativeButton("关闭", null).create();
        dialog.setOnDismissListener(ignored -> video.stopPlayback());
        dialog.show();
        video.setMediaController(new MediaController(this));
        video.setVideoURI(entry.backup() == null ? entry.uri() : Uri.fromFile(entry.backup()));
        video.start();
    }

    private void confirmSelectedPurge() {
        if (busy || selected.isEmpty()) return;
        List<TrashStore.Entry> chosen = new ArrayList<>();
        for (TrashStore.Entry entry : entries) if (selected.contains(entry.uri())) chosen.add(entry);
        confirmPurge(chosen);
    }

    private void confirmPurge(List<TrashStore.Entry> chosen) {
        if (busy || chosen.isEmpty()) return;
        String title = chosen.size() == 1 ? "永久删除「" + chosen.get(0).name() + "」？"
            : "永久删除选中的 " + chosen.size() + " 项？";
        new AlertDialog.Builder(this).setTitle(title)
            .setMessage("花册副本及仍在系统回收站的原件将被清理。这项操作无法撤销。")
            .setPositiveButton("永久删除", (ignored, which) -> startPurge(chosen))
            .setNegativeButton("取消", null).show();
    }

    private void startPurge(List<TrashStore.Entry> chosen) {
        if (busy) return;
        List<Uri> queue = new ArrayList<>(chosen.size());
        for (TrashStore.Entry entry : chosen) if (fullAccess(entry)) queue.add(entry.uri());
        if (queue.isEmpty()) {
            showStatus("请先允许花册访问这些媒体，以核对原件状态。");
            return;
        }
        busy = true;
        purgeQueue = queue;
        purgeTotal = chosen.size();
        purgeRemoved = 0;
        showStatus("");
        nextPurgeGroup();
    }

    private void nextPurgeGroup() {
        if (purgeQueue.isEmpty()) { finishPurge(false); return; }
        int size = Math.min(PURGE_GROUP_SIZE, purgeQueue.size());
        List<Uri> group = new ArrayList<>(purgeQueue.subList(0, size));
        purgeQueue = purgeQueue.subList(size, purgeQueue.size());
        operations.execute(() -> {
            List<Uri> grants = new ArrayList<>();
            for (Uri uri : group) {
                TrashStore.Entry entry = store.find(uri);
                if (entry != null && fullAccess(entry) && store.state(entry) == TrashStore.State.TRASHED) grants.add(uri);
            }
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (grants.isEmpty()) purgeGroup(group, Set.of());
                else requestPurgeGrant(group, grants);
            });
        });
    }

    private void requestPurgeGrant(List<Uri> group, List<Uri> grants) {
        try {
            PendingIntent prompt = MediaStore.createWriteRequest(getContentResolver(), grants);
            pendingGroup = group;
            pendingGrants = grants;
            startIntentSenderForResult(prompt.getIntentSender(), PURGE_REQUEST, null, 0, 0, 0);
        } catch (Exception unavailable) {
            pendingGroup = pendingGrants = List.of();
            finishPurge(false);
        }
    }

    private void purgeGroup(List<Uri> group, Set<Uri> granted) {
        operations.execute(() -> {
            List<TrashStore.Entry> removable = new ArrayList<>();
            for (Uri uri : group) {
                TrashStore.Entry entry = store.find(uri);
                if (entry == null || !fullAccess(entry)) continue;
                try {
                    TrashStore.State state = store.state(entry);
                    if (state == TrashStore.State.TRASHED && granted.contains(uri)) state = store.purgeTrashed(entry);
                    if (state == TrashStore.State.MISSING || state == TrashStore.State.ACTIVE) removable.add(entry);
                } catch (RuntimeException unavailable) {
                    // Keep any original or private copy this operation could not verify.
                }
            }
            int removed = store.removeCopies(removable);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                purgeRemoved += removed;
                nextPurgeGroup();
            });
        });
    }

    private void finishPurge(boolean canceled) {
        int remaining = purgeTotal - purgeRemoved;
        String message;
        if (remaining == 0) {
            message = "已清理 " + purgeRemoved + " 项。";
            selecting = false;
            selected.clear();
        } else if (canceled && purgeRemoved == 0) {
            message = "已取消，所选项目仍保留。";
        } else {
            message = "已清理 " + purgeRemoved + " 项，另有 " + remaining + " 项保留。";
        }
        purgeQueue = List.of();
        finishWork(message);
    }

    private boolean fullAccess(TrashStore.Entry entry) {
        String required = Build.VERSION.SDK_INT < 33 ? permission.READ_EXTERNAL_STORAGE
            : entry.video() ? permission.READ_MEDIA_VIDEO : permission.READ_MEDIA_IMAGES;
        return checkSelfPermission(required) == PackageManager.PERMISSION_GRANTED;
    }

    private void restore(TrashStore.Entry entry) {
        if (busy) return;
        if (!fullAccess(entry)) {
            showStatus("请先允许花册访问此类媒体，以核对原件状态。");
            return;
        }
        busy = true;
        showStatus("");
        operations.execute(() -> {
            TrashStore.State state = store.state(entry);
            if (state == TrashStore.State.TRASHED) {
                runOnUiThread(() -> requestRestore(entry));
                return;
            }
            String result;
            try {
                if (state == TrashStore.State.UNKNOWN || state == TrashStore.State.PENDING) {
                    result = "暂时无法核对原件，请稍后重试。";
                } else if (state == TrashStore.State.ACTIVE) {
                    result = finishRestore(entry, "原件已在相册。");
                } else if (entry.backup() == null) {
                    result = "系统中的旧文件已找不到，无法恢复。";
                } else {
                    result = finishRestore(entry, store.restoreCopy(entry));
                }
            } catch (Exception failed) {
                result = "处理失败，回收站副本仍保留。";
            }
            finishWork(result);
        });
    }

    private void requestRestore(TrashStore.Entry entry) {
        if (isDestroyed()) return;
        try {
            PendingIntent prompt = MediaStore.createTrashRequest(getContentResolver(), List.of(entry.uri()), false);
            pending = entry.uri();
            startIntentSenderForResult(prompt.getIntentSender(), RESTORE_REQUEST, null, 0, 0, 0);
        } catch (Exception failure) {
            pending = null;
            finishWork("系统暂时无法处理，回收站副本仍保留。");
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == PURGE_REQUEST && !pendingGroup.isEmpty()) {
            List<Uri> group = pendingGroup;
            Set<Uri> grants = new HashSet<>(pendingGrants);
            pendingGroup = pendingGrants = List.of();
            if (result == RESULT_OK) purgeGroup(group, grants);
            else finishPurge(true);
            return;
        }
        if (code != RESTORE_REQUEST || pending == null) return;
        Uri uri = pending;
        pending = null;
        if (result != RESULT_OK) {
            finishWork("已取消。");
            return;
        }
        operations.execute(() -> {
            TrashStore.Entry entry = store.find(uri);
            if (entry == null) {
                finishWork("");
                return;
            }
            try {
                if (store.state(entry) == TrashStore.State.ACTIVE) {
                    finishWork(finishRestore(entry, "已恢复到原相册。"));
                } else {
                    finishWork("暂时无法核实系统操作，回收站副本仍保留。");
                }
            } catch (RuntimeException unavailable) {
                finishWork("系统操作失败，回收站副本仍保留。");
            }
        });
    }

    private String finishRestore(TrashStore.Entry entry, String message) {
        runOnUiThread(() -> setResult(RESULT_OK));
        return store.removeCopy(entry) ? message : "媒体已处理，回收记录暂未清除。";
    }

    private void finishWork(String message) {
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            busy = false;
            reload(message, grid.getFirstVisiblePosition());
        });
    }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }

    private TextView control(String value, Runnable action) {
        TextView button = label(value, 15, ACCENT);
        button.setGravity(Gravity.CENTER);
        button.setBackgroundColor(TILE);
        button.setOnClickListener(ignored -> action.run());
        button.setFocusable(true);
        return button;
    }
}
