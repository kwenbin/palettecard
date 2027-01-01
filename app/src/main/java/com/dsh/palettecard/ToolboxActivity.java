package com.dsh.palettecard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.Window;

/**
 * 工具箱：9 宫格工具入口。
 * 第 1 格“色卡取色”回到主页的色卡功能（有照片则直接恢复结果页，没有则打开选图）；
 * 第 2 格“配色方案”进入配色方案页；第 3 格“贴图浏览”进入微信贴图链接页；
 * 第 4 格“文章收藏”进入公众号文章离线收藏页；其余 5 格留白，作为后续工具的扩展位。
 */
public class ToolboxActivity extends Activity {

    public static final String EXTRA_ACTION = "toolbox_action";
    public static final String ACTION_OPEN_PICK = "open_pick";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_toolbox);
        applySystemBars();
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        findViewById(R.id.toolPalette).setOnClickListener(view -> openPaletteCard());
        findViewById(R.id.toolScheme).setOnClickListener(view -> openColorScheme());
        findViewById(R.id.toolArticle).setOnClickListener(view -> openWeChatLinks());
        findViewById(R.id.toolCollect).setOnClickListener(view -> openCollectedArticles());
    }

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.background));
        window.setNavigationBarColor(getColor(R.color.background));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    /** 把“色卡取色”交给 MainActivity 处理：已有照片就恢复结果页，否则打开选图。 */
    private void openPaletteCard() {
        if (isFinishing()) {
            return;
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_ACTION, ACTION_OPEN_PICK);
        setResult(RESULT_OK, data);
        finish();
    }

    private void openColorScheme() {
        if (!isFinishing()) {
            startActivity(new Intent(this, ColorSchemeActivity.class));
        }
    }

    private void openWeChatLinks() {
        if (!isFinishing()) {
            startActivity(new Intent(this, WeChatLinksActivity.class));
        }
    }

    private void openCollectedArticles() {
        if (!isFinishing()) {
            startActivity(new Intent(this, CollectedArticlesActivity.class));
        }
    }
}
