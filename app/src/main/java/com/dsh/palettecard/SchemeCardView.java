package com.dsh.palettecard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 一个配色方案卡片：编号 + 英文名、标题、说明、方案颜色、微调滑块。
 * 参数对象由 Activity 持有，滑块变化直接写回，导出时读取同一份参数。
 */
@SuppressLint({"ViewConstructor", "ClickableViewAccessibility"})
public class SchemeCardView extends LinearLayout {

    public interface OnColorClickListener {
        void onColorClick(int color);
    }

    private static final int KIND_HUE_OFFSET = 0;
    private static final int KIND_ANGLE = 1;
    private static final int KIND_SATURATION = 2;
    private static final int KIND_LIGHTNESS = 3;
    private static final int KIND_DARK_L = 4;
    private static final int KIND_LIGHT_L = 5;

    private static final int[] TITLE_IDS = {
            R.string.scheme_tints_title,
            R.string.scheme_complementary_title,
            R.string.scheme_analogous_title,
            R.string.scheme_triadic_title,
            R.string.scheme_split_title,
            R.string.scheme_tetradic_title
    };
    private static final int[] ENGLISH_IDS = {
            R.string.scheme_tints_en,
            R.string.scheme_complementary_en,
            R.string.scheme_analogous_en,
            R.string.scheme_triadic_en,
            R.string.scheme_split_en,
            R.string.scheme_tetradic_en
    };
    private static final int[] DESCRIPTION_IDS = {
            R.string.scheme_tints_desc,
            R.string.scheme_complementary_desc,
            R.string.scheme_analogous_desc,
            R.string.scheme_triadic_desc,
            R.string.scheme_split_desc,
            R.string.scheme_tetradic_desc
    };

    private final int scheme;
    private final OnColorClickListener colorClickListener;
    private final List<SliderRow> sliderRows = new ArrayList<>();
    private final List<ColorSwatchView> swatches = new ArrayList<>();
    private final TextView warningView;
    private final float density;

    private LinearLayout swatchGrid;
    private LinearLayout slidersContainer;
    private TextView indexChip;
    private GradientDrawable indexChipBg;
    private TextView titleView;
    private TextView descriptionView;
    private TextView unsupportedView;
    private ColorSchemeEngine.Params params;
    private int baseColor;
    private boolean updating;

    public SchemeCardView(
            Context context, int scheme, OnColorClickListener colorClickListener) {
        super(context);
        this.scheme = scheme;
        this.colorClickListener = colorClickListener;
        density = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.bg_card);
        setPadding(dp(16), dp(16), dp(16), dp(14));
        setElevation(dp(8));
        setOutlineSpotShadowColor(color(R.color.shadow_warm));
        setOutlineAmbientShadowColor(color(R.color.shadow_soft));

        buildHeader();
        buildSwatches();
        buildSliders();

        warningView = new TextView(context);
        warningView.setText(R.string.scheme_warning_achromatic);
        warningView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        warningView.setTextColor(color(R.color.warning));
        warningView.setIncludeFontPadding(false);
        warningView.setLineSpacing(dp(2), 1f);
        warningView.setBackgroundResource(R.drawable.bg_warning_chip);
        warningView.setPadding(dp(10), dp(8), dp(10), dp(8));
        warningView.setVisibility(GONE);
        LinearLayout.LayoutParams warningParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        warningParams.topMargin = dp(8);
        addView(warningView, warningParams);

