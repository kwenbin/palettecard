package com.dsh.palettecard;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 配色方案页：输入基础色、点颜色块打开 HSV 选择器，
 * 左右滑动六种方案卡片，并在卡片内用滑块微调。
 */
public class ColorSchemeActivity extends Activity {

    public static final String EXTRA_BASE_COLOR = "extra_base_color";

    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_SCHEME_COLOR = "scheme_base_color";
    private static final String PICTURE_FOLDER = "拾色卡";
    private static final int DEFAULT_COLOR = 0xD57FA7;
    private static final int SCHEME_COUNT = ColorSchemeEngine.SCHEME_COUNT;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ColorSchemeEngine.Params[] params =
            new ColorSchemeEngine.Params[SCHEME_COUNT];
    private final List<GradientDrawable> dotDrawables = new ArrayList<>();

    private SharedPreferences prefs;
    private EditText hexInput;
    private View colorSwatch;
    private GradientDrawable colorSwatchDrawable;
    private ViewPager2 pager;
    private SchemePagerAdapter pagerAdapter;
    private LinearLayout pageDots;
    private View loadingOverlay;
    private TextView loadingText;
    private TextView hintView;
    private View saveButton;
    private View shareButton;

    private int baseColor;
    private int currentIndex;
    private int generation;
    private int hintToken;
    private boolean updatingInput;
    private boolean busy;
    private volatile boolean alive = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_color_scheme);
        applySystemBars();
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        baseColor = resolveInitialColor();
        for (int i = 0; i < SCHEME_COUNT; i++) {
            params[i] = new ColorSchemeEngine.Params();
            ColorSchemeEngine.resetParams(i, baseColor, params[i]);
        }
        bindViews();
        configureViews();
        setupPager();
        setHexInput(ColorSchemeEngine.formatHex(baseColor));
        updateColorSwatch();
        hexInput.clearFocus();
        prefs.edit().putInt(KEY_SCHEME_COLOR, baseColor).apply();
    }

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.background));
        window.setNavigationBarColor(getColor(R.color.background));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private int resolveInitialColor() {
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra(EXTRA_BASE_COLOR)) {
            return intent.getIntExtra(EXTRA_BASE_COLOR, DEFAULT_COLOR) & 0xFFFFFF;
        }
        return prefs.getInt(KEY_SCHEME_COLOR, DEFAULT_COLOR) & 0xFFFFFF;
    }

    private void bindViews() {
        hexInput = findViewById(R.id.hexInput);
        colorSwatch = findViewById(R.id.colorSwatch);
        pager = findViewById(R.id.schemePager);
        pageDots = findViewById(R.id.pageDots);
        loadingOverlay = findViewById(R.id.loadingOverlay);
        loadingText = findViewById(R.id.loadingText);
        hintView = findViewById(R.id.hintView);
        saveButton = findViewById(R.id.saveButton);
        shareButton = findViewById(R.id.shareButton);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());

        colorSwatchDrawable = new GradientDrawable();
        colorSwatchDrawable.setShape(GradientDrawable.RECTANGLE);
        colorSwatchDrawable.setCornerRadius(dp(15));
        colorSwatchDrawable.setStroke(dp(1), 0x24000000);
        colorSwatch.setBackground(colorSwatchDrawable);
        colorSwatch.setElevation(dp(2));
        colorSwatch.setOutlineSpotShadowColor(getColor(R.color.shadow_soft));
        colorSwatch.setOutlineAmbientShadowColor(getColor(R.color.shadow_soft));
        colorSwatch.setOnClickListener(view -> showHsvPickerDialog());

        saveButton.setOnClickListener(view -> saveSchemeCard());
        shareButton.setOnClickListener(view -> shareSchemeCard());

        hexInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable editable) {
                if (updatingInput) {
                    return;
                }
                String raw = editable.toString();
                String stripped = raw.startsWith("#") ? raw.substring(1) : raw;
                if (stripped.length() != 6) {
                    return;
                }
                int parsed = ColorSchemeEngine.parseHexColor(raw);
                if (parsed >= 0 && (parsed & 0xFFFFFF) != baseColor) {
                    setBaseColor(parsed, false);
                }
            }
        });
        hexInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                applyHexInput();
                return true;
            }
            return false;
        });
        hexInput.setOnFocusChangeListener((view, hasFocus) -> {
            if (!hasFocus) {
                applyHexInput();
            }
        });
    }

    private void setupPager() {
        pager.setOffscreenPageLimit(1);
        pagerAdapter = new SchemePagerAdapter();
        pager.setAdapter(pagerAdapter);
        MainActivity.disableFocusHighlight(pager);
        pager.setCurrentItem(currentIndex, false);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (position >= 0 && position < SCHEME_COUNT) {
                    currentIndex = position;
                    updateDots();
                    updateActionButtons();
                }
            }
        });
        setupDots();
        updateDots();
        updateActionButtons();
    }

    private void setupDots() {
        pageDots.removeAllViews();
        dotDrawables.clear();
        for (int i = 0; i < SCHEME_COUNT; i++) {
            View dot = new View(this);
            GradientDrawable drawable = new GradientDrawable();
            drawable.setShape(GradientDrawable.RECTANGLE);
            drawable.setCornerRadius(dp(3));
            drawable.setColor(getColor(R.color.line_strong));
            dot.setBackground(drawable);
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(6), dp(6));
            dotParams.setMarginStart(dp(3));
            dotParams.setMarginEnd(dp(3));
            pageDots.addView(dot, dotParams);
            dotDrawables.add(drawable);
        }
    }

    private void updateDots() {
        for (int i = 0; i < dotDrawables.size(); i++) {
            boolean active = i == currentIndex;
            dotDrawables.get(i).setColor(
                    getColor(active ? R.color.ink : R.color.line_strong));
            View dot = pageDots.getChildAt(i);
            if (dot != null) {
                LinearLayout.LayoutParams dotParams =
                        (LinearLayout.LayoutParams) dot.getLayoutParams();
                int width = dp(active ? 20 : 6);
                if (dotParams.width != width) {
                    dotParams.width = width;
                    dot.setLayoutParams(dotParams);
                }
            }
        }
    }

    private void setHexInput(String text) {
        updatingInput = true;
        hexInput.setText(text);
        hexInput.setSelection(text.length());
        updatingInput = false;
    }

    private void applyHexInput() {
        String raw = hexInput.getText().toString();
        int parsed = ColorSchemeEngine.parseHexColor(raw);
        if (parsed < 0) {
            showHint(R.string.scheme_invalid_hex);
            setHexInput(ColorSchemeEngine.formatHex(baseColor));
            return;
        }
        hideKeyboard();
        hexInput.clearFocus();
        setHexInput(ColorSchemeEngine.formatHex(parsed));
        if ((parsed & 0xFFFFFF) != baseColor) {
            setBaseColor(parsed, false);
        } else {
            updateColorSwatch();
        }
    }

    private void setBaseColor(int color, boolean updateInput) {
        color &= 0xFFFFFF;
        boolean changed = color != baseColor;
        if (changed) {
            baseColor = color;
            for (int i = 0; i < SCHEME_COUNT; i++) {
                ColorSchemeEngine.resetParams(i, baseColor, params[i]);
            }
            if (pagerAdapter != null) {
                pagerAdapter.refreshAll();
            }
            prefs.edit().putInt(KEY_SCHEME_COLOR, baseColor).apply();
        }
        if (updateInput) {
            setHexInput(ColorSchemeEngine.formatHex(baseColor));
        }
        updateColorSwatch();
        updateActionButtons();
    }

    private boolean isSchemeUnsupported(int index) {
        return index != ColorSchemeEngine.TINTS_SHADES
                && ColorSchemeEngine.isPureBlackOrWhite(baseColor);
    }

    private void updateActionButtons() {
        boolean unsupported = isSchemeUnsupported(pager.getCurrentItem());
        saveButton.setAlpha(unsupported ? 0.35f : 1f);
        shareButton.setAlpha(unsupported ? 0.35f : 1f);
    }

    private void updateColorSwatch() {
        colorSwatchDrawable.setColor(0xFF000000 | baseColor);
        colorSwatch.setContentDescription(getString(
                R.string.scheme_current_color_desc,
                ColorSchemeEngine.formatHex(baseColor)));
    }

    private void hideKeyboard() {
        InputMethodManager manager =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(hexInput.getWindowToken(), 0);
        }
    }

    private void showHsvPickerDialog() {
        hideKeyboard();
        hexInput.clearFocus();
        HsvPickerDialog dialog = new HsvPickerDialog(baseColor);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            int width = Math.min(
                    getResources().getDisplayMetrics().widthPixels - dp(32), dp(360));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void copyColor(int rgb) {
        String hex = ColorSchemeEngine.formatHex(rgb);
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.clip_label), hex));
            showHint(getString(R.string.copied_format, hex));
        }
    }

    private void saveSchemeCard() {
        int index = pager.getCurrentItem();
        if (busy || index < 0 || index >= SCHEME_COUNT) {
            return;
        }
        if (isSchemeUnsupported(index)) {
            showHint(R.string.scheme_unsupported_hint);
            return;
        }
        final int[] colors = ColorSchemeEngine.generate(index, baseColor, params[index]);
        final int input = baseColor;
        final int swatchShape = ExportSettings.getSwatchShape(this);
        busy = true;
        final int operation = ++generation;
        showBusy(R.string.loading_card);

        ioExecutor.execute(() -> {
            Bitmap card = null;
            try {
                card = SchemeCardRenderer.render(input, colors, swatchShape);
                saveToGallery(card);
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    showHint(R.string.save_success);
                });
            } catch (Throwable error) {
                mainHandler.post(() -> {
                    if (!alive || operation != generation) {
                        return;
                    }
                    leaveBusy();
                    showHint(R.string.save_failed);
                });
            } finally {
                if (card != null && !card.isRecycled()) {
                    card.recycle();
                }
            }
        });
    }

    private void shareSchemeCard() {
        int index = pager.getCurrentItem();
        if (busy || index < 0 || index >= SCHEME_COUNT) {
            return;
        }
        if (isSchemeUnsupported(index)) {
            showHint(R.string.scheme_unsupported_hint);
            return;
        }
        final int[] colors = ColorSchemeEngine.generate(index, baseColor, params[index]);
        final int input = baseColor;
        final int swatchShape = ExportSettings.getSwatchShape(this);
        busy = true;
        final int operation = ++generation;
        showBusy(R.string.loading_card);

        ioExecutor.execute(() -> {
            Bitmap card = null;
            try {
                card = SchemeCardRenderer.render(input, colors, swatchShape);
                Context context = getApplicationContext();
                File directory = new File(context.getCacheDir(), "shared");
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("Cannot create share cache");
                }
                File file = new File(directory, "scheme_card.png");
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
                    showHint(R.string.card_failed);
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
            showHint(R.string.open_failed);
        }
    }

    private void saveToGallery(Bitmap card) throws IOException {
        Context context = getApplicationContext();
        ContentResolver resolver = context.getContentResolver();
        String name = "scheme_"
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

    private void showBusy(int messageRes) {
        loadingText.setText(messageRes);
        loadingOverlay.setVisibility(View.VISIBLE);
    }

    private void leaveBusy() {
        busy = false;
        loadingOverlay.setVisibility(View.GONE);
    }

    private void showHint(int messageRes) {
        showHint(getString(messageRes));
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

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    @Override
    protected void onDestroy() {
        alive = false;
        generation++;
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    /** HSV 色环 + S/V 方块 + 三个滑块的弹窗。 */
    private final class HsvPickerDialog extends Dialog {
        private final HSVColorWheelView wheel;
        private final SeekBar hueSlider;
        private final SeekBar satSlider;
        private final SeekBar valSlider;
        private final TextView hueValue;
        private final TextView satValue;
        private final TextView valValue;
        private final TextView hexText;
        private final View preview;
        private final GradientDrawable previewDrawable;
        private GradientDrawable satTrack;
        private GradientDrawable valTrack;

        private float hue;
        private float saturation;
        private float value;
        private boolean syncing;

        HsvPickerDialog(int initialColor) {
            super(ColorSchemeActivity.this);
            requestWindowFeature(Window.FEATURE_NO_TITLE);
            setContentView(R.layout.dialog_hsv_picker);
            Window dialogWindow = getWindow();
            if (dialogWindow != null) {
                dialogWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams attributes = dialogWindow.getAttributes();
                attributes.dimAmount = 0.45f;
                dialogWindow.setAttributes(attributes);
            }

            wheel = findViewById(R.id.hsvWheel);
            hueSlider = findViewById(R.id.hueSlider);
            satSlider = findViewById(R.id.satSlider);
            valSlider = findViewById(R.id.valSlider);
            hueValue = findViewById(R.id.hueValue);
            satValue = findViewById(R.id.satValue);
            valValue = findViewById(R.id.valValue);
            hexText = findViewById(R.id.dialogHex);
            preview = findViewById(R.id.dialogPreview);
            TextView cancelButton = findViewById(R.id.cancelButton);
            View confirmButton = findViewById(R.id.confirmButton);

            previewDrawable = new GradientDrawable();
            previewDrawable.setShape(GradientDrawable.OVAL);
            previewDrawable.setStroke(dp(1), getColor(R.color.line_strong));
            preview.setBackground(previewDrawable);

            // 色相滑轨使用整条彩虹渐变；饱和度、明度滑轨随当前颜色实时更新。
            hueSlider.setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            hueSlider.setBackground(new InsetDrawable(
                    makeTrack(new int[]{
                            0xFFFF5A5A, 0xFFFFA63D, 0xFFFFE36A, 0xFF6FD08C,
                            0xFF58CFE0, 0xFF5C8CF0, 0xFFA577F2, 0xFFF07CC0, 0xFFFF5A5A
                    }),
                    dp(11), dp(15), dp(11), dp(15)));
            hueSlider.setThumb(getResources().getDrawable(
                    R.drawable.seek_thumb_white, ColorSchemeActivity.this.getTheme()));
            hueSlider.setSplitTrack(false);
            hueSlider.setPadding(dp(11), 0, dp(11), 0);

            satTrack = makeTrack(new int[]{0xFF808080, 0xFFFF0000});
            valTrack = makeTrack(new int[]{0xFF000000, 0xFFFF0000});
            styleGradientSlider(satSlider, satTrack);
            styleGradientSlider(valSlider, valTrack);

            double[] hsv = ColorSchemeEngine.rgbToHsv(initialColor);
            hue = (float) hsv[0];
            saturation = (float) hsv[1];
            value = (float) hsv[2];
            hueSlider.setProgress(Math.round(hue));
            satSlider.setProgress(Math.round(saturation * 100f));
            valSlider.setProgress(Math.round(value * 100f));
            wheel.setHsv(hue, saturation, value);
            updateLabels();
            updatePreview();

            wheel.setOnHsvChangedListener((newHue, newSaturation, newValue) -> {
                if (syncing) {
                    return;
                }
                hue = newHue;
                saturation = newSaturation;
                value = newValue;
                syncSlidersFromState();
                updateLabels();
                updatePreview();
            });

            SeekBar.OnSeekBarChangeListener sliderListener =
                    new SeekBar.OnSeekBarChangeListener() {
                        @Override
                        public void onProgressChanged(
                                SeekBar seekBar, int progress, boolean fromUser) {
                            if (syncing) {
                                return;
                            }
                            if (seekBar == hueSlider) {
                                hue = progress;
                            } else if (seekBar == satSlider) {
                                saturation = progress / 100f;
                            } else if (seekBar == valSlider) {
                                value = progress / 100f;
                            }
                            wheel.setHsv(hue, saturation, value);
                            updateLabels();
                            updatePreview();
                        }

                        @Override
                        public void onStartTrackingTouch(SeekBar seekBar) {
                        }

                        @Override
                        public void onStopTrackingTouch(SeekBar seekBar) {
                        }
                    };
            hueSlider.setOnSeekBarChangeListener(sliderListener);
            satSlider.setOnSeekBarChangeListener(sliderListener);
            valSlider.setOnSeekBarChangeListener(sliderListener);

            cancelButton.setOnClickListener(view -> dismiss());
            confirmButton.setOnClickListener(view -> {
                setBaseColor(ColorSchemeEngine.hsvToRgb(hue, saturation, value), true);
                dismiss();
            });
        }

        private void syncSlidersFromState() {
            syncing = true;
            hueSlider.setProgress(Math.round(hue));
            satSlider.setProgress(Math.round(saturation * 100f));
            valSlider.setProgress(Math.round(value * 100f));
            syncing = false;
        }

        private void updateLabels() {
            hueValue.setText(getString(R.string.scheme_degrees_format, Math.round(hue)));
            satValue.setText(getString(
                    R.string.scheme_percent_format, Math.round(saturation * 100f)));
            valValue.setText(getString(
                    R.string.scheme_percent_format, Math.round(value * 100f)));
        }

        private void updatePreview() {
            int rgb = ColorSchemeEngine.hsvToRgb(hue, saturation, value);
            String hex = ColorSchemeEngine.formatHex(rgb);
            previewDrawable.setColor(0xFF000000 | rgb);
            hexText.setText(hex);
            preview.setContentDescription(getString(
                    R.string.color_picker_preview_desc, hex));
            if (satTrack != null) {
                satTrack.setColors(new int[]{
                        0xFF000000 | ColorSchemeEngine.hsvToRgb(hue, 0f, value),
                        0xFF000000 | ColorSchemeEngine.hsvToRgb(hue, 1f, value)
                });
            }
            if (valTrack != null) {
                valTrack.setColors(new int[]{
                        0xFF000000 | ColorSchemeEngine.hsvToRgb(hue, saturation, 0f),
                        0xFF000000 | ColorSchemeEngine.hsvToRgb(hue, saturation, 1f)
                });
            }
        }

        private GradientDrawable makeTrack(int[] colors) {
            GradientDrawable track = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT, colors);
            track.setShape(GradientDrawable.RECTANGLE);
            track.setCornerRadius(dp(5));
            track.setStroke(dp(1), 0x24000000);
            return track;
        }

        private void styleGradientSlider(SeekBar slider, GradientDrawable track) {
            slider.setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            slider.setBackground(new InsetDrawable(
                    track, dp(11), dp(15), dp(11), dp(15)));
            slider.setThumb(getResources().getDrawable(
                    R.drawable.seek_thumb_white, ColorSchemeActivity.this.getTheme()));
            slider.setSplitTrack(false);
            slider.setPadding(dp(11), 0, dp(11), 0);
        }
    }

    private final class SchemePagerAdapter
            extends RecyclerView.Adapter<SchemePagerAdapter.SchemePageHolder> {

        private final List<SchemePageHolder> holders = new ArrayList<>();

        @Override
        public int getItemViewType(int position) {
            return position;
        }

        @Override
        public SchemePageHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View page = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_scheme_page, parent, false);
            LinearLayout host = page.findViewById(R.id.schemeCardHost);
            SchemeCardView card = new SchemeCardView(
                    parent.getContext(), viewType, ColorSchemeActivity.this::copyColor);
            host.addView(card, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            SchemePageHolder holder = new SchemePageHolder(page, card, viewType);
            holders.add(holder);
            return holder;
        }

        @Override
        public void onBindViewHolder(SchemePageHolder holder, int position) {
            holder.card.bind(baseColor, params[holder.scheme]);
        }

        @Override
        public int getItemCount() {
            return SCHEME_COUNT;
        }

        void refreshAll() {
            for (int i = holders.size() - 1; i >= 0; i--) {
                SchemePageHolder holder = holders.get(i);
                holder.card.bind(baseColor, params[holder.scheme]);
            }
        }

        final class SchemePageHolder extends RecyclerView.ViewHolder {
            final SchemeCardView card;
            final int scheme;

            SchemePageHolder(View itemView, SchemeCardView card, int scheme) {
                super(itemView);
                this.card = card;
                this.scheme = scheme;
            }
        }
    }
}
