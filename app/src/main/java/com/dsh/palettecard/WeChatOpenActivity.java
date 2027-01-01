package com.dsh.palettecard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 微信链接的统一入口（外部 VIEW / 分享 SEND）：
 * 先查已有记录/缓存，没有则联网识别链接类型——公众号文章归入“文章收藏”并打开阅读页，
 * 图片贴归入“贴图浏览”并打开贴图页。
 */
public class WeChatOpenActivity extends Activity {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private View loadingState;
    private TextView loadingText;
    private View errorState;
    private TextView errorTitle;
    private TextView errorBody;
    private TextView retryButton;

    private String url;
    private boolean working;
    private int serial;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wechat_open);
        applySystemBars();
        loadingState = findViewById(R.id.loadingState);
        loadingText = findViewById(R.id.loadingText);
        errorState = findViewById(R.id.errorState);
        errorTitle = findViewById(R.id.errorTitle);
        errorBody = findViewById(R.id.errorBody);
        retryButton = findViewById(R.id.retryButton);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        retryButton.setOnClickListener(view -> routeOrDetect());
        resolveUrlFromIntent(getIntent());
        if (url == null) {
            showError(getString(R.string.open_error_invalid_title),
                    getString(R.string.open_error_invalid_body), false);
        } else {
            routeOrDetect();
        }
    }

    private void applySystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.background));
        window.setNavigationBarColor(getColor(R.color.background));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private void resolveUrlFromIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        String raw = null;
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            raw = intent.getData().toString();
        } else if (Intent.ACTION_SEND.equals(action)) {
            raw = intent.getStringExtra(Intent.EXTRA_TEXT);
        }
        if (raw == null) {
            raw = intent.getStringExtra("article_url");
        }
        url = WeChatUrl.extract(raw);
    }

    private void routeOrDetect() {
        if (url == null || working) {
            return;
        }
        // 已有缓存或收藏记录：直接进入对应页面，不重复联网
        if (CollectedArticleStore.contains(this, url)
                || CollectedArticleLoader.hasCached(this, url)) {
            CollectedArticleStore.addOrUpdate(this, url, "", "");
            CollectedArticleReaderActivity.open(this, url);
            finish();
            return;
        }
        if (WeChatLinkStore.contains(this, url)) {
            ArticleActivity.open(this, url);
            finish();
            return;
        }
        if (WeChatArticleLoader.loadCached(this, url) != null) {
            ArticleActivity.open(this, url);
            finish();
            return;
        }
        working = true;
        final int token = ++serial;
        loadingState.setVisibility(View.VISIBLE);
        errorState.setVisibility(View.GONE);
        loadingText.setText(R.string.open_loading);
        final String targetUrl = url;
        ioExecutor.execute(() -> {
            try {
                final WeChatLinkClassifier.Result result =
                        WeChatLinkClassifier.classify(targetUrl);
                mainHandler.post(() -> {
                    if (token != serial || isFinishing() || isDestroyed()) {
                        return;
                    }
                    working = false;
                    if (result.type == WeChatHtmlParser.PageType.ARTICLE) {
                        String title = result.title.trim().isEmpty()
                                ? getString(R.string.collected_placeholder_title)
                                : result.title.trim();
                        CollectedArticleStore.addOrUpdate(
                                getApplicationContext(), targetUrl, title, result.account);
                        CollectedArticleReaderActivity.open(this, targetUrl);
                        finish();
                    } else if (result.type == WeChatHtmlParser.PageType.PICTURE) {
                        WeChatLinkStore.add(getApplicationContext(), targetUrl);
                        ArticleActivity.open(this, targetUrl);
                        finish();
                    } else {
                        showError(getString(R.string.open_error_title),
                                getString(R.string.open_error_generic), true);
                    }
                });
            } catch (final Throwable error) {
                mainHandler.post(() -> {
                    if (token != serial || isFinishing() || isDestroyed()) {
                        return;
                    }
                    working = false;
                    String body;
                    if (error instanceof UnknownHostException
                            || error instanceof SocketTimeoutException
                            || error instanceof ConnectException
                            || (error instanceof IOException && error.getMessage() == null)) {
                        body = getString(R.string.open_error_network);
                    } else {
                        body = getString(R.string.open_error_generic);
                    }
                    showError(getString(R.string.open_error_title), body, true);
                });
            }
        });
    }

    private void showError(String title, String body, boolean showRetry) {
        loadingState.setVisibility(View.GONE);
        errorState.setVisibility(View.VISIBLE);
        errorTitle.setText(title);
        errorBody.setText(body);
        retryButton.setVisibility(showRetry ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onDestroy() {
        serial++;
        ioExecutor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
