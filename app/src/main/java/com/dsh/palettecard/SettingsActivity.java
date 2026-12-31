package com.dsh.palettecard;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * 设置页：导出设置（主色 / 方案色块形状：圆形 / 小圆角方形）与应用信息。
 * 选择即时写入偏好，之后保存或分享色卡时生效。
 */
public class SettingsActivity extends Activity {

    private View optionCircle;
    private View optionRounded;
    private View radioCircle;
    private View radioRounded;
    private ImageView checkCircle;
    private ImageView checkRounded;
    private TextView labelCircle;
    private TextView labelRounded;
    private TextView versionText;
    private SwatchShapePreviewView previewCircle;
    private SwatchShapePreviewView previewRounded;

    private int swatchShape;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        applySystemBars();
        swatchShape = ExportSettings.getSwatchShape(this);
        bindViews();
        configureViews();
        refreshShapeUi();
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
        optionCircle = findViewById(R.id.optionCircle);
        optionRounded = findViewById(R.id.optionRounded);
        radioCircle = findViewById(R.id.radioCircle);
        radioRounded = findViewById(R.id.radioRounded);
        checkCircle = findViewById(R.id.checkCircle);
        checkRounded = findViewById(R.id.checkRounded);
        labelCircle = findViewById(R.id.labelCircle);
        labelRounded = findViewById(R.id.labelRounded);
        versionText = findViewById(R.id.versionText);
        previewCircle = findViewById(R.id.previewCircle);
        previewRounded = findViewById(R.id.previewRounded);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());

        previewCircle.setShape(ExportSettings.SHAPE_CIRCLE);
        previewRounded.setShape(ExportSettings.SHAPE_ROUNDED_SQUARE);

        optionCircle.setOnClickListener(view -> selectShape(ExportSettings.SHAPE_CIRCLE));
        optionRounded.setOnClickListener(view -> selectShape(ExportSettings.SHAPE_ROUNDED_SQUARE));

        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionText.setText(getString(R.string.settings_version_format, info.versionName));
        } catch (PackageManager.NameNotFoundException ignored) {
            versionText.setText(getString(R.string.settings_version_format, "0.3.4"));
            // 仅在读取包信息失败时使用的兜底文案。
        }
    }

    private void selectShape(int shape) {
        if (swatchShape == shape) {
            return;
        }
        swatchShape = shape;
        ExportSettings.setSwatchShape(this, shape);
        optionCircle.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        refreshShapeUi();
    }

    private void refreshShapeUi() {
        boolean rounded = swatchShape == ExportSettings.SHAPE_ROUNDED_SQUARE;
        int ink = getColor(R.color.ink_soft);
        int muted = getColor(R.color.muted);

        optionCircle.setSelected(!rounded);
        radioCircle.setSelected(!rounded);
        checkCircle.setVisibility(rounded ? View.INVISIBLE : View.VISIBLE);
        labelCircle.setTextColor(rounded ? muted : ink);

        optionRounded.setSelected(rounded);
        radioRounded.setSelected(rounded);
        checkRounded.setVisibility(rounded ? View.VISIBLE : View.INVISIBLE);
        labelRounded.setTextColor(rounded ? ink : muted);
    }
}
