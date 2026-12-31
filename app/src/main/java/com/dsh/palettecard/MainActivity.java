package com.dsh.palettecard;

import android.app.Activity;
import android.annotation.TargetApi;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 拾色卡：选择多张本机照片，在本机逐张提取主色，并以可左右滑动的
 * “原图 + 色卡”页面展示。所有处理都在设备本地完成。
 */
public class MainActivity extends Activity {

    private static final int REQUEST_PICK_IMAGES = 1001;
    private static final int REQUEST_TOOLBOX = 1002;
    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_SOURCES = "sources";
    private static final String KEY_ACTIVE_INDEX = "active_index";
    private static final String LEGACY_KEY_LAST_SOURCE = "last_source";
    private static final String SOURCE_SAMPLE = "sample";
    private static final String PICTURE_FOLDER = "拾色卡";
    private static final int MAX_DECODE_SIDE = 1280;
    private static final int ANALYSIS_SIDE = 256;
    private static final int THUMBNAIL_SIDE = 160;
    /** 单次从照片选择器最多选 9 张；照片列表总数不设上限，可继续通过“添加”追加。 */
    private static final int PICK_BATCH_LIMIT = 9;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final List<ImageItem> items = new ArrayList<>();

    private SharedPreferences prefs;
    private PhotosStore photosStore;
    private ScrollView emptyScroll;
    private View resultView;
    private View pickButton;
    private ImageView pickButtonIcon;
    private TextView pickButtonLabel;
    private View sampleButton;
    private TextView homeNote;
    private View loadingOverlay;
    private TextView loadingText;
    private View saveButton;
    private View shareButton;
    private TextView copyAllButton;
    private HorizontalScrollView thumbnailScroll;
    private LinearLayout thumbnailRow;
    private ViewPager2 pager;
    private ImagePagerAdapter pagerAdapter;
    private PaletteStripView emptyPalette;
    private ViewPager2 pickerPager;
    private PickerPagerAdapter pickerPagerAdapter;
    private View tabPalette;
    private View tabPicker;
    private TextView tabPaletteLabel;
    private TextView tabPickerLabel;
    private ImageView tabPaletteIcon;
    private ImageView tabPickerIcon;
    private TextView hintView;