        unsupportedView = new TextView(context);
        unsupportedView.setText(R.string.scheme_unsupported);
        unsupportedView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        unsupportedView.setTextColor(color(R.color.muted));
        unsupportedView.setGravity(Gravity.CENTER);
        unsupportedView.setIncludeFontPadding(false);
        unsupportedView.setLineSpacing(dp(4), 1f);
        unsupportedView.setPadding(0, dp(26), 0, dp(18));
        Drawable info = getResources().getDrawable(R.drawable.ic_info, context.getTheme()).mutate();
        info.setTint(color(R.color.muted_light));
        unsupportedView.setCompoundDrawablesRelativeWithIntrinsicBounds(null, info, null, null);
        unsupportedView.setCompoundDrawablePadding(dp(10));
        unsupportedView.setVisibility(GONE);
        addView(unsupportedView, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void buildHeader() {
        Context context = getContext();
        LinearLayout overlineRow = new LinearLayout(context);
        overlineRow.setOrientation(HORIZONTAL);
        overlineRow.setGravity(Gravity.CENTER_VERTICAL);

        indexChip = new TextView(context);
        indexChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        indexChip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        indexChip.setGravity(Gravity.CENTER);
        indexChip.setIncludeFontPadding(false);
        indexChip.setLetterSpacing(0.06f);
        indexChipBg = new GradientDrawable();
        indexChipBg.setShape(GradientDrawable.RECTANGLE);
        indexChipBg.setCornerRadius(dp(7));
        indexChip.setBackground(indexChipBg);
        overlineRow.addView(indexChip, new LinearLayout.LayoutParams(dp(28), dp(19)));

        TextView overlineView = new TextView(context);
        overlineView.setText(ENGLISH_IDS[scheme]);
        overlineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        overlineView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        overlineView.setLetterSpacing(0.12f);
        overlineView.setTextColor(color(R.color.muted));
        overlineView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams overlineParams = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        overlineParams.leftMargin = dp(8);
        overlineRow.addView(overlineView, overlineParams);
        addView(overlineRow, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        titleView = new TextView(context);
        titleView.setText(TITLE_IDS[scheme]);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        titleView.setTextColor(color(R.color.ink));
        titleView.setTypeface(Typeface.create("serif", Typeface.BOLD));
        titleView.setIncludeFontPadding(false);
        titleView.setLetterSpacing(0.01f);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(9);
        addView(titleView, titleParams);

        descriptionView = new TextView(context);
        descriptionView.setText(DESCRIPTION_IDS[scheme]);
        descriptionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        descriptionView.setTextColor(color(R.color.muted));
        descriptionView.setLineSpacing(dp(2), 1f);
        descriptionView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        descParams.topMargin = dp(5);
        addView(descriptionView, descParams);
    }

    private void buildSwatches() {
        Context context = getContext();
        swatchGrid = new LinearLayout(context);
        swatchGrid.setOrientation(VERTICAL);
        swatchGrid.setPadding(dp(2), dp(10), dp(2), dp(2));
        int count = swatchCount(scheme);
        int columns = scheme == ColorSchemeEngine.TINTS_SHADES ? 3 : count;
        int index = 0;
        while (index < count) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(HORIZONTAL);
            for (int column = 0; column < columns; column++) {
                if (index < count) {
                    ColorSwatchView swatch = new ColorSwatchView(context);
                    swatch.setColor(0xFF808080);
                    swatch.setOnClickListener(view ->
                            colorClickListener.onColorClick(swatch.getColor()));
                    LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(
                            0, dp(64), 1f);
                    row.addView(swatch, swatchParams);
                    swatches.add(swatch);
                    index++;
                } else {
                    Space space = new Space(context);
                    row.addView(space, new LinearLayout.LayoutParams(0, 1, 1f));
                }
            }
            swatchGrid.addView(row, new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        addView(swatchGrid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void buildSliders() {
        Context context = getContext();
        slidersContainer = new LinearLayout(context);
        slidersContainer.setOrientation(VERTICAL);

        TextView tuneLabel = new TextView(context);
        tuneLabel.setText(R.string.scheme_tune_overline);
        tuneLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tuneLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tuneLabel.setLetterSpacing(0.14f);
        tuneLabel.setTextColor(color(R.color.muted));
        tuneLabel.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tuneParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tuneParams.topMargin = dp(12);
        slidersContainer.addView(tuneLabel, tuneParams);

        addSlider(R.string.scheme_slider_hue, -180, 180, KIND_HUE_OFFSET);
        if (scheme == ColorSchemeEngine.TINTS_SHADES) {
            addSlider(R.string.scheme_slider_dark_l, 10, 45, KIND_DARK_L);
            addSlider(R.string.scheme_slider_light_l, 55, 95, KIND_LIGHT_L);
            addSlider(R.string.scheme_slider_saturation, 0, 100, KIND_SATURATION);
        } else {
            switch (scheme) {
                case ColorSchemeEngine.COMPLEMENTARY:
                    addSlider(R.string.scheme_slider_complement_angle, 150, 210, KIND_ANGLE);
                    break;
                case ColorSchemeEngine.ANALOGOUS:
                    addSlider(R.string.scheme_slider_analogous_angle, 15, 60, KIND_ANGLE);
                    break;
                case ColorSchemeEngine.TRIADIC:
                    addSlider(R.string.scheme_slider_triadic_angle, 90, 150, KIND_ANGLE);
                    break;
                case ColorSchemeEngine.SPLIT_COMPLEMENTARY:
                    addSlider(R.string.scheme_slider_split_angle, 10, 60, KIND_ANGLE);
                    break;
                case ColorSchemeEngine.TETRADIC:
                    addSlider(R.string.scheme_slider_tetradic_angle, 60, 100, KIND_ANGLE);
                    break;
                default:
                    break;
            }
            addSlider(R.string.scheme_slider_saturation, 0, 100, KIND_SATURATION);
            addSlider(R.string.scheme_slider_lightness, 0, 100, KIND_LIGHTNESS);
        }
        addResetButton(context);
        addView(slidersContainer, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void addSlider(int labelRes, int min, int max, final int kind) {
        Context context = getContext();
        final SliderRow row = new SliderRow();
        row.kind = kind;
        row.min = min;
        row.max = max;

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(context);
        label.setText(labelRes);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        label.setTextColor(color(R.color.ink_soft));
        label.setIncludeFontPadding(false);
        container.addView(label, new LinearLayout.LayoutParams(dp(60), LayoutParams.WRAP_CONTENT));

        SeekBar seekBar = new SeekBar(context);
        seekBar.setMax(max - min);
        seekBar.setContentDescription(context.getString(labelRes));
        seekBar.setProgressDrawable(context.getResources().getDrawable(
                R.drawable.seek_track, context.getTheme()));
        seekBar.setThumb(context.getResources().getDrawable(
                R.drawable.seek_thumb, context.getTheme()));
        seekBar.setSplitTrack(false);
        seekBar.setPadding(dp(12), 0, dp(12), 0);
        seekBar.setOnTouchListener((view, event) -> {
            view.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
        container.addView(seekBar, new LinearLayout.LayoutParams(0, dp(42), 1f));

        TextView value = new TextView(context);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setTextColor(color(R.color.ink_soft));
        value.setIncludeFontPadding(false);
        value.setGravity(Gravity.CENTER);
        value.setBackgroundResource(R.drawable.bg_value_chip);
        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(dp(50), dp(26));
        valueParams.leftMargin = dp(4);
        container.addView(value, valueParams);

        row.bar = seekBar;
        row.valueView = value;
        row.label = label;
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (updating || params == null) {
                    return;
                }
                applySlidersToParams();
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        sliderRows.add(row);
        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        containerParams.topMargin = dp(3);
        slidersContainer.addView(container, containerParams);
    }

    private void addResetButton(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.END);

        TextView reset = new TextView(context);
        reset.setText(R.string.scheme_reset);
        reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        reset.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        reset.setTextColor(color(R.color.ink_soft));
        reset.setIncludeFontPadding(false);
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(dp(14), 0, dp(16), 0);
        Drawable icon = getResources().getDrawable(R.drawable.ic_reset, context.getTheme()).mutate();
        icon.setTint(color(R.color.ink_soft));
        reset.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        reset.setCompoundDrawablePadding(dp(5));
        reset.setBackgroundResource(R.drawable.bg_reset_button);
        reset.setClickable(true);
        reset.setFocusable(true);
        reset.setOnClickListener(view -> resetAdjustments());
        row.addView(reset, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(36)));

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(6);
        slidersContainer.addView(row, rowParams);
    }

    private void resetAdjustments() {
        if (params == null) {
            return;
        }
        ColorSchemeEngine.resetParams(scheme, baseColor, params);
        bind(baseColor, params);
    }

    public void bind(int baseColor, ColorSchemeEngine.Params params) {
        this.baseColor = baseColor & 0xFFFFFF;
        this.params = params;
        indexChipBg.setColor(0xFF000000 | this.baseColor);
        indexChip.setTextColor(PalettePainter.labelColor(this.baseColor));
        indexChip.setText(String.format(Locale.US, "%02d", scheme + 1));

        boolean unsupported = scheme != ColorSchemeEngine.TINTS_SHADES
                && ColorSchemeEngine.isPureBlackOrWhite(this.baseColor);
        if (unsupported) {
            setBackgroundResource(R.drawable.bg_card_disabled);
            indexChip.setAlpha(0.55f);
            titleView.setAlpha(0.55f);
            descriptionView.setAlpha(0.55f);
            swatchGrid.setVisibility(GONE);
            slidersContainer.setVisibility(GONE);
            warningView.setVisibility(GONE);
            unsupportedView.setVisibility(VISIBLE);
            return;
        }
        setBackgroundResource(R.drawable.bg_card);
        indexChip.setAlpha(1f);
        titleView.setAlpha(1f);
        descriptionView.setAlpha(1f);
        swatchGrid.setVisibility(VISIBLE);
        slidersContainer.setVisibility(VISIBLE);
        unsupportedView.setVisibility(GONE);
        updating = true;
        for (SliderRow row : sliderRows) {
            row.bar.setProgress(progressFor(row));
        }
        updating = false;
        for (SliderRow row : sliderRows) {
            updateValueText(row);
        }
        refreshSwatches();
    }

    private int progressFor(SliderRow row) {
        double value;
        switch (row.kind) {
            case KIND_HUE_OFFSET:
                value = params.hueOffset;
                break;
            case KIND_ANGLE:
                value = params.angle;
                break;
            case KIND_SATURATION:
                value = params.saturation * 100.0;
                break;
            case KIND_LIGHTNESS:
                value = params.lightness * 100.0;
                break;
            case KIND_DARK_L:
                value = params.darkL * 100.0;
                break;
            case KIND_LIGHT_L:
                value = params.lightL * 100.0;
                break;
            default:
                value = row.min;
                break;
        }
        int progress = (int) Math.round(value) - row.min;
        return Math.max(0, Math.min(row.max - row.min, progress));
    }

    private void applySlidersToParams() {
        for (SliderRow row : sliderRows) {
            int actual = row.min + row.bar.getProgress();
            switch (row.kind) {
                case KIND_HUE_OFFSET:
                    params.hueOffset = actual;
                    break;
                case KIND_ANGLE:
                    params.angle = actual;
                    break;
                case KIND_SATURATION:
                    params.saturation = actual / 100.0;
                    break;
                case KIND_LIGHTNESS:
                    params.lightness = actual / 100.0;
                    break;
                case KIND_DARK_L:
                    params.darkL = actual / 100.0;
                    break;
                case KIND_LIGHT_L:
                    params.lightL = actual / 100.0;
                    break;
                default:
                    break;
            }
            updateValueText(row);
        }
        refreshSwatches();
    }

    private void updateValueText(SliderRow row) {
        int actual = row.min + row.bar.getProgress();
        switch (row.kind) {
            case KIND_HUE_OFFSET:
                row.valueView.setText(getContext().getString(
                        R.string.scheme_signed_degrees_format, actual));
                break;
            case KIND_ANGLE:
                row.valueView.setText(getContext().getString(
                        R.string.scheme_degrees_format, actual));
                break;
            default:
                row.valueView.setText(getContext().getString(
                        R.string.scheme_percent_format, actual));
                break;
        }
    }

    private void refreshSwatches() {
        if (params == null) {
            return;
        }
        int[] colors = ColorSchemeEngine.generate(scheme, baseColor, params);
        boolean degenerate = true;
        for (int i = 0; i < colors.length; i++) {
            if (i < swatches.size()) {
                swatches.get(i).setColor(colors[i]);
            }
            if (scheme != ColorSchemeEngine.TINTS_SHADES && colors[i] != colors[0]) {
                degenerate = false;
            }
        }
        if (scheme == ColorSchemeEngine.TINTS_SHADES || colors.length == 0) {
            degenerate = false;
        }
        warningView.setVisibility(degenerate ? VISIBLE : GONE);
    }

    private static int swatchCount(int scheme) {
        switch (scheme) {
            case ColorSchemeEngine.TINTS_SHADES:
                return ColorSchemeEngine.TINTS_COUNT;
            case ColorSchemeEngine.COMPLEMENTARY:
                return 2;
            case ColorSchemeEngine.ANALOGOUS:
            case ColorSchemeEngine.TRIADIC:
            case ColorSchemeEngine.SPLIT_COMPLEMENTARY:
                return 3;
            case ColorSchemeEngine.TETRADIC:
                return 4;
            default:
                return 0;
        }
    }

    private int color(int colorRes) {
        return getResources().getColor(colorRes, getContext().getTheme());
    }

    private int dp(int value) {
        return Math.round(value * density);
    }

    private static final class SliderRow {
        int kind;
        int min;
        int max;
        SeekBar bar;
        TextView label;
        TextView valueView;
    }
}
