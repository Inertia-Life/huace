package cn.huayingdie.huace;

import static cn.huayingdie.huace.MediaCard.*;

import android.Manifest.permission;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.text.DateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int BG = 0xff101f1a, PANEL = 0xff1b3028, FRAME = 0xff385247;
    private static final int TEXT = 0xfff0f1df, MUTED = 0xffb2c4b5, ACCENT = 0xffd7e9b7;
    private static final int ROSE = 0xffffc9bc, RED_PANEL = 0xff412d29, BLACK = 0xff080e0c;
    private static final int PERMISSIONS = 10, SYSTEM_REQUEST = 11, TRASH_BIN = 12;
    private static final int MOVE_MANAGE_MEDIA = 13, MOVE_MEDIA_LOCATION = 14;
    private static final int REVIEW_BATCH = 15, BATCH_MANAGE_MEDIA = 16, BATCH_MEDIA_LOCATION = 17;
    private static final int REVIEW_GROUP_SIZE = 200;
    private static final String ALL = "all", INBOX = "inbox", VIDEO = "video";
    private static final String TRASH = "trash", MOVE = "move";
    private static final String[] ARROWS = {"↑", "→", "↓", "←"};
    private static final String[] DIRECTIONS = {"上滑", "右滑", "下滑", "左滑"};
    private static final CleanupAction[] DEFAULT_CLEANUP = {
        CleanupAction.RECYCLE, CleanupAction.PREVIOUS, CleanupAction.IGNORE, CleanupAction.NEXT
    };

    private enum CleanupAction {
        PREVIOUS("上一张"), NEXT("下一张"), RECYCLE("移入回收站"), ALBUM("移入相册"), IGNORE("无操作");

        final String label;

        CleanupAction(String label) { this.label = label; }
    }

    private enum SwipeSensitivity {
        LIGHT("轻滑 · 短距离触发", 32),
        STANDARD("标准 · 中等距离触发", 48),
        STABLE("稳健 · 较长距离触发", 72);

        final String label;
        final int distanceDp;

        SwipeSensitivity(String label, int distanceDp) {
            this.label = label;
            this.distanceDp = distanceDp;
        }
    }

    private final ExecutorService database = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private final Map<Uri, Gallery.Media> library = new LinkedHashMap<>();
    private final List<Gallery.Media> queue = new ArrayList<>();
    private final Gallery.Album[] targets = new Gallery.Album[4];
    private final Gallery.Album[] cleanTargets = new Gallery.Album[4];
    private final TextView[] tiles = new TextView[4];
    private final TextView[] cleanTiles = new TextView[4];
    private final CleanupAction[] cleanGestures = DEFAULT_CLEANUP.clone();
    private Gallery gallery;
    private TrashStore trash;
    private ReviewEdits edits;
    private SharedPreferences prefs;
    private SwipeSensitivity swipeSensitivity;
    private Future<?> decoding;
    private int previewVersion, index, lastPermissions = -1;
    private int cleanBrowseStep;
    private boolean sorting, gridMode, loading, applying, loaded, zoomed, refreshOnReturn;
    private String reviewSource = ALL, message = "";
    private Set<String> inboxSources;
    private Operation pending;
    private Operation moveAfterAuthorization;
    private boolean gridSelecting;
    private final Set<Uri> gridSelection = new HashSet<>();
    private ReviewEdits.Kind batchKind;
    private List<ReviewEdits.Item> batchQueue = List.of();
    private ReviewEdits.Plan pendingBatch;
    private boolean batchSetupPending;
    private final List<ReviewEdits.Change> batchChanges = new ArrayList<>();
    private int batchTotal, batchCompleted;

    private TextView cleanTab, sortTab, menu, refresh, recycleBin, source, count, stageText, play, fileName, fileDetails, notice;
    private TextView previous, next, gridToggle, fewerColumns, moreColumns;
    private TextView undo, dateJump, gridHint, gridSelect, batchAlbum, batchRecycle;
    private LinearLayout cleanActions, targetActions, navigation, gridControls, gridBatchActions;
    private MediaCard card;
    private ReviewGrid reviewGrid;

    private record Operation(String kind, Gallery.Media file, Gallery.Album target) {
        Bundle save() {
            Bundle out = new Bundle();
            out.putString("kind", kind);
            out.putString("uri", file.uri().toString());
            out.putString("name", file.name());
            out.putString("album", file.album().key());
            out.putLong("date", file.date());
            out.putLong("duration", file.duration());
            out.putBoolean("video", file.video());
            if (target != null) out.putString("target", target.key());
            return out;
        }

        static Operation read(Bundle input) {
            if (input == null) return null;
            Gallery.Media file = new Gallery.Media(Uri.parse(input.getString("uri")), input.getString("name"),
                Gallery.Album.fromKey(input.getString("album")), input.getLong("date"),
                input.getLong("duration"), input.getBoolean("video"));
            return new Operation(input.getString("kind"), file, Gallery.Album.fromKey(input.getString("target")));
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        gallery = new Gallery(getContentResolver());
        trash = new TrashStore(this);
        prefs = getSharedPreferences("huace", MODE_PRIVATE);
        edits = new ReviewEdits(gallery, trash, prefs);
        swipeSensitivity = SwipeSensitivity.valueOf(prefs.getString("swipe_sensitivity", SwipeSensitivity.STANDARD.name()));
        for (int i = 0; i < targets.length; i++) targets[i] = Gallery.Album.fromKey(prefs.getString("target_" + i, null));
        for (int i = 0; i < cleanGestures.length; i++) {
            cleanGestures[i] = CleanupAction.valueOf(prefs.getString("clean_swipe_" + i, cleanGestures[i].name()));
            cleanTargets[i] = Gallery.Album.fromKey(prefs.getString("clean_target_" + i, null));
        }
        cleanBrowseStep = prefs.getInt("clean_browse_step", 1);
        Set<String> configured = prefs.getStringSet("inbox_sources", null);
        inboxSources = configured == null ? null : new HashSet<>(configured);
        sorting = prefs.getBoolean("mode_sorting", false);
        gridMode = prefs.getBoolean("review_grid", false);
        reviewSource = prefs.getString("review_source", null);
        if (reviewSource == null) migrateReviewSource();
        if (state != null) {
            pending = Operation.read(state.getBundle("operation"));
            moveAfterAuthorization = Operation.read(state.getBundle("moveAfterAuthorization"));
            restoreBatchState(state);
        }
        buildScreen();
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        int access = access();
        if (!busy() && (!loaded || access != lastPermissions || refreshOnReturn)) {
            refreshOnReturn = false;
            scan();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pending != null) out.putBundle("operation", pending.save());
        if (moveAfterAuthorization != null) out.putBundle("moveAfterAuthorization", moveAfterAuthorization.save());
        saveBatchState(out);
    }

    @Override protected void onDestroy() {
        reviewGrid.close();
        images.shutdownNow();
        database.shutdown();
        super.onDestroy();
    }

    private void migrateReviewSource() {
        reviewSource = sorting ? prefs.getString("sort_source", INBOX) : prefs.getString("clean_source", ALL);
        SharedPreferences.Editor editor = prefs.edit().putString("review_source", reviewSource);
        Map<String, ?> saved = prefs.getAll();
        copyBookmarks(editor, saved, !sorting);
        copyBookmarks(editor, saved, sorting);
        editor.apply();
    }

    private void copyBookmarks(SharedPreferences.Editor editor, Map<String, ?> saved, boolean fromSorting) {
        String prefix = fromSorting ? "position_sort_" : "position_clean_";
        for (String key : saved.keySet()) {
            if (!key.startsWith(prefix) || !key.endsWith("_uri") || key.length() <= prefix.length() + 4) continue;
            String source = key.substring(prefix.length(), key.length() - 4);
            copyBookmark(editor, key.substring(0, key.length() - 4), source);
        }
        if (!fromSorting && saved.containsKey("position_clean_uri")) copyBookmark(editor, "position_clean", ALL);
    }

    private void copyBookmark(SharedPreferences.Editor editor, String old, String source) {
        String key = "position_review_" + source;
        editor.putString(key + "_uri", prefs.getString(old + "_uri", ""))
            .putInt(key + "_index", prefs.getInt(old + "_index", 0))
            .putBoolean(key + "_end", prefs.getBoolean(old + "_end", false));
    }

    private void buildScreen() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(dp(16) + bars.left, bars.top + dp(5), dp(16) + bars.right, bars.bottom + dp(8));
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView title = text("花册", 25, TEXT, true);
        title.setPadding(dp(9), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(45), 1));
        recycleBin = button("回收站", ACCENT, PANEL, this::showTrash);
        LinearLayout.LayoutParams binLayout = new LinearLayout.LayoutParams(dp(68), dp(42));
        binLayout.rightMargin = dp(6);
        header.addView(recycleBin, binLayout);
        refresh = button("刷新", MUTED, PANEL, () -> {
            message = "";
            gridSelecting = false;
            gridSelection.clear();
            scan(true);
        });
        LinearLayout.LayoutParams refreshLayout = new LinearLayout.LayoutParams(dp(63), dp(42));
        refreshLayout.rightMargin = dp(6);
        header.addView(refresh, refreshLayout);
        menu = button("设置", MUTED, PANEL, this::showMenu);
        header.addView(menu, new LinearLayout.LayoutParams(dp(63), dp(42)));
        ImageButton github = new ImageButton(this);
        github.setImageResource(R.drawable.ic_github);
        github.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        github.setContentDescription("GitHub · Inertia-Life");
        github.setTooltipText("GitHub · Inertia-Life");
        github.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40e1ead9), shape(PANEL, FRAME, 12), null));
        github.setOnClickListener(view -> openGitHub());
        LinearLayout.LayoutParams githubLayout = new LinearLayout.LayoutParams(dp(42), dp(42));
        githubLayout.leftMargin = dp(6);
        header.addView(github, githubLayout);
        root.addView(header);

        LinearLayout tabs = row();
        cleanTab = button("清理", TEXT, PANEL, () -> switchShortcuts(false));
        sortTab = button("分类", TEXT, PANEL, () -> switchShortcuts(true));
        cleanTab.setContentDescription("切换到清理快捷键");
        sortTab.setContentDescription("切换到分类快捷键");
        pair(tabs, cleanTab, sortTab, 43);
        add(root, tabs, 9, dp(43));

        LinearLayout filter = row();
        source = button("全部媒体  ▾", TEXT, PANEL, this::chooseSource);
        source.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        source.setPadding(dp(12), 0, dp(12), 0);
        count = text("", 13, MUTED, false);
        filter.addView(source, new LinearLayout.LayoutParams(0, dp(41), 1));
        count.setGravity(Gravity.CENTER);
        filter.addView(count, new LinearLayout.LayoutParams(dp(68), dp(41)));
        dateJump = button("日期", ACCENT, PANEL, this::chooseDate);
        dateJump.setContentDescription("跳转到日期");
        LinearLayout.LayoutParams dateLayout = new LinearLayout.LayoutParams(dp(51), dp(41));
        dateLayout.rightMargin = dp(5);
        filter.addView(dateJump, dateLayout);
        undo = button("撤回", ACCENT, PANEL, this::undoLast);
        LinearLayout.LayoutParams undoLayout = new LinearLayout.LayoutParams(dp(55), dp(41));
        undoLayout.rightMargin = dp(5);
        filter.addView(undo, undoLayout);
        gridToggle = button("网格", ACCENT, PANEL, () -> setGridMode(!gridMode));
        filter.addView(gridToggle, new LinearLayout.LayoutParams(dp(63), dp(41)));
        add(root, filter, 9, dp(41));

        gridControls = row();
        gridHint = text("点照片进入单张处理", 13, MUTED, false);
        gridControls.addView(gridHint, new LinearLayout.LayoutParams(0, dp(39), 1));
        gridSelect = button("选择", ACCENT, PANEL, this::selectGridItems);
        LinearLayout.LayoutParams selectLayout = new LinearLayout.LayoutParams(dp(86), dp(39));
        selectLayout.rightMargin = dp(5);
        gridControls.addView(gridSelect, selectLayout);
        moreColumns = button("−", ACCENT, PANEL, () -> resizeGrid(1, reviewGrid.getFirstVisiblePosition()));
        moreColumns.setContentDescription("缩小缩略图，显示更多照片");
        gridControls.addView(moreColumns, new LinearLayout.LayoutParams(dp(46), dp(39)));
        fewerColumns = button("＋", ACCENT, PANEL, () -> resizeGrid(-1, reviewGrid.getFirstVisiblePosition()));
        fewerColumns.setContentDescription("放大缩略图");
        LinearLayout.LayoutParams zoomButton = new LinearLayout.LayoutParams(dp(46), dp(39));
        zoomButton.leftMargin = dp(5);
        gridControls.addView(fewerColumns, zoomButton);
        add(root, gridControls, 6, dp(39));

        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(shape(BLACK, FRAME, 17));
        stage.setClipToOutline(true);
        card = new MediaCard(this, swipeSensitivity.distanceDp, new Listener() {
            @Override public void swipe(int direction) { onSwipe(direction); }
            @Override public void highlight(int direction) { highlightDirection(direction); }
            @Override public void zoomChanged(boolean value) { zoomed = value; updateNotice(); }
            @Override public void openGrid() { setGridMode(true); }
        });
        stage.addView(card, new FrameLayout.LayoutParams(-1, -1));
        reviewGrid = new ReviewGrid(this, queue, prefs.getInt("review_grid_columns", 4));
        reviewGrid.setResizeListener(this::resizeGrid);
        reviewGrid.setOnItemClickListener((parent, view, position, id) -> {
            if (busy()) return;
            if (gridSelecting) toggleGridItem(position);
            else jumpTo(position);
        });
        reviewGrid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!busy()) {
                gridSelecting = true;
                reviewGrid.armRangeSelection(position);
                gridSelection.add(queue.get(position).uri());
                updateGridSelection();
            }
            return true;
        });
        reviewGrid.setRangeSelector(new PinchGrid.RangeSelector() {
            @Override public boolean enabled() { return gridSelecting && !busy(); }
            @Override public boolean isSelected(int position) { return gridSelection.contains(queue.get(position).uri()); }
            @Override public boolean setSelected(int position, boolean selected) {
                Uri uri = queue.get(position).uri();
                return selected ? gridSelection.add(uri) : gridSelection.remove(uri);
            }
            @Override public void changed() { updateGridSelection(); }
        });
        stage.addView(reviewGrid, new FrameLayout.LayoutParams(-1, -1));
        stageText = text("", 16, MUTED, false);
        stageText.setGravity(Gravity.CENTER);
        stageText.setPadding(dp(18), 0, dp(18), 0);
        stageText.setMaxLines(2);
        FrameLayout.LayoutParams centered = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        stage.addView(stageText, centered);
        play = button("▶  播放", ACCENT, BG, this::playVideo);
        FrameLayout.LayoutParams playLayout = new FrameLayout.LayoutParams(dp(104), dp(44), Gravity.CENTER);
        stage.addView(play, playLayout);
        LinearLayout.LayoutParams stageLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        stageLayout.topMargin = dp(8);
        root.addView(stage, stageLayout);

        gridBatchActions = row();
        batchRecycle = button("移入回收站", ROSE, RED_PANEL, this::requestBatchRecycle);
        batchAlbum = button("移入相册", ACCENT, PANEL, this::chooseBatchAlbum);
        pair(gridBatchActions, batchRecycle, batchAlbum, 46);
        add(root, gridBatchActions, 7, dp(46));

        fileName = text("", 15, TEXT, true);
        add(root, fileName, 7, dp(24));
        fileDetails = text("", 12, MUTED, false);
        add(root, fileDetails, 0, dp(20));
        notice = text("", 12, MUTED, false);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(root, notice, 0, dp(23));

        for (int i = 0; i < tiles.length; i++) {
            final int direction = i;
            cleanTiles[i] = button("", ACCENT, PANEL, () -> {
                if (cleanGestures[direction] == CleanupAction.IGNORE) chooseCleanGesture(direction);
                else onSwipe(direction);
            });
            cleanTiles[i].setOnLongClickListener(view -> {
                if (!busy()) chooseCleanGesture(direction);
                return true;
            });
            tiles[i] = button("", ACCENT, PANEL, () -> activateTarget(direction, true));
            tiles[i].setOnLongClickListener(view -> {
                if (!busy()) chooseTarget(direction, true, false);
                return true;
            });
        }
        cleanActions = directionGrid(root, cleanTiles);
        targetActions = directionGrid(root, tiles);

        navigation = row();
        previous = button("上一张", MUTED, PANEL, () -> navigate(-1));
        next = button("下一张", MUTED, PANEL, () -> navigate(1));
        pair(navigation, previous, next, 44);
        add(root, navigation, 7, dp(44));
    }

    private LinearLayout directionGrid(LinearLayout root, TextView[] buttons) {
        LinearLayout grid = column();
        LinearLayout top = row();
        pair(top, buttons[UP], buttons[RIGHT], 43);
        grid.addView(top);
        LinearLayout bottom = row();
        pair(bottom, buttons[LEFT], buttons[DOWN], 43);
        add(grid, bottom, 5, dp(43));
        add(root, grid, 2, LayoutParams.WRAP_CONTENT);
        return grid;
    }

    private void switchShortcuts(boolean classify) {
        if (busy() || sorting == classify) return;
        sorting = classify;
        prefs.edit().putBoolean("mode_sorting", sorting).apply();
        renderShortcuts(current() != null);
        updateNotice();
    }

    private void setGridMode(boolean show) {
        if (busy() || gridMode == show || (show && queue.isEmpty())) return;
        if (!show && gridSelecting) {
            gridSelecting = false;
            gridSelection.clear();
            updateGridSelection();
            return;
        }
        gridMode = show;
        prefs.edit().putBoolean("review_grid", show).apply();
        render();
    }

    private void toggleGridItem(int position) {
        Uri uri = queue.get(position).uri();
        if (!gridSelection.add(uri)) gridSelection.remove(uri);
        updateGridSelection();
    }

    private void selectGridItems() {
        if (busy() || queue.isEmpty()) return;
        if (!gridSelecting) gridSelecting = true;
        else if (gridSelection.size() == queue.size()) gridSelection.clear();
        else for (Gallery.Media file : queue) gridSelection.add(file.uri());
        updateGridSelection();
    }

    private void updateGridSelection() {
        boolean active = gridMode && gridSelecting;
        gridHint.setText(batchKind != null ? "正在处理…" : active ? "已选 " + gridSelection.size() + " 项" : "点选照片 · 长按多选");
        gridSelect.setText(!active ? "选择" : gridSelection.size() == queue.size() ? "取消全选" : "全选");
        available(gridSelect, !busy() && !queue.isEmpty());
        gridToggle.setText(active ? "取消" : gridMode ? "单张" : "网格");
        gridBatchActions.setVisibility(active ? View.VISIBLE : View.GONE);
        available(batchRecycle, active && !busy() && !gridSelection.isEmpty());
        available(batchAlbum, active && !busy() && !gridSelection.isEmpty());
        available(undo, !active && !busy() && edits.hasHistory());
        available(dateJump, !active && !busy() && !queue.isEmpty() && queue.get(0).date() > 0);
        reviewGrid.updateSelection(active, gridSelection);
    }

    private void jumpTo(int position) {
        if (busy() || position < 0 || position >= queue.size()) return;
        index = position;
        message = "";
        rememberPosition();
        setGridMode(false);
    }

    private void chooseDate() {
        if (busy() || gridSelecting || queue.isEmpty() || queue.get(0).date() <= 0) return;
        ZoneId zone = ZoneId.systemDefault();
        int known = firstBefore(1);
        LocalDate initial = dayAt(Math.min(index, known - 1), zone);
        DatePickerDialog picker = new DatePickerDialog(this,
            (view, year, month, day) -> jumpToDate(LocalDate.of(year, month + 1, day), zone),
            initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        long oldest = startOfDay(dayAt(known - 1, zone), zone);
        long newest = startOfDay(dayAt(0, zone), zone);
        picker.getDatePicker().setMaxDate(Math.max(newest, picker.getDatePicker().getMaxDate()));
        picker.getDatePicker().setMinDate(oldest);
        picker.getDatePicker().setMaxDate(newest);
        picker.setTitle("跳转到日期");
        picker.show();
    }

    private void jumpToDate(LocalDate requested, ZoneId zone) {
        if (busy() || gridSelecting || queue.isEmpty() || queue.get(0).date() <= 0) return;
        int known = firstBefore(1);
        int position = firstBefore(startOfDay(requested.plusDays(1), zone));
        LocalDate matched = position < known ? dayAt(position, zone) : dayAt(known - 1, zone);
        if (!matched.equals(requested) && position > 0) {
            LocalDate newer = dayAt(position - 1, zone);
            if (Math.abs(newer.toEpochDay() - requested.toEpochDay()) <= Math.abs(matched.toEpochDay() - requested.toEpochDay())) {
                matched = newer;
            }
        }
        index = firstBefore(startOfDay(matched.plusDays(1), zone));
        rememberPosition();
        message = (matched.equals(requested) ? "已跳至 " : "当天无照片，已跳至 ") + matched;
        render();
    }

    private LocalDate dayAt(int position, ZoneId zone) {
        return Instant.ofEpochMilli(queue.get(position).date()).atZone(zone).toLocalDate();
    }

    private static long startOfDay(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private int firstBefore(long timestamp) {
        int low = 0, high = queue.size();
        while (low < high) {
            int middle = low + (high - low) / 2;
            if (queue.get(middle).date() >= timestamp) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    private void resizeGrid(int step, int anchor) {
        if (busy() || queue.isEmpty()) return;
        int before = reviewGrid.columns();
        reviewGrid.setColumns(before + step);
        int columns = reviewGrid.columns();
        if (before == columns) return;
        reviewGrid.refresh(index, anchor);
        prefs.edit().putInt("review_grid_columns", columns).apply();
        updateGridButtons();
    }

    private void updateGridButtons() {
        available(moreColumns, !busy() && !queue.isEmpty() && reviewGrid.columns() < reviewGrid.maxColumns());
        available(fewerColumns, !busy() && !queue.isEmpty() && reviewGrid.columns() > 1);
    }

    private boolean has(String name) { return checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED; }

    private int access() {
        if (Build.VERSION.SDK_INT < 33) return has(permission.READ_EXTERNAL_STORAGE) ? 3 : 0;
        int level = has(permission.READ_MEDIA_IMAGES) ? 1 : 0;
        if (has(permission.READ_MEDIA_VIDEO)) level |= 2;
        if (Build.VERSION.SDK_INT >= 34 && has(permission.READ_MEDIA_VISUAL_USER_SELECTED)) level |= 4;
        return level;
    }

    private void askPermissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            requestPermissions(new String[] { permission.READ_MEDIA_IMAGES, permission.READ_MEDIA_VIDEO,
                permission.READ_MEDIA_VISUAL_USER_SELECTED }, PERMISSIONS);
        } else if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[] { permission.READ_MEDIA_IMAGES, permission.READ_MEDIA_VIDEO }, PERMISSIONS);
        } else {
            requestPermissions(new String[] { permission.READ_EXTERNAL_STORAGE }, PERMISSIONS);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == BATCH_MEDIA_LOCATION && batchKind != null) {
            batchSetupPending = false;
            if (has(permission.ACCESS_MEDIA_LOCATION)) nextBatchGroup();
            else finishBatch("没有获得照片写入所需授权。");
            return;
        }
        if (code == MOVE_MEDIA_LOCATION && moveAfterAuthorization != null) {
            Operation operation = moveAfterAuthorization;
            moveAfterAuthorization = null;
            if (has(permission.ACCESS_MEDIA_LOCATION)) requestSystem(operation);
            else cancelMoveAuthorization("未授权，照片仍在原相册。");
            return;
        }
        if (code != PERMISSIONS) return;
        message = access() == 0 ? "可在系统应用设置中授予照片和视频访问权限。" : "";
        scan();
    }

    private void scan() { scan(false); }

    private void scan(boolean fromBeginning) {
        if (loading || pending != null || applying) return;
        lastPermissions = access();
        loaded = true;
        if (lastPermissions == 0) {
            library.clear();
            rebuild();
            return;
        }
        boolean readImages = (lastPermissions & 5) != 0;
        boolean readVideos = (lastPermissions & 6) != 0;
        int requestedAccess = lastPermissions;
        loading = true;
        render();
        database.execute(() -> {
            try {
                List<Gallery.Media> result = gallery.scan(readImages, readVideos);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    loading = false;
                    if (requestedAccess != access()) { scan(fromBeginning); return; }
                    library.clear();
                    for (Gallery.Media file : result) library.put(file.uri(), file);
                    if (fromBeginning) {
                        clearPosition();
                        reviewGrid.clearThumbnails();
                    }
                    rebuild();
                    if (fromBeginning) rememberPosition();
                });
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    loading = false;
                    library.clear();
                    message = "暂时无法读取相册，请检查授权或刷新。";
                    rebuild();
                });
            }
        });
    }

    private String sourceKey() { return reviewSource; }

    private String sourceName() {
        return switch (sourceKey()) {
            case ALL -> "全部媒体";
            case INBOX -> "未分类";
            case VIDEO -> "视频";
            default -> {
                Gallery.Album album = Gallery.Album.fromKey(sourceKey());
                yield album == null ? "全部媒体" : album.label();
            }
        };
    }

    private boolean inInbox(Gallery.Album album) {
        return inboxSources == null ? album.isDefaultInbox() : inboxSources.contains(album.key());
    }

    private boolean matches(Gallery.Media file) {
        return switch (sourceKey()) {
            case ALL -> true;
            case INBOX -> inInbox(file.album());
            case VIDEO -> file.video();
            default -> file.album().key().equals(sourceKey());
        };
    }

    private String positionKey() {
        return "position_review_" + reviewSource;
    }

    private void clearPosition() {
        String key = positionKey();
        prefs.edit().remove(key + "_uri").remove(key + "_index").remove(key + "_end").apply();
    }

    private void rememberPosition() {
        if (queue.isEmpty()) return;
        boolean atEnd = index == queue.size();
        Gallery.Media marker = queue.get(atEnd ? index - 1 : index);
        String key = positionKey();
        prefs.edit().putString(key + "_uri", marker.uri().toString())
            .putInt(key + "_index", index).putBoolean(key + "_end", atEnd).apply();
    }

    private void rebuild() {
        String key = positionKey();
        String anchor = prefs.getString(key + "_uri", "");
        boolean atEnd = prefs.getBoolean(key + "_end", false);
        int anchorIndex = -1;
        queue.clear();
        for (Gallery.Media file : library.values()) {
            if (!matches(file)) continue;
            if (file.uri().toString().equals(anchor)) anchorIndex = queue.size();
            queue.add(file);
        }
        int savedIndex = prefs.getInt(key + "_index", 0);
        if (anchorIndex < 0 && !anchor.isEmpty() && !atEnd && cleanBrowseStep < 0) savedIndex--;
        index = anchorIndex >= 0 ? anchorIndex + (atEnd ? 1 : 0)
            : Math.max(0, Math.min(savedIndex, queue.size() - (atEnd ? 0 : 1)));
        render();
    }

    private Gallery.Media current() { return index < queue.size() ? queue.get(index) : null; }

    private boolean busy() { return loading || pending != null || moveAfterAuthorization != null || applying || batchKind != null; }

    private void navigate(int step) {
        if (busy()) return;
        int position = index + step;
        if (position < 0 || position > queue.size() || position == index) return;
        index = position;
        if (cleanBrowseStep != step) {
            cleanBrowseStep = step;
            prefs.edit().putInt("clean_browse_step", step).apply();
        }
        rememberPosition();
        message = "";
        render();
    }

    private void render() {
        Gallery.Media file = current();
        boolean ready = file != null && !busy();
        boolean showGrid = gridMode && lastPermissions > 0;
        source.setText(sourceName() + "  ▾");
        source.setEnabled(!busy() && lastPermissions > 0);
        refresh.setEnabled(!busy() && lastPermissions > 0);
        recycleBin.setEnabled(!busy());
        menu.setEnabled(!busy());
        String position = file == null ? (queue.isEmpty() ? "" : "已到末尾") : (index + 1) + " / " + queue.size();
        count.setText(showGrid ? queue.size() + " 项" : position);
        gridToggle.setText(showGrid ? "单张" : "网格");
        available(gridToggle, !busy() && (showGrid || !queue.isEmpty()));
        gridControls.setVisibility(showGrid ? View.VISIBLE : View.GONE);
        updateGridButtons();
        updateGridSelection();
        reviewGrid.setVisibility(showGrid && !queue.isEmpty() ? View.VISIBLE : View.GONE);
        card.setVisibility(showGrid ? View.GONE : View.VISIBLE);
        renderShortcuts(ready);
        available(previous, index > 0 && !busy());
        available(next, ready);
        navigation.setVisibility(showGrid ? View.GONE : View.VISIBLE);
        fileName.setVisibility(showGrid ? View.GONE : View.VISIBLE);
        fileDetails.setVisibility(showGrid ? View.GONE : View.VISIBLE);
        notice.setVisibility(showGrid ? View.GONE : View.VISIBLE);

        if (showGrid) {
            previewVersion++;
            if (decoding != null) decoding.cancel(true);
            card.setMedia(null, false);
            play.setVisibility(View.GONE);
            stageText.setText(loading ? "正在读取相册…" : "这里暂无媒体");
            if (!message.isEmpty() && !busy()) gridHint.setText(message);
            stageText.setVisibility(queue.isEmpty() ? View.VISIBLE : View.GONE);
            reviewGrid.refresh(index, index);
            return;
        }

        fileName.setText(file == null ? "" : file.name());
        fileDetails.setText(file == null ? "" : details(file));
        zoomed = false;
        updateNotice();
        card.setMedia(null, ready);
        card.setContentDescription(file == null ? "" : file.name());
        play.setVisibility(View.GONE);
        if (file != null) {
            preview(file);
        } else {
            previewVersion++;
            if (decoding != null) decoding.cancel(true);
            stageText.setVisibility(View.VISIBLE);
            stageText.setText(loading ? "正在读取相册…" : lastPermissions <= 0 ? "授权后开始查看相册"
                : queue.isEmpty() ? "这里暂无媒体" : "已看到这一组的最后一张");
            if (!loading && lastPermissions == 0) {
                play.setText("授权访问");
                play.setOnClickListener(view -> askPermissions());
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) play.getLayoutParams();
                lp.gravity = Gravity.CENTER;
                lp.topMargin = dp(56);
                lp.bottomMargin = 0;
                play.setLayoutParams(lp);
                play.setVisibility(View.VISIBLE);
            }
        }
    }

    private void renderShortcuts(boolean ready) {
        style(cleanTab, sorting ? MUTED : BG, sorting ? PANEL : ACCENT, sorting ? FRAME : ACCENT);
        style(sortTab, sorting ? BG : MUTED, sorting ? ACCENT : PANEL, sorting ? ACCENT : FRAME);
        cleanTab.setSelected(!sorting);
        sortTab.setSelected(sorting);
        boolean showActions = !gridMode || lastPermissions <= 0;
        cleanActions.setVisibility(showActions && !sorting ? View.VISIBLE : View.GONE);
        targetActions.setVisibility(showActions && sorting ? View.VISIBLE : View.GONE);
        for (int i = 0; i < targets.length; i++) {
            String cleanLabel = cleanGestureLabel(i);
            String sortLabel = targets[i] == null ? "选择相册" : targets[i].label();
            cleanTiles[i].setText(ARROWS[i] + "  " + cleanLabel);
            cleanTiles[i].setContentDescription(DIRECTIONS[i] + "，" + cleanLabel);
            available(cleanTiles[i], !busy());
            tiles[i].setText(ARROWS[i] + "  " + sortLabel);
            tiles[i].setContentDescription(DIRECTIONS[i] + "，" + sortLabel);
            available(tiles[i], ready || (!busy() && lastPermissions > 0 && targets[i] == null));
        }
        highlightDirection(NONE);
    }

    private String details(Gallery.Media file) {
        String date = file.date() <= 0 ? "" : "  ·  " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(file.date()));
        String duration = file.video() ? "  ·  " + String.format(Locale.ROOT, "%d:%02d", file.duration() / 60000,
            file.duration() / 1000 % 60) : "";
        return file.album().label() + date + duration;
    }

    private void preview(Gallery.Media file) {
        int version = ++previewVersion;
        if (decoding != null) decoding.cancel(true);
        stageText.setText(loading ? "正在读取相册…" : "正在载入…");
        stageText.setVisibility(View.VISIBLE);
        decoding = images.submit(() -> {
            Bitmap result = null;
            try {
                if (file.video()) {
                    result = getContentResolver().loadThumbnail(file.uri(), new Size(1200, 1200), null);
                } else {
                    ImageDecoder.Source origin = ImageDecoder.createSource(getContentResolver(), file.uri());
                    result = ImageDecoder.decodeBitmap(origin, (decoder, info, input) -> {
                        int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                        int longEdge = Math.max(width, height);
                        int shortEdge = Math.min(width, height);
                        // Tall scrolling screenshots benefit from a larger long edge at the same memory limit.
                        int edgeLimit = longEdge > 3L * shortEdge ? 7200 : 3600;
                        double ratio = Math.min(1, Math.min((double) edgeLimit / longEdge,
                            Math.sqrt(6_000_000d / ((double) width * height))));
                        decoder.setTargetSize(Math.max(1, (int) Math.round(width * ratio)), Math.max(1, (int) Math.round(height * ratio)));
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
                }
            } catch (Exception ignored) {
                // Some formats or selected items can be unreadable. The queue can still be navigated.
            }
            Bitmap bitmap = result;
            runOnUiThread(() -> {
                if (isDestroyed() || version != previewVersion) {
                    if (bitmap != null) bitmap.recycle();
                    return;
                }
                card.setMedia(bitmap, bitmap != null && !busy());
                stageText.setText(file.video() ? "无法预览，可尝试播放。" : "无法预览，可跳过。");
                stageText.setVisibility(bitmap == null ? View.VISIBLE : View.GONE);
                if (file.video() && !busy()) {
                    play.setText("▶  播放");
                    play.setOnClickListener(view -> playVideo());
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) play.getLayoutParams();
                    lp.topMargin = 0;
                    lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                    lp.bottomMargin = dp(12);
                    play.setLayoutParams(lp);
                    play.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void playVideo() {
        Gallery.Media file = current();
        if (file == null || !file.video() || busy()) return;
        Dialog dialog = new Dialog(this);
        FrameLayout background = new FrameLayout(this);
        background.setBackgroundColor(BLACK);
        VideoView video = new VideoView(this);
        background.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        TextView close = button("关闭", TEXT, PANEL, dialog::dismiss);
        FrameLayout.LayoutParams closeLayout = new FrameLayout.LayoutParams(dp(65), dp(44), Gravity.END | Gravity.TOP);
        closeLayout.setMargins(dp(10), dp(10), dp(10), dp(10));
        background.addView(close, closeLayout);
        dialog.setContentView(background);
        MediaController controls = new MediaController(this);
        video.setMediaController(controls);
        video.setVideoURI(file.uri());
        dialog.setOnDismissListener(ignored -> video.stopPlayback());
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, Math.round(getResources().getDisplayMetrics().heightPixels * .75f));
        video.start();
    }

    private void updateNotice() {
        String defaultText = sorting ? "向对应方向滑入相册 · 长按修改目标" : "双击或双指放大查看细节";
        if (zoomed) defaultText = "拖动查看细节 · 双击恢复整图";
        if (busy()) defaultText = loading ? "正在扫描本机媒体…" : "正在等待系统完成…";
        notice.setText(busy() || message.isEmpty() ? defaultText : message);
    }

    private void highlightDirection(int direction) {
        if (cleanTiles[0] == null) return;
        if (sorting) {
            for (int i = 0; i < tiles.length; i++) {
                style(tiles[i], i == direction ? BG : ACCENT, i == direction ? ACCENT : PANEL, FRAME);
            }
        } else {
            for (int i = 0; i < cleanTiles.length; i++) {
                CleanupAction action = cleanGestures[i];
                int foreground = action == CleanupAction.RECYCLE ? ROSE : action == CleanupAction.IGNORE ? MUTED : ACCENT;
                int background = action == CleanupAction.RECYCLE ? RED_PANEL : PANEL;
                boolean active = i == direction && action != CleanupAction.IGNORE;
                style(cleanTiles[i], active ? background : foreground, active ? foreground : background, FRAME);
            }
        }
    }

    private void onSwipe(int direction) {
        if (busy()) return;
        if (sorting) {
            if (current() != null) activateTarget(direction, true);
            return;
        }
        switch (cleanGestures[direction]) {
            case PREVIOUS -> navigate(-1);
            case NEXT -> navigate(1);
            case RECYCLE -> trashCurrent();
            case ALBUM -> activateTarget(direction, false);
            case IGNORE -> { }
        }
    }

    private void showMenu() {
        if (busy()) return;
        String[] labels = {"设置清理手势", "设置分类相册", "滑动灵敏度", "设置未分类来源", "免确认回收权限", "照片和视频权限"};
        Runnable[] actions = {this::configureCleanGestures, this::configureTargets, this::configureSensitivity,
            this::configureInbox, this::openManageMediaSettings, this::showAccessSettings};
        new AlertDialog.Builder(this).setTitle("设置").setItems(labels, (dialog, item) -> actions[item].run()).show();
    }

    private void configureSensitivity() {
        SwipeSensitivity[] levels = SwipeSensitivity.values();
        String[] labels = new String[levels.length];
        for (int i = 0; i < levels.length; i++) labels[i] = levels[i].label;
        new AlertDialog.Builder(this).setTitle("滑动灵敏度")
            .setSingleChoiceItems(labels, swipeSensitivity.ordinal(), (dialog, which) -> {
                swipeSensitivity = levels[which];
                prefs.edit().putString("swipe_sensitivity", swipeSensitivity.name()).apply();
                card.setSwipeDistanceDp(swipeSensitivity.distanceDp);
                dialog.dismiss();
            }).setNegativeButton("取消", null).show();
    }

    private void configureCleanGestures() {
        String[] labels = new String[cleanGestures.length];
        for (int i = 0; i < labels.length; i++) labels[i] = ARROWS[i] + "  " + DIRECTIONS[i] + "　" + cleanGestureLabel(i);
        new AlertDialog.Builder(this).setTitle("清理手势")
            .setItems(labels, (dialog, direction) -> chooseCleanGesture(direction))
            .setNeutralButton("恢复默认", (dialog, which) -> {
                SharedPreferences.Editor editor = prefs.edit();
                for (int i = 0; i < cleanGestures.length; i++) {
                    cleanGestures[i] = DEFAULT_CLEANUP[i];
                    cleanTargets[i] = null;
                    editor.remove("clean_swipe_" + i).remove("clean_target_" + i);
                }
                editor.apply();
                render();
            }).setNegativeButton("关闭", null).show();
    }

    private String cleanGestureLabel(int direction) {
        Gallery.Album target = cleanTargets[direction];
        return cleanGestures[direction] == CleanupAction.ALBUM && target != null
            ? "移入「" + target.label() + "」" : cleanGestures[direction].label;
    }

    private void chooseCleanGesture(int direction) {
        CleanupAction[] actions = CleanupAction.values();
        String[] labels = new String[actions.length];
        for (int i = 0; i < labels.length; i++) labels[i] = actions[i].label;
        new AlertDialog.Builder(this).setTitle(ARROWS[direction] + "  " + DIRECTIONS[direction])
            .setSingleChoiceItems(labels, cleanGestures[direction].ordinal(), (dialog, which) -> {
                dialog.dismiss();
                if (actions[which] == CleanupAction.ALBUM) {
                    chooseTarget(direction, false, false);
                    return;
                }
                cleanGestures[direction] = actions[which];
                prefs.edit().putString("clean_swipe_" + direction, actions[which].name()).apply();
                render();
            }).setNegativeButton("取消", null).show();
    }

    private void showAccessSettings() {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("媒体访问权限")
            .setMessage((access() & 3) == 3 ? "已允许访问本机照片和视频。"
                : (access() & 4) != 0 ? "当前仅能读取已授权的媒体。" : "可按需授权访问照片和视频。")
            .setPositiveButton("应用系统设置", (ignored, which) -> {
                refreshOnReturn = true;
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            })
            .setNegativeButton("关闭", null);
        if ((access() & 3) != 3) dialog.setNeutralButton("选择媒体权限", (ignored, which) -> askPermissions());
        dialog.show();
    }

    private List<Gallery.Media> selectedFiles() {
        List<Gallery.Media> selected = new ArrayList<>();
        for (Gallery.Media file : queue) if (gridSelection.contains(file.uri())) selected.add(file);
        return selected;
    }

    private void requestBatchRecycle() {
        List<Gallery.Media> selected = selectedFiles();
        if (busy() || selected.isEmpty()) return;
        new AlertDialog.Builder(this).setTitle("移入回收站 " + selected.size() + " 项？")
            .setMessage("花册会保存本地副本。可以用「撤回」恢复这一批。")
            .setPositiveButton("移入回收站", (dialog, which) -> beginBatch(ReviewEdits.Kind.RECYCLE, batchItems(selected, null)))
            .setNegativeButton("取消", null).show();
    }

    private void chooseBatchAlbum() {
        List<Gallery.Media> selected = selectedFiles();
        if (busy() || selected.isEmpty()) return;
        showAlbumPicker("选择这 " + selected.size() + " 项的目标相册", selected.get(0),
            target -> beginBatch(ReviewEdits.Kind.MOVE, batchItems(selected, target)), null);
    }

    private List<ReviewEdits.Item> batchItems(List<Gallery.Media> files, Gallery.Album target) {
        List<ReviewEdits.Item> items = new ArrayList<>(files.size());
        for (Gallery.Media file : files) items.add(new ReviewEdits.Item(file, target));
        return items;
    }

    private void undoLast() {
        if (busy()) return;
        List<ReviewEdits.Change> last = edits.last();
        if (last.isEmpty()) return;
        boolean restore = last.get(0).moved() == null;
        List<ReviewEdits.Item> items = new ArrayList<>(last.size());
        for (ReviewEdits.Change change : last) {
            items.add(new ReviewEdits.Item(restore ? change.original() : change.moved(),
                restore ? null : change.original().album(), restore ? null : change.original().name()));
        }
        beginBatch(restore ? ReviewEdits.Kind.RESTORE : ReviewEdits.Kind.RETURN, items);
    }

    private void beginBatch(ReviewEdits.Kind kind, List<ReviewEdits.Item> items) {
        if (busy() || items.isEmpty()) return;
        if (kind == ReviewEdits.Kind.RECYCLE && Build.VERSION.SDK_INT < 31) {
            showBatchMessage("批量回收需要 Android 12 或以上版本。");
            return;
        }
        batchKind = kind;
        batchTotal = items.size();
        batchCompleted = 0;
        batchChanges.clear();
        batchQueue = new ArrayList<>();
        for (ReviewEdits.Item item : items) {
            if (kind != ReviewEdits.Kind.RECYCLE && kind != ReviewEdits.Kind.RESTORE
                    || (access() & (item.file().video() ? 2 : 1)) != 0) batchQueue.add(item);
        }
        if (batchQueue.isEmpty()) {
            batchKind = null;
            showBatchMessage("请先允许花册访问全部此类媒体。");
            return;
        }
        card.enableSwipes(false);
        render();
        authorizeBatch();
    }

    private void authorizeBatch() {
        if (Build.VERSION.SDK_INT >= 31 && !MediaStore.canManageMedia(this)) {
            try {
                batchSetupPending = true;
                startActivityForResult(manageMediaIntent(), BATCH_MANAGE_MEDIA);
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                finishBatch("请先在系统的特殊应用权限中开启媒体管理。");
            }
        } else if (Build.VERSION.SDK_INT >= 31 && (batchKind == ReviewEdits.Kind.MOVE || batchKind == ReviewEdits.Kind.RETURN)
                && !has(permission.ACCESS_MEDIA_LOCATION)) {
            batchSetupPending = true;
            requestPermissions(new String[] {permission.ACCESS_MEDIA_LOCATION}, BATCH_MEDIA_LOCATION);
        } else {
            nextBatchGroup();
        }
    }

    private void nextBatchGroup() {
        if (batchQueue.isEmpty()) { finishBatch(""); return; }
        int size = Math.min(REVIEW_GROUP_SIZE, batchQueue.size());
        List<ReviewEdits.Item> group = new ArrayList<>(batchQueue.subList(0, size));
        batchQueue = batchQueue.subList(size, batchQueue.size());
        ReviewEdits.Kind kind = batchKind;
        database.execute(() -> {
            ReviewEdits.Plan plan = edits.prepare(kind, group);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (plan.requested().isEmpty()) completeBatchGroup(plan, Set.of());
                else requestBatchSystem(plan);
            });
        });
    }

    private void requestBatchSystem(ReviewEdits.Plan plan) {
        try {
            PendingIntent prompt = switch (batchKind) {
                case MOVE, RETURN -> MediaStore.createWriteRequest(getContentResolver(), plan.requested());
                case RECYCLE, RESTORE -> MediaStore.createTrashRequest(getContentResolver(), plan.requested(),
                    batchKind == ReviewEdits.Kind.RECYCLE);
            };
            pendingBatch = plan;
            startIntentSenderForResult(prompt.getIntentSender(), REVIEW_BATCH, null, 0, 0, 0);
        } catch (Exception unavailable) {
            pendingBatch = null;
            finishBatch("系统未能完成本次授权。");
        }
    }

    private void completeBatchGroup(ReviewEdits.Plan plan, Set<Uri> authorized) {
        ReviewEdits.Kind kind = batchKind;
        database.execute(() -> {
            List<ReviewEdits.Change> done = edits.complete(kind, plan, authorized);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (!done.isEmpty()) {
                    batchCompleted += done.size();
                    Set<Uri> completedUris = new HashSet<>();
                    for (ReviewEdits.Change change : done) completedUris.add(change.original().uri());
                    gridSelection.removeAll(completedUris);
                    if (kind == ReviewEdits.Kind.RESTORE || kind == ReviewEdits.Kind.RETURN) {
                        List<ReviewEdits.Change> remaining = edits.last();
                        remaining.removeIf(change -> completedUris.contains(change.original().uri()));
                        edits.remember(remaining);
                    } else {
                        batchChanges.addAll(done);
                        edits.remember(batchChanges);
                    }
                }
                nextBatchGroup();
            });
        });
    }

    private void finishBatch(String fallback) {
        boolean undoing = batchKind == ReviewEdits.Kind.RESTORE || batchKind == ReviewEdits.Kind.RETURN;
        String verb = undoing ? "已撤回" : batchKind == ReviewEdits.Kind.RECYCLE ? "已移入回收站" : "已移入相册";
        if (batchCompleted == 0 && !fallback.isEmpty()) message = fallback;
        else {
            int remaining = batchTotal - batchCompleted;
            message = verb + " " + batchCompleted + " 项" + (remaining > 0 ? "，其余 " + remaining + " 项未处理。" : "。");
        }
        batchKind = null;
        batchSetupPending = false;
        batchQueue = List.of();
        batchChanges.clear();
        if (batchCompleted > 0) {
            gridSelecting = !gridSelection.isEmpty();
            scan();
        } else if (loaded) {
            render();
            if (gridMode) gridHint.setText(message);
        } else scan();
    }

    private void showBatchMessage(String value) {
        say(value);
        if (gridMode) gridHint.setText(value);
    }

    private void saveBatchState(Bundle out) {
        if (batchKind == null) return;
        if (pendingBatch == null && !batchSetupPending) return;
        out.putString("batchKind", batchKind.name());
        out.putBoolean("batchSetupPending", batchSetupPending);
        out.putInt("batchTotal", batchTotal);
        out.putInt("batchCompleted", batchCompleted);
        int retained = Math.min(batchQueue.size(), REVIEW_GROUP_SIZE);
        out.putString("batchQueue", ReviewEdits.encodeItems(batchQueue.subList(0, retained)));
        if (pendingBatch != null) {
            out.putString("batchPlan", ReviewEdits.encodeItems(pendingBatch.items()));
            ArrayList<String> uris = new ArrayList<>();
            for (Uri uri : pendingBatch.requested()) uris.add(uri.toString());
            out.putStringArrayList("batchUris", uris);
        }
    }

    private void restoreBatchState(Bundle state) {
        String job = state.getString("batchKind");
        if (job == null) return;
        batchKind = ReviewEdits.Kind.valueOf(job);
        batchSetupPending = state.getBoolean("batchSetupPending");
        batchTotal = state.getInt("batchTotal");
        batchCompleted = state.getInt("batchCompleted");
        batchQueue = ReviewEdits.decodeItems(state.getString("batchQueue"));
        if (batchCompleted > 0 && (batchKind == ReviewEdits.Kind.MOVE || batchKind == ReviewEdits.Kind.RECYCLE)) {
            batchChanges.addAll(edits.last());
        }
        ArrayList<String> requested = state.getStringArrayList("batchUris");
        if (requested != null) {
            List<Uri> uris = new ArrayList<>();
            for (String string : requested) uris.add(Uri.parse(string));
            pendingBatch = new ReviewEdits.Plan(ReviewEdits.decodeItems(state.getString("batchPlan")), uris);
        }
    }

    private void chooseSource() {
        if (busy() || lastPermissions <= 0) return;
        List<String> keys = new ArrayList<>(List.of(ALL, INBOX, VIDEO));
        long videos = library.values().stream().filter(Gallery.Media::video).count();
        long inbox = library.values().stream().filter(file -> inInbox(file.album())).count();
        List<String> labels = new ArrayList<>(List.of("全部媒体   " + library.size(), "未分类   " + inbox, "视频   " + videos));
        for (Map.Entry<Gallery.Album, Integer> entry : sortedAlbums()) {
            keys.add(entry.getKey().key());
            labels.add(albumLabel(entry.getKey(), entry.getValue()));
        }
        Gallery.Album selectedAlbum = Gallery.Album.fromKey(sourceKey());
        if (selectedAlbum != null && !keys.contains(selectedAlbum.key())) {
            keys.add(selectedAlbum.key());
            labels.add(albumLabel(selectedAlbum, 0));
        }
        AlertDialog.Builder chooser = new AlertDialog.Builder(this).setTitle("选择相册");
        chooser.setSingleChoiceItems(dialogRows(chooser, android.R.layout.select_dialog_singlechoice, labels),
            keys.indexOf(sourceKey()), (dialog, item) -> {
                dialog.dismiss();
                reviewSource = keys.get(item);
                prefs.edit().putString("review_source", reviewSource).apply();
                gridSelecting = false;
                gridSelection.clear();
                message = "";
                rebuild();
            }).setNegativeButton("取消", null).show();
    }

    private List<Map.Entry<Gallery.Album, Integer>> sortedAlbums() {
        List<Map.Entry<Gallery.Album, Integer>> albums = new ArrayList<>(Gallery.albums(library.values()).entrySet());
        albums.sort(Comparator.comparing((Map.Entry<Gallery.Album, Integer> entry) -> entry.getKey().label())
            .thenComparing(entry -> entry.getKey().key()));
        return albums;
    }

    private String albumLabel(Gallery.Album album, int size) {
        String path = album.path().isEmpty() ? "/" : album.path();
        if (!album.volume().equals(Gallery.PRIMARY)) path = album.volume() + "/" + path;
        return album.label() + "   " + size + "\n" + path;
    }

    private void configureInbox() {
        List<Map.Entry<Gallery.Album, Integer>> albums = sortedAlbums();
        if (albums.isEmpty()) {
            say("授权并读取相册后即可设置来源。");
            return;
        }
        List<String> labels = new ArrayList<>();
        for (Map.Entry<Gallery.Album, Integer> entry : albums) {
            labels.add(albumLabel(entry.getKey(), entry.getValue()));
        }
        AlertDialog.Builder chooser = new AlertDialog.Builder(this).setTitle("勾选待整理的相册");
        ListView options = new ListView(chooser.getContext());
        options.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        options.setAdapter(dialogRows(chooser, android.R.layout.select_dialog_multichoice, labels));
        for (int i = 0; i < albums.size(); i++) options.setItemChecked(i, inInbox(albums.get(i).getKey()));
        chooser.setView(options)
            .setPositiveButton("保存", (dialog, which) -> {
                Set<String> selected = inboxSources == null ? new HashSet<>() : new HashSet<>(inboxSources);
                for (int i = 0; i < albums.size(); i++) {
                    String key = albums.get(i).getKey().key();
                    if (options.isItemChecked(i)) selected.add(key);
                    else selected.remove(key);
                }
                inboxSources = selected;
                prefs.edit().putStringSet("inbox_sources", selected).apply();
                rebuild();
            }).setNeutralButton("恢复默认", (dialog, which) -> {
                inboxSources = null;
                prefs.edit().remove("inbox_sources").apply();
                rebuild();
            }).setNegativeButton("取消", null).show();
    }

    private void configureTargets() {
        String[] options = new String[4];
        for (int i = 0; i < options.length; i++) {
            options[i] = ARROWS[i] + "  " + DIRECTIONS[i] + "　" + (targets[i] == null ? "未设置" : targets[i].label());
        }
        new AlertDialog.Builder(this).setTitle("滑动方向与相册")
            .setItems(options, (dialog, direction) -> chooseTarget(direction, true, false))
            .setNegativeButton("关闭", null).show();
    }

    private void chooseTarget(int direction, boolean classify, boolean useNow) {
        Runnable clear = classify && targets[direction] != null && !useNow
            ? () -> setTarget(direction, true, null, false) : null;
        showAlbumPicker(DIRECTIONS[direction] + " · 选择目标相册", useNow ? current() : null,
            target -> setTarget(direction, classify, target, useNow), clear);
    }

    private void showAlbumPicker(String title, Gallery.Media file, Consumer<Gallery.Album> selected, Runnable clear) {
        List<Gallery.Album> albums = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (Map.Entry<Gallery.Album, Integer> entry : sortedAlbums()) {
            Gallery.Album album = entry.getKey();
            if (!album.accepts(true) || (file != null
                    && (!album.volume().equals(file.album().volume()) || !album.accepts(file.video())))) continue;
            albums.add(album);
            labels.add(albumLabel(album, entry.getValue()) + (album.accepts(false) ? "" : " · 仅可接收视频"));
        }
        for (Gallery.Album[] savedTargets : List.of(targets, cleanTargets)) {
            for (Gallery.Album saved : savedTargets) {
                if (saved == null || albums.contains(saved)) continue;
                if (file != null && (!saved.volume().equals(file.album().volume()) || !saved.accepts(file.video()))) continue;
                albums.add(saved);
                labels.add(albumLabel(saved, 0));
            }
        }
        labels.add("＋  新建相册");
        AlertDialog.Builder chooser = new AlertDialog.Builder(this).setTitle(title);
        chooser.setAdapter(dialogRows(chooser, android.R.layout.select_dialog_item, labels), (dialog, which) -> {
                if (which == albums.size()) newAlbum(file, selected);
                else selected.accept(albums.get(which));
            }).setNegativeButton("取消", null);
        if (clear != null) chooser.setNeutralButton("清空方向", (dialog, which) -> clear.run());
        chooser.show();
    }

    private void newAlbum(Gallery.Media file, Consumer<Gallery.Album> selected) {
        EditText name = new EditText(this);
        name.setTextColor(TEXT);
        name.setHint("相册名称");
        name.setSingleLine(true);
        FrameLayout holder = new FrameLayout(this);
        holder.setPadding(dp(22), 0, dp(22), 0);
        holder.addView(name, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("新建相册")
            .setMessage("第一份文件移入后，相册将出现在本机 Pictures 文件夹中。")
            .setView(holder).setNegativeButton("取消", null).setPositiveButton("设为目标", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty() || title.startsWith(".") || title.length() > 60
                    || title.codePoints().anyMatch(value -> Character.isISOControl(value) || "\\/:*?\"<>|".indexOf(value) >= 0)) {
                name.setError("请输入 1 至 60 字的普通相册名称");
                return;
            }
            String volume = file == null ? Gallery.PRIMARY : file.album().volume();
            dialog.dismiss();
            selected.accept(new Gallery.Album(volume, "Pictures/" + title + "/"));
        }));
        dialog.show();
    }

    private void setTarget(int direction, boolean classify, Gallery.Album target, boolean useNow) {
        if (classify) {
            targets[direction] = target;
            prefs.edit().putString("target_" + direction, target == null ? null : target.key()).apply();
        } else {
            cleanTargets[direction] = target;
            cleanGestures[direction] = CleanupAction.ALBUM;
            prefs.edit().putString("clean_target_" + direction, target.key())
                .putString("clean_swipe_" + direction, CleanupAction.ALBUM.name()).apply();
        }
        message = target == null ? "已清空" + DIRECTIONS[direction] + "目标。" : "已设置" + DIRECTIONS[direction] + "目标。";
        render();
        if (useNow && target != null) moveCurrent(target);
    }

    private void activateTarget(int direction, boolean classify) {
        if (busy()) return;
        Gallery.Album target = classify ? targets[direction] : cleanTargets[direction];
        Gallery.Media file = current();
        if (target == null) chooseTarget(direction, classify, file != null);
        else if (file != null) moveCurrent(target);
    }

    private void moveCurrent(Gallery.Album target) {
        Gallery.Media file = current();
        if (file == null || busy()) return;
        if (file.album().equals(target)) { say("这份文件已在「" + target.label() + "」。"); return; }
        if (!target.accepts(file.video()) || !target.volume().equals(file.album().volume())) {
            say("该方向的相册无法接收这份文件，请更换目标。");
            return;
        }
        Operation operation = new Operation(MOVE, file, target);
        if (checkUriPermission(file.uri(), android.os.Process.myPid(), android.os.Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            applyMove(operation);
        } else if (Build.VERSION.SDK_INT >= 31 && (access() & (file.video() ? 2 : 1)) != 0) {
            authorizeMove(operation);
        } else {
            requestSystem(operation);
        }
    }

    private void authorizeMove(Operation operation) {
        if (!MediaStore.canManageMedia(this)) {
            moveAfterAuthorization = operation;
            card.enableSwipes(false);
            updateNotice();
            try {
                Toast.makeText(this, "允许媒体管理后，花册会继续这次归类。", Toast.LENGTH_LONG).show();
                startActivityForResult(manageMediaIntent(), MOVE_MANAGE_MEDIA);
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                cancelMoveAuthorization("请在系统的特殊应用权限中开启媒体管理。");
            }
        } else if (!has(permission.ACCESS_MEDIA_LOCATION)) {
            moveAfterAuthorization = operation;
            card.enableSwipes(false);
            updateNotice();
            Toast.makeText(this, "允许此权限后，花册可以免逐张确认归类。", Toast.LENGTH_LONG).show();
            requestPermissions(new String[] {permission.ACCESS_MEDIA_LOCATION}, MOVE_MEDIA_LOCATION);
        } else {
            requestSystem(operation);
        }
    }

    private void cancelMoveAuthorization(String reason) {
        moveAfterAuthorization = null;
        message = reason;
        if (loaded) render();
        else scan();
    }

    private void trashCurrent() {
        Gallery.Media file = current();
        if (file == null || busy()) return;
        if ((access() & (file.video() ? 2 : 1)) == 0) {
            say("请在设置中允许访问全部此类媒体，再使用免确认回收。");
            return;
        }
        if (Build.VERSION.SDK_INT < 31 || !MediaStore.canManageMedia(this)) {
            openManageMediaSettings();
            return;
        }
        applying = true;
        card.enableSwipes(false);
        updateNotice();
        database.execute(() -> {
            boolean saved;
            try {
                trash.save(file);
                saved = true;
            } catch (Exception failure) {
                saved = false;
            }
            boolean complete = saved;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                applying = false;
                if (complete && Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this)) {
                    requestSystem(new Operation(TRASH, file, null));
                } else {
                    message = complete ? "已保存副本。请开启媒体管理权限后再回收。"
                        : "无法保存回收副本，请检查存储空间。原件仍在相册。";
                    render();
                }
            });
        });
    }

    private void openManageMediaSettings() {
        if (Build.VERSION.SDK_INT < 31) {
            say("免确认回收需要 Android 12 或以上版本。");
            return;
        }
        try {
            startActivity(manageMediaIntent());
            message = "";
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            say("系统未提供媒体管理入口，请在系统的特殊应用权限中查看。");
        }
    }

    private Intent manageMediaIntent() {
        return new Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:" + getPackageName()));
    }

    private void requestSystem(Operation operation) {
        List<Uri> uris = List.of(operation.file().uri());
        try {
            PendingIntent prompt = operation.kind().equals(MOVE)
                ? MediaStore.createWriteRequest(getContentResolver(), uris)
                : MediaStore.createTrashRequest(getContentResolver(), uris, true);
            pending = operation;
            startIntentSenderForResult(prompt.getIntentSender(), SYSTEM_REQUEST, null, 0, 0, 0);
            card.enableSwipes(false);
            updateNotice();
        } catch (Exception failure) {
            pending = null;
            message = "系统暂时无法处理这份文件。请刷新相册后重试。";
            render();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == BATCH_MANAGE_MEDIA && batchKind != null) {
            batchSetupPending = false;
            if (Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this)) authorizeBatch();
            else finishBatch("未开启媒体管理，所选照片仍在原处。");
            return;
        }
        if (code == REVIEW_BATCH && pendingBatch != null && batchKind != null) {
            ReviewEdits.Plan plan = pendingBatch;
            pendingBatch = null;
            if (result == RESULT_OK) completeBatchGroup(plan, new HashSet<>(plan.requested()));
            else finishBatch("已取消本次操作。");
            return;
        }
        if (code == MOVE_MANAGE_MEDIA && moveAfterAuthorization != null) {
            Operation operation = moveAfterAuthorization;
            moveAfterAuthorization = null;
            if (Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(this)) authorizeMove(operation);
            else cancelMoveAuthorization("未开启媒体管理，照片仍在原相册。");
            return;
        }
        if (code == TRASH_BIN) {
            if (result == RESULT_OK) { message = ""; scan(); }
            return;
        }
        if (code != SYSTEM_REQUEST || pending == null) return;
        Operation operation = pending;
        pending = null;
        if (result != RESULT_OK) {
            say("已取消，仍停留在原位置。");
            if (!loaded) scan();
            else render();
            return;
        }
        if (operation.kind().equals(MOVE)) applyMove(operation);
        else verifyTrash(operation);
    }

    private void verifyTrash(Operation operation) {
        applying = true;
        updateNotice();
        database.execute(() -> {
            TrashStore.State state = trash.state(operation.file().uri());
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                applying = false;
                if (state == TrashStore.State.TRASHED || state == TrashStore.State.MISSING) {
                    complete(operation.file(), null, "已移入花册回收站。");
                } else if (state == TrashStore.State.UNKNOWN) {
                    message = "已保存回收副本，暂无法核实原件状态。";
                    scan();
                } else {
                    message = "已保存回收副本，原件仍在相册。";
                    if (!loaded) scan();
                    else render();
                }
            });
        });
    }

    private void applyMove(Operation operation) {
        applying = true;
        card.enableSwipes(false);
        updateNotice();
        database.execute(() -> {
            Gallery.Media file = null;
            try {
                file = gallery.move(operation.file(), operation.target());
            } catch (RuntimeException ignored) {
                // The provider can refuse moves into system-managed directories.
            }
            Gallery.Media moved = file;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                applying = false;
                if (moved == null) {
                    message = "移动失败。请检查目标相册，或刷新后重试。";
                    if (!loaded) scan();
                    else render();
                } else {
                    complete(operation.file(), moved, "已移入「" + operation.target().label() + "」。");
                }
            });
        });
    }

    private void complete(Gallery.Media original, Gallery.Media changed, String confirmation) {
        edits.remember(List.of(new ReviewEdits.Change(original, changed)));
        message = confirmation;
        if (!loaded) { scan(); return; }
        if (changed == null) library.remove(original.uri());
        else library.put(changed.uri(), changed);
        if (current() != null && current().uri().equals(original.uri())) {
            if (changed != null && matches(changed)) queue.set(index++, changed);
            else {
                queue.remove(index);
                if (changed == null && !queue.isEmpty()) {
                    // The following item shifts into the removed slot; the previous one keeps its index.
                    int neighbor = cleanBrowseStep < 0 ? index - 1 : index;
                    index = Math.max(0, Math.min(neighbor, queue.size() - 1));
                }
            }
        }
        rememberPosition();
        render();
    }

    private void showTrash() {
        if (!busy()) startActivityForResult(new Intent(this, TrashActivity.class), TRASH_BIN);
    }

    private void openGitHub() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Inertia-Life")));
        } catch (ActivityNotFoundException unavailable) {
            say("未找到可以打开 GitHub 的浏览器。");
        }
    }

    private ArrayAdapter<String> dialogRows(AlertDialog.Builder dialog, int layout, List<String> labels) {
        return new ArrayAdapter<>(dialog.getContext(), layout, android.R.id.text1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                TextView label = view.findViewById(android.R.id.text1);
                label.setSingleLine(false);
                label.setMaxLines(3);
                label.setEllipsize(TextUtils.TruncateAt.END);
                return view;
            }
        };
    }

    private void say(String value) { message = value; updateNotice(); }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() { return new LinearLayout(this); }

    private void add(LinearLayout parent, View view, int margin, int height) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, height);
        layout.topMargin = dp(margin);
        parent.addView(view, layout);
    }

    private void pair(LinearLayout parent, View first, View second, int height) {
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, dp(height), 1);
        left.rightMargin = dp(5);
        parent.addView(first, left);
        parent.addView(second, new LinearLayout.LayoutParams(0, dp(height), 1));
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    private TextView button(String label, int foreground, int background, Runnable click) {
        TextView view = text(label, 14, foreground, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(6), 0, dp(6), 0);
        view.setOnClickListener(ignored -> click.run());
        view.setFocusable(true);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        style(view, foreground, background, FRAME);
        return view;
    }

    private GradientDrawable shape(int background, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background);
        shape.setCornerRadius(dp(radius));
        if (border != Color.TRANSPARENT) shape.setStroke(dp(1), border);
        return shape;
    }

    private void style(TextView view, int foreground, int background, int border) {
        view.setTextColor(foreground);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40e1ead9), shape(background, border, 12), null));
    }

    private void available(TextView view, boolean value) {
        view.setEnabled(value);
        view.setAlpha(value ? 1 : .45f);
    }
}