    private int activeIndex;
    private int pagerImageMaxHeight;
    private int generation;
    private int hintToken;
    private boolean pagerRebuilding;
    private boolean deleteRevealed;
    private boolean paletteMode = true;
    private boolean busy;
    private boolean pendingToolboxPick;
    private volatile boolean alive = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        applySystemBars();
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        photosStore = new PhotosStore(getApplicationContext());
        // 清理上次异常中断（如导入中被杀进程）留下的临时文件。
        ioExecutor.execute(photosStore::cleanupPending);
        bindViews();
        configureViews();
        restoreSavedImages();
    }

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.background));
        window.setNavigationBarColor(getColor(R.color.background));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private void bindViews() {
        emptyScroll = findViewById(R.id.emptyScroll);
        resultView = findViewById(R.id.resultView);
        pickButton = findViewById(R.id.pickButton);
        pickButtonIcon = findViewById(R.id.pickButtonIcon);
        pickButtonLabel = findViewById(R.id.pickButtonLabel);
        sampleButton = findViewById(R.id.sampleButton);
        homeNote = findViewById(R.id.emptyNote);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        loadingText = findViewById(R.id.loadingText);
        saveButton = findViewById(R.id.saveButton);
        shareButton = findViewById(R.id.shareButton);
        copyAllButton = findViewById(R.id.copyAllButton);
        thumbnailScroll = findViewById(R.id.thumbnailScroll);
        thumbnailRow = findViewById(R.id.thumbnailRow);
        pager = findViewById(R.id.pager);
        emptyPalette = findViewById(R.id.emptyPalette);
        tabPalette = findViewById(R.id.tabPalette);
        tabPicker = findViewById(R.id.tabPicker);
        tabPaletteLabel = findViewById(R.id.tabPaletteLabel);
        tabPickerLabel = findViewById(R.id.tabPickerLabel);
        tabPaletteIcon = findViewById(R.id.tabPaletteIcon);
        tabPickerIcon = findViewById(R.id.tabPickerIcon);
        pickerPager = findViewById(R.id.pickerPager);
        hintView = findViewById(R.id.hintView);
    }

    private void configureViews() {
        emptyPalette.setPalette(SampleData.PALETTE);
        emptyPalette.setClickable(false);
        emptyPalette.setFocusable(false);
        findViewById(R.id.emptyImage).setClipToOutline(true);

        pagerImageMaxHeight = Math.max(
                dp(140),
                getResources().getDisplayMetrics().heightPixels - dp(470));
        pager.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> updatePagerImageMaxHeight());
        pager.setOffscreenPageLimit(1);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (pagerRebuilding || position < 0 || position >= items.size()) {
                    return;
                }
                if (activeIndex != position) {
                    activeIndex = position;
                    updateThumbnailSelection();
                    scrollActiveThumbIntoView();
                    persistState();
                }
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING && deleteRevealed) {
                    deleteRevealed = false;
                    updateThumbnailSelection();
                }
            }
        });

        disableFocusHighlight(pager);
        disableFocusHighlight(pickerPager);
        pickerPager.setOffscreenPageLimit(1);
        pickerPagerAdapter = new PickerPagerAdapter();
        pickerPager.setAdapter(pickerPagerAdapter);
        pickerPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (pagerRebuilding || position < 0 || position >= items.size()) {
                    return;
                }
                if (activeIndex != position) {
                    activeIndex = position;
                    updateThumbnailSelection();
                    scrollActiveThumbIntoView();
                    persistState();
                }
                if (pickerPagerAdapter != null) {
                    pickerPagerAdapter.resetInteractions();
                }
                pickerPager.setUserInputEnabled(true);
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING && deleteRevealed) {
                    deleteRevealed = false;
                    updateThumbnailSelection();
                }
            }
        });

        applyModeUi();
        tabPalette.setOnClickListener(view -> setMode(true));
        tabPicker.setOnClickListener(view -> setMode(false));
        findViewById(R.id.toolboxButton).setOnClickListener(view -> openToolbox());
        findViewById(R.id.resultBackButton).setOnClickListener(view -> goHome());
        findViewById(R.id.resultToolboxButton).setOnClickListener(view -> openToolbox());
        findViewById(R.id.resultSettingsButton).setOnClickListener(view -> openSettings());
        pickButton.setOnClickListener(view -> onHomePrimaryClick());
        sampleButton.setOnClickListener(view -> addSample());
        saveButton.setOnClickListener(view -> saveCard());
        shareButton.setOnClickListener(view -> shareCard());
        copyAllButton.setOnClickListener(view -> {
            ImageItem item = activeItem();
            if (item != null) {
                copyAllColors(item.colors);
            }
        });
    }

    /** ViewPager2 内部的 RecyclerView 获得焦点时会画一层整块半透明焦点高亮，这里整棵子树关掉。 */
    static void disableFocusHighlight(View view) {
        if (view == null) {
            return;
        }
        view.setDefaultFocusHighlightEnabled(false);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                disableFocusHighlight(group.getChildAt(i));
            }
        }
    }

    private void setMode(boolean paletteMode) {
        if (busy || this.paletteMode == paletteMode || items.isEmpty()) {
            return;
        }
        this.paletteMode = paletteMode;
        if (pickerPagerAdapter != null) {
            pickerPagerAdapter.resetInteractions();
        }
        pickerPager.setUserInputEnabled(true);
        applyModeUi();
        if (paletteMode && pager.getAdapter() != null
                && pager.getCurrentItem() != activeIndex) {
            pager.setCurrentItem(activeIndex, false);
        } else if (!paletteMode && pickerPager.getAdapter() != null
                && pickerPager.getCurrentItem() != activeIndex) {
            pickerPager.setCurrentItem(activeIndex, false);
        }
    }

    private void applyModeUi() {
        pager.setVisibility(paletteMode ? View.VISIBLE : View.GONE);
        pickerPager.setVisibility(paletteMode ? View.GONE : View.VISIBLE);
        tabPalette.setBackgroundResource(
                paletteMode ? R.drawable.bg_tab_selected : 0);
        tabPicker.setBackgroundResource(
                paletteMode ? 0 : R.drawable.bg_tab_selected);
        int ink = getColor(R.color.ink);
        int muted = getColor(R.color.muted);
        tabPaletteLabel.setTextColor(paletteMode ? ink : muted);
        tabPickerLabel.setTextColor(paletteMode ? muted : ink);
        tabPaletteIcon.setImageTintList(
                ColorStateList.valueOf(paletteMode ? ink : muted));
        tabPickerIcon.setImageTintList(
                ColorStateList.valueOf(paletteMode ? muted : ink));
        tabPalette.setElevation(paletteMode ? dp(2) : 0f);
        tabPicker.setElevation(paletteMode ? 0f : dp(2));
        tabPalette.setSelected(paletteMode);
        tabPicker.setSelected(!paletteMode);
    }

    private void resetToPaletteMode() {
        paletteMode = true;
        if (pickerPagerAdapter != null) {
            pickerPagerAdapter.resetInteractions();
        }
        pickerPager.setUserInputEnabled(true);
        applyModeUi();
    }

    private void revealDeleteForActive() {
        if (!busy) {
            deleteRevealed = true;
            updateThumbnailSelection();
        }
    }

    private void openColorScheme(int color) {
        Intent intent = new Intent(this, ColorSchemeActivity.class);
        intent.putExtra(ColorSchemeActivity.EXTRA_BASE_COLOR, color & 0xFFFFFF);
        startActivity(intent);
    }

    private void openToolbox() {
        if (!busy) {
            startActivityForResult(
                    new Intent(this, ToolboxActivity.class), REQUEST_TOOLBOX);
        }
    }

    private void openSettings() {
        if (!busy) {
            startActivity(new Intent(this, SettingsActivity.class));
        }
    }

    /**
     * 返回主页：保留内存里的图片和已保存状态（杀进程重开仍可恢复），
     * 只把界面切回初始页；主页会根据是否已有照片切换为“进入色卡取色”。
     */
    private void goHome() {
        if (busy) {
            return;
        }
        deleteRevealed = false;
        showInitialState();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (!busy && resultView.getVisibility() == View.VISIBLE) {
            goHome();
            return;
        }
        super.onBackPressed();
    }

    /** 主页主按钮：没有照片时去选图；已经添加过照片时直接回到色卡结果页，不重置旧照片。 */
    private void onHomePrimaryClick() {
        if (busy) {
            return;
        }
        if (!items.isEmpty()) {
            resumeResult();
        } else {
            openPicker();
        }
    }

    /** 工具箱里的“色卡取色”：有照片就恢复原结果页，没有照片就打开选图。 */
    private void handleOpenPickFromToolbox() {
        if (busy) {
            pendingToolboxPick = true;
            return;
        }
        if (!items.isEmpty()) {
            resumeResult();
        } else {
            openPicker();
        }
    }

    /** 重新展示已有的图片与结果页（不重新解码、不覆盖已添加的照片）。 */
    private void resumeResult() {
        if (busy || items.isEmpty() || resultView.getVisibility() == View.VISIBLE) {
            return;
        }
        deleteRevealed = false;
        showResultState();
        rebuildPager();
        rebuildThumbnails();
        applyModeUi();
    }

    /** 主页按钮与底注跟随“是否已有照片”切换。 */
    private void updateHomeState() {
        if (pickButtonLabel == null || sampleButton == null) {
            return;
        }
        boolean hasItems = !items.isEmpty();
        pickButtonLabel.setText(hasItems ? R.string.enter_palette_card : R.string.pick_image);
        pickButtonIcon.setImageResource(hasItems ? R.drawable.ic_palette : R.drawable.ic_photo);
        int iconSize = dp(hasItems ? 17 : 19);
        ViewGroup.LayoutParams iconParams = pickButtonIcon.getLayoutParams();
        if (iconParams.width != iconSize || iconParams.height != iconSize) {
            iconParams.width = iconSize;
            iconParams.height = iconSize;
            pickButtonIcon.setLayoutParams(iconParams);
        }
        pickButton.setContentDescription(getString(
                hasItems ? R.string.enter_palette_card : R.string.pick_image));
        sampleButton.setVisibility(hasItems ? View.GONE : View.VISIBLE);
        if (homeNote != null) {
            homeNote.setText(hasItems
                    ? getString(R.string.home_saved_note_format, items.size())
                    : getString(R.string.empty_note));
        }
    }

    /** 删除 photos 目录里没有被当前列表引用的本地文件（异步）。 */
    private void cleanupOrphanPhotos() {
        final Set<String> keep = new HashSet<>();
        for (ImageItem item : items) {
            if (PhotosStore.isLocalKey(item.key)) {
                keep.add(item.key);
            }
        }
        final PhotosStore store = photosStore;
        ioExecutor.execute(() -> store.cleanupOrphans(keep));
    }

    /** 移除照片时同步删除它的本地副本，避免残留垃圾文件。 */
    private void deleteLocalPhoto(String key) {
        if (PhotosStore.isLocalKey(key)) {
            final String localKey = key;
            final PhotosStore store = photosStore;
            ioExecutor.execute(() -> store.deleteByKey(localKey));
        }
    }

    private void restoreSavedImages() {
        String saved = prefs.getString(KEY_SOURCES, null);
        if (saved == null) {
            saved = prefs.getString(LEGACY_KEY_LAST_SOURCE, null);
        }
        if (saved == null || saved.trim().isEmpty()) {
            showInitialState();
            cleanupOrphanPhotos();
            return;
        }
        List<String> keys = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String part : saved.split("\n")) {
            String key = part.trim();
            if (!key.isEmpty() && seen.add(key)) {
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            clearSavedState();
            showInitialState();
            cleanupOrphanPhotos();
            return;
        }
        int savedActive = prefs.getInt(KEY_ACTIVE_INDEX, 0);
        loadKeys(keys, true, savedActive, false, false);
    }

    private void addSample() {
        if (busy) {
            return;
        }
        List<String> keys = new ArrayList<>();
        keys.add(SOURCE_SAMPLE);
        // 追加示例图，不覆盖已经添加的照片。
        loadKeys(keys, false, 0, true, false);
    }

    /**
     * 把一批来源逐张解码、取色。
     * 来源可以是 "sample"、"local:<文件名>"（已持久化的本地照片）、content URI（新选择，需导入），
     * 或旧版本留下的 content URI（恢复时直接读取）。
     * replace=true 仅用于恢复上次状态；其余场景都是追加，不会覆盖已有照片。
     * importToLocal=true 时，content URI 会先复制到应用私有目录（photo_pending），
     * 解码取色成功后才移入 photos 并记为 "local:<sha256>.img"；
     * 失败、重复或被取消的导入会立即删除临时文件。
     */
    private void loadKeys(
            List<String> requestedKeys,
            boolean replace,
            int desiredActive,
            boolean userInitiated,
            boolean importToLocal) {
        if (busy || requestedKeys == null || requestedKeys.isEmpty()) {
            return;
        }

        final Set<String> knownKeys = new HashSet<>();
        if (!replace) {
            for (ImageItem item : items) {
                knownKeys.add(item.key);
            }
        }
        List<String> keys = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (!replace) {
            seen.addAll(knownKeys);
        }
        // 恢复已保存列表时不限数量；用户每次新选择最多接受 PICK_BATCH_LIMIT 张，原有照片不占名额。
        int capacity = replace ? Integer.MAX_VALUE : PICK_BATCH_LIMIT;
        int duplicateCount = 0;
        int limitCount = 0;
        for (String key : requestedKeys) {
            if (key == null || key.isEmpty()) {
                continue;
            }
            if (!seen.add(key)) {
                duplicateCount++;
                continue;
            }
            if (keys.size() >= capacity) {
                limitCount++;
                continue;
            }
            keys.add(key);
        }

        if (keys.isEmpty()) {
            if (userInitiated) {
                if (limitCount > 0) {
                    toast(getString(R.string.pick_limit_toast, PICK_BATCH_LIMIT));
                } else if (duplicateCount > 0) {
                    toast(R.string.duplicate_images_toast);
                }
            }
            if (replace && items.isEmpty()) {
                clearSavedState();
                showInitialState();
                cleanupOrphanPhotos();
            }
            return;
        }
        if (userInitiated && limitCount > 0) {
            toast(getString(R.string.pick_limit_toast, PICK_BATCH_LIMIT));
        }

        busy = true;
        final int operation = ++generation;
        showBusy(R.string.loading_palette);
        final List<String> toLoad = new ArrayList<>(keys);
        final int total = toLoad.size();
        final boolean importing = importToLocal;
        final int knownDuplicates = duplicateCount;

        ioExecutor.execute(() -> {
            List<ImageItem> loadedItems = new ArrayList<>();
            int failures = 0;
            int duplicates = 0;
            for (int i = 0; i < total; i++) {
                final int current = i + 1;
                mainHandler.post(() -> {
                    if (alive && operation == generation) {
                        loadingText.setText(getString(
                                R.string.load_progress_format, current, total));
                    }
                });
                String key = toLoad.get(i);
                PhotosStore.Imported imported = null;
                try {
                    ImageLoader.LoadedImage loaded;
                    if (importing && key.startsWith("content://")) {
                        imported = photosStore.importUri(getContentResolver(), Uri.parse(key));
                        if (knownKeys.contains(imported.key)) {
                            // 同一张图（内容哈希相同）已经在列表里了：丢弃刚复制的临时文件。
                            photosStore.discard(imported);
                            imported = null;
                            duplicates++;
                            continue;
                        }
                        loaded = ImageLoader.decodeFile(imported.pendingFile, MAX_DECODE_SIDE);
                    } else {
                        loaded = decodeKey(key);
                    }
                    List<PaletteExtractor.Swatch> swatches = analyze(loaded.bitmap);
                    if (swatches.isEmpty()) {
                        failures++;
                        if (imported != null) {
                            photosStore.discard(imported);
                            imported = null;
                        }
                        continue;
                    }
                    Bitmap thumbnail = createThumbnail(loaded.bitmap);
                    int[] colors = new int[swatches.size()];
                    for (int colorIndex = 0; colorIndex < swatches.size(); colorIndex++) {
                        colors[colorIndex] = swatches.get(colorIndex).color;
                    }
                    String itemKey = key;
                    if (imported != null) {
                        photosStore.commit(imported);
                        itemKey = imported.key;
                        imported = null;
                        knownKeys.add(itemKey);
                    }
                    loadedItems.add(new ImageItem(itemKey, loaded.bitmap, thumbnail, colors));
                } catch (Throwable error) {
                    failures++;
                    if (imported != null) {
                        photosStore.discard(imported);
                    }
                }
            }
            // 无论成功、失败还是被取消，批次结束后不留下任何导入临时文件。
            photosStore.cleanupPending();
            final List<ImageItem> readyItems = loadedItems;
            final int failureCount = failures;
            final int duplicateTotal = knownDuplicates + duplicates;
            mainHandler.post(() -> onLoadComplete(operation, readyItems, failureCount,
                    duplicateTotal, replace, desiredActive, userInitiated));
        });
    }

    private ImageLoader.LoadedImage decodeKey(String key) throws IOException {
        Context context = getApplicationContext();
        if (SOURCE_SAMPLE.equals(key)) {
            return ImageLoader.decodeResource(
                    context, R.drawable.sample_illustration, MAX_DECODE_SIDE);
        }
        if (PhotosStore.isLocalKey(key)) {
            File file = photosStore.fileForKey(key);
            if (file == null || !file.isFile()) {
                throw new IOException("Local photo is missing");
            }
            return ImageLoader.decodeFile(file, MAX_DECODE_SIDE);
        }
        if (key.startsWith("content://")) {
            return ImageLoader.decodeUri(context, Uri.parse(key), MAX_DECODE_SIDE);
        }
        throw new IOException("Unsupported image source");
    }

    private List<PaletteExtractor.Swatch> analyze(Bitmap source) {
        float scale = Math.min(1f,
                ANALYSIS_SIDE / (float) Math.max(source.getWidth(), source.getHeight()));
        Bitmap small = source;
        if (scale < 1f) {
            int width = Math.max(1, Math.round(source.getWidth() * scale));
            int height = Math.max(1, Math.round(source.getHeight() * scale));
            small = Bitmap.createScaledBitmap(source, width, height, true);
        }
        try {
            int width = small.getWidth();
            int height = small.getHeight();
            int[] pixels = new int[width * height];
            small.getPixels(pixels, 0, width, 0, 0, width, height);
            return PaletteExtractor.extract(
                    pixels, width, height, PaletteExtractor.DEFAULT_MAX_COLORS);
        } finally {
            if (small != source) {
                small.recycle();
            }
        }
    }

    private Bitmap createThumbnail(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int maxSide = Math.max(width, height);
        if (maxSide <= THUMBNAIL_SIDE) {
            return source;
        }
        float scale = THUMBNAIL_SIDE / (float) maxSide;
        return Bitmap.createScaledBitmap(
                source,
                Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)),
                true);
    }

    private void onLoadComplete(
            int operation,
            List<ImageItem> loadedItems,
            int failureCount,
            int duplicateCount,
            boolean replace,
            int desiredActive,
            boolean userInitiated) {
        if (!alive || operation != generation) {
            return;
        }
        if (loadedItems.isEmpty()) {
            leaveBusy();
            if (items.isEmpty()) {
                clearSavedState();
                showInitialState();
                cleanupOrphanPhotos();
                if (userInitiated) {
                    toast(duplicateCount > 0 && failureCount == 0
                            ? getString(R.string.duplicate_images_toast)
                            : getString(R.string.decode_failed));
                } else if (replace) {
                    toast(R.string.restore_failed_toast);
                }
            } else if (userInitiated) {
                toast(duplicateCount > 0 && failureCount == 0
                        ? getString(R.string.duplicate_images_toast)
                        : getString(R.string.decode_failed));
            }
            handlePendingToolboxPick();
            return;
        }

        int oldCount = items.size();
        if (replace) {
            items.clear();
            items.addAll(loadedItems);
            activeIndex = Math.max(0, Math.min(desiredActive, items.size() - 1));
        } else {
            items.addAll(loadedItems);
            activeIndex = Math.min(oldCount, items.size() - 1);
        }
        deleteRevealed = false;
        showResultState();
        rebuildPager();
        rebuildThumbnails();
        leaveBusy();
        persistState();
        updateHomeState();
        cleanupOrphanPhotos();
        if (failureCount > 0) {
            toast(getString(R.string.some_failed_toast, failureCount));
        } else if (duplicateCount > 0 && userInitiated) {
            toast(R.string.duplicate_images_toast);
        }
        handlePendingToolboxPick();
    }

    /** 进程重建后从工具箱带回的“色卡取色”请求：等恢复加载结束后再决定进结果页还是去选图。 */
    private void handlePendingToolboxPick() {
        if (!pendingToolboxPick) {
            return;
        }
        pendingToolboxPick = false;
        if (!busy && items.isEmpty()) {
            openPicker();
        }
    }

    private void rebuildPager() {
        if (items.isEmpty()) {
            return;
        }
        activeIndex = Math.max(0, Math.min(activeIndex, items.size() - 1));
        final int target = activeIndex;
        pagerRebuilding = true;
        pagerAdapter = new ImagePagerAdapter();
        pager.setAdapter(pagerAdapter);
        pickerPagerAdapter = new PickerPagerAdapter();
        pickerPager.setAdapter(pickerPagerAdapter);
        pickerPager.setUserInputEnabled(true);
        pager.post(() -> {
            if (!alive) {
                return;
            }
            pager.setCurrentItem(target, false);
            pickerPager.setCurrentItem(target, false);
            pager.postOnAnimation(() -> pagerRebuilding = false);
        });
    }

    private void updatePagerImageMaxHeight() {
        if (pager.getHeight() <= 0
                || pager.getVisibility() != View.VISIBLE
                || resultView.getVisibility() != View.VISIBLE) {
            return;
        }
        int maxHeight = Math.max(dp(140), pager.getHeight() - dp(198));
        if (maxHeight == pagerImageMaxHeight) {
            return;
        }
        pagerImageMaxHeight = maxHeight;
        if (pagerAdapter != null) {
            pagerAdapter.setImageMaxHeight(maxHeight);
        }
    }

    private void rebuildThumbnails() {
        thumbnailRow.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < items.size(); i++) {
            final int index = i;
            View thumbnail = inflater.inflate(R.layout.item_thumbnail, thumbnailRow, false);
            LinearLayout.LayoutParams layoutParams =
                    (LinearLayout.LayoutParams) thumbnail.getLayoutParams();
            layoutParams.setMarginEnd(dp(8));
            thumbnail.setLayoutParams(layoutParams);
            thumbnail.setContentDescription(getString(R.string.image_number_format, index + 1));
            ImageView image = thumbnail.findViewById(R.id.thumbImage);
            image.setClipToOutline(true);
            image.setImageBitmap(items.get(i).thumbnail);
            View delete = thumbnail.findViewById(R.id.thumbDelete);
            delete.setContentDescription(getString(
                    R.string.remove_image_number_format, index + 1));
            thumbnail.setOnClickListener(view -> selectPage(index));
            delete.setOnClickListener(view -> removeItem(index));
            thumbnailRow.addView(thumbnail);
        }

        View add = inflater.inflate(R.layout.item_add_tile, thumbnailRow, false);
        add.setOnClickListener(view -> openPicker());
        thumbnailRow.addView(add);
        updateThumbnailSelection();
        scrollActiveThumbIntoView();
    }

    private void updateThumbnailSelection() {
        for (int i = 0; i < items.size(); i++) {
            View thumbnail = thumbnailRow.getChildAt(i);
            if (thumbnail == null) {
                continue;
            }
            boolean active = i == activeIndex;
            View ring = thumbnail.findViewById(R.id.thumbRing);
            View delete = thumbnail.findViewById(R.id.thumbDelete);
            ring.setVisibility(active ? View.VISIBLE : View.GONE);
            delete.setVisibility(active && deleteRevealed ? View.VISIBLE : View.GONE);
        }
    }

    private void scrollActiveThumbIntoView() {
        if (activeIndex < 0 || activeIndex >= items.size()) {
            return;
        }
        final View target = thumbnailRow.getChildAt(activeIndex);
        if (target == null) {
            return;
        }
        thumbnailScroll.post(() -> {
            if (!alive) {
                return;
            }
            int scrollX = target.getLeft()
                    - (thumbnailScroll.getWidth() - target.getWidth()) / 2;
            thumbnailScroll.smoothScrollTo(Math.max(0, scrollX), 0);
        });
    }

    private void selectPage(int index) {
        if (busy || index < 0 || index >= items.size()) {
            return;
        }
        deleteRevealed = true;
        if (activeIndex == index) {
            updateThumbnailSelection();
            return;
        }
        activeIndex = index;
        updateThumbnailSelection();
        scrollActiveThumbIntoView();
        if (paletteMode) {
            pager.setCurrentItem(index, true);
        } else {
            pager.setCurrentItem(index, false);
            if (pickerPager.getAdapter() != null) {
                pickerPager.setCurrentItem(index, true);
            }
        }
        persistState();
    }

    private void removeItem(int index) {
        if (busy || index < 0 || index >= items.size()) {
            return;
        }
        ImageItem removed = items.remove(index);
        // 移除照片时同步删掉它的本地副本；下面的孤儿清理会兜底清掉任何残留文件。
        deleteLocalPhoto(removed.key);
        deleteRevealed = false;
        if (items.isEmpty()) {
            activeIndex = 0;
            clearSavedState();
            showInitialState();
            cleanupOrphanPhotos();
            return;
        }
        if (activeIndex > index) {
            activeIndex--;
        }
        if (activeIndex >= items.size()) {
            activeIndex = items.size() - 1;
        }
        rebuildPager();
        rebuildThumbnails();
        persistState();
        cleanupOrphanPhotos();
    }

    private ImageItem activeItem() {
        if (activeIndex < 0 || activeIndex >= items.size()) {
            return null;
        }
        return items.get(activeIndex);
    }

    private void showInitialState() {
        resetToPaletteMode();
        resultView.setVisibility(View.GONE);
        emptyScroll.setVisibility(View.VISIBLE);
        deleteRevealed = false;
        pagerRebuilding = true;
        pagerAdapter = null;
        if (pager.getAdapter() != null) {
            pager.setAdapter(null);
        }
        pickerPagerAdapter = null;
        if (pickerPager.getAdapter() != null) {
            pickerPager.setAdapter(null);
        }
        pickerPager.setUserInputEnabled(true);
        pager.postOnAnimation(() -> pagerRebuilding = false);
        thumbnailRow.removeAllViews();
        emptyScroll.post(() -> {
            if (alive) {
                emptyScroll.scrollTo(0, 0);
            }
        });
        updateHomeState();
    }

    private void showResultState() {
        emptyScroll.setVisibility(View.GONE);
        resultView.setVisibility(View.VISIBLE);
    }

    private void persistState() {
        if (items.isEmpty()) {
            clearSavedState();
            return;
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(items.get(i).key);
        }
        prefs.edit()
                .putString(KEY_SOURCES, builder.toString())
                .putInt(KEY_ACTIVE_INDEX, activeIndex)
                .remove(LEGACY_KEY_LAST_SOURCE)
                .apply();
    }

    private void clearSavedState() {
        prefs.edit()
                .remove(KEY_SOURCES)
                .remove(KEY_ACTIVE_INDEX)
                .remove(LEGACY_KEY_LAST_SOURCE)
                .apply();
    }

    /** 每次打开照片选择器都允许最多选 9 张；已有照片数量不会缩减可选张数，也不会阻止继续添加。 */
    private void openPicker() {
        if (busy) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            openSystemPhotoPicker(PICK_BATCH_LIMIT);
            return;
        }
        openDocumentPicker();
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private void openSystemPhotoPicker(int maxPick) {
        Intent photoPicker = new Intent(MediaStore.ACTION_PICK_IMAGES);
        photoPicker.setType("image/*");
        photoPicker.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, maxPick);
        try {
            startActivityForResult(photoPicker, REQUEST_PICK_IMAGES);
        } catch (ActivityNotFoundException ignored) {
            openDocumentPicker();
        }
    }

    private void openDocumentPicker() {
        Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        fallback.addCategory(Intent.CATEGORY_OPENABLE);
        fallback.setType("image/*");
        fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(fallback, REQUEST_PICK_IMAGES);
        } catch (ActivityNotFoundException error) {
            toast(R.string.open_failed);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_TOOLBOX) {
            if (resultCode == RESULT_OK && data != null
                    && ToolboxActivity.ACTION_OPEN_PICK.equals(
                            data.getStringExtra(ToolboxActivity.EXTRA_ACTION))) {
                handleOpenPickFromToolbox();
            }
            return;
        }
        if (requestCode != REQUEST_PICK_IMAGES || resultCode != RESULT_OK || data == null) {
            return;
        }

        List<String> keys = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) {
                    persistReadPermission(uri);
                    String key = uri.toString();
                    if (seen.add(key)) {
                        keys.add(key);
                    }
                }
            }
        }
        if (keys.isEmpty()) {
            Uri uri = data.getData();
            if (uri != null) {
                persistReadPermission(uri);
                keys.add(uri.toString());
            }
        }
        if (!keys.isEmpty()) {
            // 新选择的照片先复制到本地持久化存储，再追加到现有列表（不会覆盖旧照片）。
            loadKeys(keys, false, 0, true, true);
        }
    }

    private void persistReadPermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException | IllegalArgumentException ignored) {
            // 有些相册提供方只授予本次会话的临时读取权限。
        }
    }

    private void saveCard() {
        ImageItem item = activeItem();
        if (busy || item == null) {
            return;
        }
        final Bitmap source = item.bitmap;
        final int[] colors = item.colors.clone();
        final int swatchShape = ExportSettings.getSwatchShape(this);
        busy = true;
        final int operation = ++generation;
        showBusy(R.string.loading_card);

        ioExecutor.execute(() -> {
            Bitmap card = null;
            try {
                card = CardRenderer.render(source, colors, swatchShape);
                saveToGallery(card);
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    toast(R.string.save_success);
                });
            } catch (Throwable error) {
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    toast(R.string.save_failed);
                });
            } finally {
                if (card != null && !card.isRecycled()) {
                    card.recycle();
                }
            }
        });
    }

    private void saveToGallery(Bitmap card) throws IOException {
        Context context = getApplicationContext();
        ContentResolver resolver = context.getContentResolver();
        String name = "palettecard_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                + ".png";
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/" + PICTURE_FOLDER);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri item = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (item == null) {
            throw new IOException("MediaStore insert failed");
        }
        boolean success = false;
        try {
            try (OutputStream output = resolver.openOutputStream(item)) {
                if (output == null) {
                    throw new IOException("Cannot open Gallery output");
                }
                if (!card.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("PNG compression failed");
                }
            }
            ContentValues completed = new ContentValues();
            completed.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(item, completed, null, null);
            success = true;
        } finally {
            if (!success) {
                try {
                    resolver.delete(item, null, null);
                } catch (RuntimeException ignored) {
                    // 清理失败不覆盖原始异常。
                }
            }
        }
    }

    private void shareCard() {
        ImageItem item = activeItem();
        if (busy || item == null) {
            return;
        }
        final Bitmap source = item.bitmap;
        final int[] colors = item.colors.clone();
        final int swatchShape = ExportSettings.getSwatchShape(this);
        busy = true;
        final int operation = ++generation;
        showBusy(R.string.loading_card);

        ioExecutor.execute(() -> {
            Bitmap card = null;
            try {
                card = CardRenderer.render(source, colors, swatchShape);
                Context context = getApplicationContext();
                File directory = new File(context.getCacheDir(), "shared");
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("Cannot create share cache");
                }
                File file = new File(directory, "palettecard.png");
                try (FileOutputStream output = new FileOutputStream(file)) {
                    if (!card.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw new IOException("PNG compression failed");
                    }
                }
                Uri shareUri = FileProvider.getUriForFile(
                        context, context.getPackageName() + ".fileprovider", file);
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    launchShareSheet(shareUri);
                });
            } catch (Throwable error) {
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    toast(R.string.card_failed);
                });
            } finally {
                if (card != null && !card.isRecycled()) {
                    card.recycle();
                }
            }
        });
    }

    private void launchShareSheet(Uri shareUri) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("image/png");
        send.putExtra(Intent.EXTRA_STREAM, shareUri);
        send.setClipData(ClipData.newUri(
                getContentResolver(), getString(R.string.clip_label), shareUri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(send, getString(R.string.share_title)));
        } catch (ActivityNotFoundException error) {
            toast(R.string.open_failed);
        }
    }

    private void copyColor(int color) {
        String hex = PalettePainter.toHex(color);
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.clip_label), hex));
            toast(getString(R.string.copied_format, hex));
        }
    }

    private void copyAllColors(int[] colors) {
        if (colors == null || colors.length == 0) {
            return;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < colors.length; i++) {
            if (i > 0) {
                text.append('\n');
            }
            text.append(PalettePainter.toHex(colors[i]));
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.clip_label), text.toString()));
            toast(R.string.copied_all);
        }
    }

    private void showBusy(int messageRes) {
        loadingText.setText(messageRes);
        loadingOverlay.setVisibility(View.VISIBLE);
    }

    private void leaveBusy() {
        busy = false;
        loadingOverlay.setVisibility(View.GONE);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    // 轻提示改为应用内自绘：无图标、80% 墨色背景 + 白色文字，避免系统 Toast 自带的图标。
    private void toast(int messageRes) {
        showHint(getString(messageRes));
    }

    private void toast(String message) {
        showHint(message);
    }

    private void showHint(CharSequence message) {
        if (hintView == null || message == null) {
            return;
        }
        final int token = ++hintToken;
        hintView.animate().cancel();
        hintView.setText(message);
        hintView.setVisibility(View.VISIBLE);
        hintView.setAlpha(1f);
        hintView.announceForAccessibility(message);
        mainHandler.postDelayed(() -> {
            if (token != hintToken || hintView == null) {
                return;
            }
            hintView.animate()
                    .alpha(0f)
                    .setDuration(180)
                    .withEndAction(() -> {
                        if (token == hintToken && hintView != null) {
                            hintView.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }, 2000);
    }

    @Override
    protected void onDestroy() {
        alive = false;
        generation++;
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncImportedPhotos();
    }

    /**
     * 贴图浏览里“存入主色取色”会把新的本地照片直接追加到已保存的 sources；
     * 回到本页时把新增的 key 加载进来（不重新解码已有照片，也不会覆盖旧照片）。
     */
    private void syncImportedPhotos() {
        if (busy) {
            return;
        }
        List<String> saved = WeChatImageActions.readSavedKeys(prefs);
        if (saved.isEmpty()) {
            return;
        }
        Set<String> current = new HashSet<>();
        for (ImageItem item : items) {
            current.add(item.key);
        }
        List<String> missing = new ArrayList<>();
        for (String key : saved) {
            if (!current.contains(key)) {
                missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            loadKeys(missing, false, 0, false, false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (pickerPagerAdapter != null) {
            pickerPagerAdapter.cancelInteractions();
        }
    }

    private static final class ImageItem {
        final String key;
        final Bitmap bitmap;
        final Bitmap thumbnail;
        final int[] colors;
        int pickedColor = -1;

        ImageItem(String key, Bitmap bitmap, Bitmap thumbnail, int[] colors) {
            this.key = key;
            this.bitmap = bitmap;
            this.thumbnail = thumbnail;
            this.colors = colors;
        }
    }

    private final class ImagePagerAdapter
            extends RecyclerView.Adapter<ImagePagerAdapter.PageHolder> {

        private final List<PageHolder> attachedHolders = new ArrayList<>();

        @Override
        public PageHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_image_page, parent, false);
            return new PageHolder(view);
        }

        @Override
        public void onBindViewHolder(PageHolder holder, int position) {
            ImageItem item = items.get(position);
            holder.image.setMaxHeight(pagerImageMaxHeight);
            holder.image.setImageBitmap(item.bitmap);
            holder.image.setContentDescription(
                    getString(R.string.image_number_format, position + 1));
            holder.label.setText(getString(
                    R.string.palette_header_format, item.colors.length));
            holder.palette.setPalette(item.colors);
            holder.palette.setOnColorClickListener(
                    (index, color) -> copyColor(color));
            holder.palette.setOnColorLongClickListener(
                    (index, color) -> openColorScheme(color));
            holder.palette.setOnClickListener(view -> copyAllColors(item.colors));
            holder.image.setOnClickListener(view -> {
                if (!busy) {
                    deleteRevealed = true;
                    updateThumbnailSelection();
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public void onViewAttachedToWindow(PageHolder holder) {
            super.onViewAttachedToWindow(holder);
            if (!attachedHolders.contains(holder)) {
                attachedHolders.add(holder);
            }
        }

        @Override
        public void onViewDetachedFromWindow(PageHolder holder) {
            super.onViewDetachedFromWindow(holder);
            attachedHolders.remove(holder);
        }

        @Override
        public void onViewRecycled(PageHolder holder) {
            super.onViewRecycled(holder);
            attachedHolders.remove(holder);
        }

        void setImageMaxHeight(int maxHeight) {
            for (PageHolder holder : attachedHolders) {
                holder.image.setMaxHeight(maxHeight);
            }
        }

        final class PageHolder extends RecyclerView.ViewHolder {
            final AspectImageView image;
            final TextView label;
            final PaletteStripView palette;

            PageHolder(View itemView) {
                super(itemView);
                image = itemView.findViewById(R.id.pageImage);
                label = itemView.findViewById(R.id.pagePaletteLabel);
                palette = itemView.findViewById(R.id.pagePalette);
                image.setClipToOutline(true);
                image.setMaxHeight(pagerImageMaxHeight);
            }
        }
    }

    private final class PickerPagerAdapter
            extends RecyclerView.Adapter<PickerPagerAdapter.PickerPageHolder> {

        private final List<PickerPageHolder> attachedHolders = new ArrayList<>();

        @Override
        public PickerPageHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_picker_page, parent, false);
            return new PickerPageHolder(view);
        }

        @Override
        public void onBindViewHolder(PickerPageHolder holder, int position) {
            holder.bind(items.get(position));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public void onViewAttachedToWindow(PickerPageHolder holder) {
            super.onViewAttachedToWindow(holder);
            if (!attachedHolders.contains(holder)) {
                attachedHolders.add(holder);
            }
        }

        @Override
        public void onViewDetachedFromWindow(PickerPageHolder holder) {
            super.onViewDetachedFromWindow(holder);
            attachedHolders.remove(holder);
        }

        @Override
        public void onViewRecycled(PickerPageHolder holder) {
            super.onViewRecycled(holder);
            attachedHolders.remove(holder);
        }

        void resetInteractions() {
            for (PickerPageHolder holder : new ArrayList<>(attachedHolders)) {
                holder.image.resetTransform();
            }
            pickerPager.setUserInputEnabled(true);
        }

        void cancelInteractions() {
            for (PickerPageHolder holder : new ArrayList<>(attachedHolders)) {
                holder.image.cancelInteraction();
            }
        }

        final class PickerPageHolder extends RecyclerView.ViewHolder {
            final EyedropperImageView image;
            final View colorPreview;
            final ImageView previewIcon;
            final TextView colorHex;
            final TextView colorCopyHint;
            final GradientDrawable previewDrawable;
            ImageItem boundItem;

            PickerPageHolder(View itemView) {
                super(itemView);
                image = itemView.findViewById(R.id.pickerImage);
                colorPreview = itemView.findViewById(R.id.colorPreview);
                colorHex = itemView.findViewById(R.id.colorHex);
                colorCopyHint = itemView.findViewById(R.id.colorCopyHint);
                previewIcon = itemView.findViewById(R.id.previewIcon);

                previewDrawable = new GradientDrawable();
                previewDrawable.setShape(GradientDrawable.RECTANGLE);
                previewDrawable.setCornerRadius(dp(20));
                previewDrawable.setStroke(dp(1), 0x1F000000);
                colorPreview.setBackground(previewDrawable);

                image.setOnColorPickedListener(color -> {
                    if (boundItem == null) {
                        return;
                    }
                    color &= 0xFFFFFF;
                    if (color == boundItem.pickedColor) {
                        return;
                    }
                    boundItem.pickedColor = color;
                    showPickedColor(color);
                });
                image.setOnImageTapListener(this::onImageTap);
                image.setOnGestureLockListener(this::onGestureLockChanged);
                colorPreview.setOnClickListener(view -> onPreviewClick());
                colorPreview.setOnLongClickListener(view -> onPreviewLongClick());
            }

            void bind(ImageItem item) {
                boundItem = item;
                image.setBitmap(item.bitmap);
                image.setContentDescription(getString(R.string.eyedropper_image_desc));
                if (item.pickedColor >= 0) {
                    showPickedColor(item.pickedColor);
                } else {
                    showPlaceholder();
                }
            }

            private void onImageTap() {
                if (getBindingAdapterPosition() == activeIndex) {
                    revealDeleteForActive();
                }
            }

            private void onGestureLockChanged(boolean locked) {
                if (paletteMode || getBindingAdapterPosition() != activeIndex) {
                    return;
                }
                pickerPager.setUserInputEnabled(!locked);
            }

            private void onPreviewClick() {
                if (boundItem == null) {
                    return;
                }
                if (boundItem.pickedColor < 0) {
                    toast(R.string.color_pick_first);
                    return;
                }
                copyColor(boundItem.pickedColor);
            }

            private boolean onPreviewLongClick() {
                if (busy) {
                    return true;
                }
                if (boundItem == null || boundItem.pickedColor < 0) {
                    toast(R.string.color_pick_first);
                    return true;
                }
                openColorScheme(boundItem.pickedColor);
                return true;
            }

            private void showPlaceholder() {
                previewDrawable.setColor(getColor(R.color.chip_bg));
                previewIcon.setImageTintList(
                        ColorStateList.valueOf(getColor(R.color.ink_soft)));
                colorHex.setText(R.string.eyedropper_placeholder);
                colorHex.setTextColor(getColor(R.color.ink_soft));
                colorCopyHint.setText(R.string.eyedropper_gesture_hint);
                colorCopyHint.setTextColor(getColor(R.color.muted));
                colorCopyHint.setAlpha(1f);
                colorPreview.setContentDescription(
                        getString(R.string.color_preview_desc_placeholder));
            }

            private void showPickedColor(int color) {
                previewDrawable.setColor(0xFF000000 | color);
                int labelColor = PalettePainter.labelColor(color);
                previewIcon.setImageTintList(ColorStateList.valueOf(labelColor));
                String hex = PalettePainter.toHex(color);
                colorHex.setText(hex);
                colorHex.setTextColor(labelColor);
                colorCopyHint.setText(R.string.color_copy_hint);
                colorCopyHint.setTextColor(labelColor);
                colorCopyHint.setAlpha(0.8f);
                colorPreview.setContentDescription(
                        getString(R.string.color_preview_desc_format, hex));
            }
        }
    }
}
