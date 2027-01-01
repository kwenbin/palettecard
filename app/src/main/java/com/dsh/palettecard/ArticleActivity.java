package com.dsh.palettecard;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 微信贴图页：
 * - 打开链接时优先显示本地离线缓存，没有缓存或点右上角刷新时联网抓取文章并下载图片到私有目录；
 * - 图片以两列网格展示，轻点进入全屏查看，长按弹出“存入主色取色 / 保存到相册”；
 * - 也作为外部分享 / 链接打开的目标页（ACTION_VIEW / ACTION_SEND），此时会先把链接记入贴图浏览记录。
 */
public class ArticleActivity extends Activity {

    public static final String EXTRA_URL = "article_url";

    private static final int STATE_LOADING = 0;
    private static final int STATE_GRID = 1;
    private static final int STATE_ERROR = 2;
    /** 正文默认折叠显示的行数；超过行数或字数时提供“展开全文 / 收起”。 */
    private static final int TEXT_COLLAPSED_LINES = 4;
    private static final int TEXT_COLLAPSE_CHARS = 84;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor();
    private final List<File> imageFiles = new ArrayList<>();

    private LruCache<String, Bitmap> thumbCache;
    private ArticleAdapter adapter;
    private ImageView refreshButton;
    private TextView openOriginalButton;
    private ImageView articleAvatar;
    private ImageView articleIcon;
    private TextView articleAccount;
    private TextView articleName;
    private TextView articleMeta;
    private View articleTextDivider;
    private MaxHeightScrollView articleTextScroll;
    private TextView articleText;
    private View articleTextToggle;
    private TextView articleTextToggleLabel;
    private ImageView articleTextToggleIcon;
    private RecyclerView grid;
    private View loadingState;
    private TextView loadingText;
    private View errorState;
    private TextView errorTitle;
    private TextView errorBody;
    private TextView retryButton;
    private TextView footerHint;
    private TextView hintView;

    private String url;
    private WeChatArticleLoader.Article currentArticle;
    private boolean articleTextCollapsible;
    private boolean articleTextExpanded;
    private boolean loading;
    private int requestSerial;
    private int hintToken;

    public static void open(Context context, String url) {
        Intent intent = new Intent(context, ArticleActivity.class);
        intent.putExtra(EXTRA_URL, url);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_article);
        applySystemBars();
        int cacheSizeKb = (int) Math.min(48 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 8);
        thumbCache = new LruCache<String, Bitmap>(Math.max(4 * 1024, cacheSizeKb)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        bindViews();
        configureViews();
        resolveUrlFromIntent(getIntent());
        if (url == null) {
            showInvalidState();
        } else {
            loadArticle(false);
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

    private void bindViews() {
        refreshButton = findViewById(R.id.refreshButton);
        openOriginalButton = findViewById(R.id.openOriginalButton);
        articleAvatar = findViewById(R.id.articleAvatar);
        articleIcon = findViewById(R.id.articleIcon);
        articleAccount = findViewById(R.id.articleAccount);
        articleName = findViewById(R.id.articleName);
        articleMeta = findViewById(R.id.articleMeta);
        articleTextDivider = findViewById(R.id.articleTextDivider);
        articleTextScroll = findViewById(R.id.articleTextScroll);
        articleText = findViewById(R.id.articleText);
        articleTextToggle = findViewById(R.id.articleTextToggle);
        articleTextToggleLabel = findViewById(R.id.articleTextToggleLabel);
        articleTextToggleIcon = findViewById(R.id.articleTextToggleIcon);
        grid = findViewById(R.id.articleGrid);
        loadingState = findViewById(R.id.loadingState);
        loadingText = findViewById(R.id.loadingText);
        errorState = findViewById(R.id.errorState);
        errorTitle = findViewById(R.id.errorTitle);
        errorBody = findViewById(R.id.errorBody);
        retryButton = findViewById(R.id.retryButton);
        footerHint = findViewById(R.id.footerHint);
        hintView = findViewById(R.id.hintView);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        openOriginalButton.setOnClickListener(view -> openOriginalInBrowser());
        articleTextScroll.setMaxHeight(dp(200));
        refreshButton.setOnClickListener(view -> {
            if (url != null && !loading) {
                loadArticle(true);
            }
        });
        retryButton.setOnClickListener(view -> {
            if (url != null && !loading) {
                loadArticle(false);
            }
        });
        articleTextToggle.setOnClickListener(view -> {
            if (!articleTextCollapsible) {
                return;
            }
            articleTextExpanded = !articleTextExpanded;
            applyArticleTextState(true);
        });
        GridLayoutManager layoutManager = new GridLayoutManager(this, 2);
        grid.setLayoutManager(layoutManager);
        adapter = new ArticleAdapter();
        grid.setAdapter(adapter);
        final int spacing = dp(5);
        grid.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(Rect outRect, View view, RecyclerView parent,
                    RecyclerView.State state) {
                outRect.set(spacing, spacing, spacing, spacing);
            }
        });
        disableFocusHighlight(grid);
    }

    private void disableFocusHighlight(View view) {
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

    /** 解析启动来源：外部分享/打开链接（ACTION_VIEW / ACTION_SEND），或内部气泡点击传入的 EXTRA_URL。 */
    private void resolveUrlFromIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        String raw = null;
        boolean external = false;
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            raw = intent.getData().toString();
            external = true;
        } else if (Intent.ACTION_SEND.equals(action)) {
            raw = intent.getStringExtra(Intent.EXTRA_TEXT);
            external = true;
        }
        if (raw == null) {
            raw = intent.getStringExtra(EXTRA_URL);
        }
        url = WeChatUrl.extract(raw);
        if (url != null && external) {
            // 从微信等外部应用分享/打开过来的链接：直接进入贴图页，同时记入贴图浏览记录。
            WeChatLinkStore.add(this, url);
        }
    }

    private void loadArticle(boolean forceRefresh) {
        if (url == null || loading) {
            return;
        }
        final WeChatArticleLoader.Article cached =
                currentArticle != null ? currentArticle : WeChatArticleLoader.loadCached(this, url);
        if (cached != null && !forceRefresh) {
            showArticle(cached, true);
            return;
        }
        final boolean hadCache = cached != null;
        final int serial = ++requestSerial;
        loading = true;
        refreshButton.setAlpha(0.4f);
        if (hadCache) {
            articleMeta.setText(R.string.article_meta_refreshing);
        } else {
            articleName.setText(R.string.article_title_loading);
            articleMeta.setText(R.string.article_meta_initial);
            loadingText.setText(R.string.article_loading_text);
            showState(STATE_LOADING);
        }
        final Context appContext = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                final WeChatArticleLoader.Article loaded =
                        WeChatArticleLoader.fetchAndCache(appContext, url,
                                (stage, done, total, title) -> mainHandler.post(
                                        () -> onProgress(serial, stage, done, total, title)));
                mainHandler.post(() -> {
                    if (serial != requestSerial || isFinishing() || isDestroyed()) {
                        return;
                    }
                    loading = false;
                    refreshButton.setAlpha(1f);
                    showArticle(loaded, false);
                    if (loaded.failedCount > 0) {
                        showHint(getString(R.string.article_hint_partial_format, loaded.failedCount));
                    } else if (forceRefresh) {
                        showHint(R.string.article_hint_refresh_done);
                    }
                });
            } catch (final Throwable error) {
                mainHandler.post(() -> {
                    if (serial != requestSerial || isFinishing() || isDestroyed()) {
                        return;
                    }
                    loading = false;
                    refreshButton.setAlpha(1f);
                    if (hadCache) {
                        showHint(R.string.article_hint_refresh_failed);
                        if (grid.getVisibility() != View.VISIBLE) {
                            showArticle(cached, true);
                        } else {
                            articleMeta.setText(metaText(cached, true));
                        }
                    } else {
                        showError(error);
                    }
                });
            }
        });
    }

    private void onProgress(int serial, String stage, int done, int total, String title) {
        if (serial != requestSerial || !loading || isFinishing()) {
            return;
        }
        boolean showingGrid = grid.getVisibility() == View.VISIBLE;
        if (title != null && !title.isEmpty() && !showingGrid) {
            articleName.setText(title);
        }
        if (WeChatArticleLoader.STAGE_FETCH.equals(stage)) {
            if (!showingGrid) {
                articleMeta.setText(R.string.article_meta_initial);
                loadingText.setText(R.string.article_loading_text);
            }
        } else if (WeChatArticleLoader.STAGE_DOWNLOAD.equals(stage) && total > 0) {
            int current = Math.min(done + 1, total);
            String progress = getString(R.string.article_loading_progress_format, current, total);
            if (showingGrid) {
                articleMeta.setText(progress);
            } else {
                articleMeta.setText(progress);
                loadingText.setText(progress);
            }
        }
    }

    private void showArticle(WeChatArticleLoader.Article article, boolean fromCache) {
        currentArticle = article;
        openOriginalButton.setVisibility(View.VISIBLE);
        articleName.setText(article.title);
        articleMeta.setText(metaText(article, fromCache));
        bindAccount(article);
        bindArticleText(article.text);
        imageFiles.clear();
        for (WeChatArticleLoader.Image image : article.images) {
            imageFiles.add(WeChatArticleLoader.fileFor(this, url, image));
        }
        adapter.notifyDataSetChanged();
        grid.scrollToPosition(0);
        showState(STATE_GRID);
    }

    /** 绑定来源账号名称与头像；没有来源信息时隐藏账号行，图标恢复为通用贴图图标。 */
    private void bindAccount(WeChatArticleLoader.Article article) {
        articleAvatar.setTag(null);
        String account = article == null || article.account == null ? "" : article.account.trim();
        if (account.isEmpty()) {
            articleAccount.setVisibility(View.GONE);
            articleAccount.setText("");
        } else {
            articleAccount.setVisibility(View.VISIBLE);
            articleAccount.setText(account);
        }
        File avatar = null;
        if (url != null && article != null && article.avatarFileName != null
                && !article.avatarFileName.isEmpty()) {
            File candidate = new File(WeChatArticleLoader.articleDir(this, url),
                    article.avatarFileName);
            if (candidate.isFile()) {
                avatar = candidate;
            }
        }
        if (avatar == null) {
            articleAvatar.setImageDrawable(null);
            articleAvatar.setVisibility(View.GONE);
            articleIcon.setVisibility(View.VISIBLE);
            return;
        }
        articleIcon.setVisibility(View.GONE);
        articleAvatar.setVisibility(View.VISIBLE);
        final String key = avatar.getAbsolutePath() + "|" + avatar.lastModified()
                + "|" + avatar.length();
        articleAvatar.setTag(key);
        Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            articleAvatar.setImageBitmap(cached);
            return;
        }
        articleAvatar.setImageDrawable(null);
        final File file = avatar;
        thumbExecutor.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = ImageLoader.decodeFile(file, 160).bitmap;
            } catch (Throwable ignored) {
                // 解码失败保持通用图标
            }
            if (bitmap != null) {
                thumbCache.put(key, bitmap);
            }
            final Bitmap result = bitmap;
            mainHandler.post(() -> {
                if (result == null || isFinishing() || isDestroyed()) {
                    return;
                }
                if (key.equals(articleAvatar.getTag())) {
                    articleAvatar.setImageBitmap(result);
                }
            });
        });
    }

    private void openOriginalInBrowser() {
        if (url == null) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            showHint(R.string.article_open_browser_failed);
        }
    }

    /** 绑定贴图正文文字：没有文字时隐藏正文区；文字较多时默认折叠 4 行并提供展开 / 收起。 */
    private void bindArticleText(String rawText) {
        String text = rawText == null ? "" : rawText.trim();
        articleTextExpanded = false;
        if (text.isEmpty()) {
            articleTextCollapsible = false;
            articleTextDivider.setVisibility(View.GONE);
            articleTextScroll.setVisibility(View.GONE);
            articleText.setText("");
            articleTextToggle.setVisibility(View.GONE);
            articleTextToggleIcon.animate().cancel();
            articleTextToggleIcon.setRotation(90f);
            return;
        }
        articleTextCollapsible = countLines(text) > TEXT_COLLAPSED_LINES
                || text.length() > TEXT_COLLAPSE_CHARS;
        articleTextDivider.setVisibility(View.VISIBLE);
        articleTextScroll.setVisibility(View.VISIBLE);
        articleText.setText(text);
        articleTextToggle.setVisibility(articleTextCollapsible ? View.VISIBLE : View.GONE);
        applyArticleTextState(false);
        // 字数不多但排版后仍超过 4 行的窄屏情况下，布局完成后再补出“展开全文”。
        articleText.post(() -> refineArticleTextCollapsible(text));
    }

    private void refineArticleTextCollapsible(String expectedText) {
        if (articleText == null || articleTextCollapsible || articleTextExpanded) {
            return;
        }
        if (!expectedText.equals(String.valueOf(articleText.getText()))) {
            return;
        }
        Layout layout = articleText.getLayout();
        if (layout == null) {
            return;
        }
        int lastLine = Math.min(layout.getLineCount(), TEXT_COLLAPSED_LINES) - 1;
        if (lastLine >= 0 && layout.getEllipsisCount(lastLine) > 0) {
            articleTextCollapsible = true;
            articleTextToggle.setVisibility(View.VISIBLE);
            applyArticleTextState(false);
        }
    }

    private static int countLines(String text) {
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    private void applyArticleTextState(boolean animate) {
        if (articleTextExpanded) {
            articleText.setMaxLines(Integer.MAX_VALUE);
            articleText.setEllipsize(null);
        } else {
            articleText.setEllipsize(TextUtils.TruncateAt.END);
            articleText.setMaxLines(TEXT_COLLAPSED_LINES);
        }
        articleTextScroll.scrollTo(0, 0);
        if (!articleTextCollapsible) {
            return;
        }
        String label = getString(articleTextExpanded
                ? R.string.article_text_collapse
                : R.string.article_text_expand);
        articleTextToggleLabel.setText(label);
        articleTextToggle.setContentDescription(label);
        float target = articleTextExpanded ? 270f : 90f;
        articleTextToggleIcon.animate().cancel();
        if (animate) {
            articleTextToggleIcon.animate().rotation(target).setDuration(160).start();
        } else {
            articleTextToggleIcon.setRotation(target);
        }
    }

    private String metaText(WeChatArticleLoader.Article article, boolean fromCache) {
        int count = article.images.size();
        if (article.failedCount > 0) {
            return getString(R.string.article_meta_count_partial_format, count, article.failedCount);
        }
        return getString(fromCache
                ? R.string.article_meta_count_offline_format
                : R.string.article_meta_count_fresh_format, count);
    }

    private void showState(int state) {
        loadingState.setVisibility(state == STATE_LOADING ? View.VISIBLE : View.GONE);
        errorState.setVisibility(state == STATE_ERROR ? View.VISIBLE : View.GONE);
        grid.setVisibility(state == STATE_GRID ? View.VISIBLE : View.GONE);
        footerHint.setVisibility(state == STATE_GRID ? View.VISIBLE : View.GONE);
    }

    private void showError(Throwable error) {
        String message = error == null ? null : error.getMessage();
        String body;
        if (error instanceof UnknownHostException
                || error instanceof SocketTimeoutException
                || error instanceof ConnectException) {
            body = getString(R.string.article_error_network);
        } else if (message != null && message.contains("没有找到图片")) {
            body = getString(R.string.article_error_no_images);
        } else if (message != null && message.startsWith("HTTP ")) {
            body = getString(R.string.article_error_http);
        } else if (message != null && message.contains("图片下载失败")) {
            body = getString(R.string.article_error_image_failed);
        } else if (error instanceof IOException && message == null) {
            body = getString(R.string.article_error_network);
        } else {
            body = getString(R.string.article_error_generic);
        }
        showErrorState(getString(R.string.article_error_title), body, true);
        articleName.setText(R.string.article_top_title);
        articleMeta.setText(R.string.article_meta_failed);
        bindAccount(null);
        bindArticleText("");
    }

    private void showInvalidState() {
        showErrorState(
                getString(R.string.article_error_invalid_title),
                getString(R.string.article_error_invalid_body),
                false);
        articleName.setText(R.string.article_top_title);
        articleMeta.setText(R.string.article_meta_invalid);
        refreshButton.setAlpha(0.4f);
        openOriginalButton.setVisibility(View.GONE);
        bindAccount(null);
        bindArticleText("");
    }

    private void showErrorState(String title, String body, boolean showRetry) {
        errorTitle.setText(title);
        errorBody.setText(body);
        retryButton.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        showState(STATE_ERROR);
    }

    private void showImageActions(File file) {
        WeChatImageActions.showDialog(this, file, message -> {
            if (message != null) {
                showHint(message);
            }
        });
    }

    private void openViewer(int position) {
        if (url == null || currentArticle == null) {
            return;
        }
        Intent intent = new Intent(this, ArticleViewerActivity.class);
        intent.putExtra(ArticleViewerActivity.EXTRA_URL, url);
        intent.putExtra(ArticleViewerActivity.EXTRA_INDEX, position);
        startActivity(intent);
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
        }, 2200);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    @Override
    protected void onDestroy() {
        requestSerial++;
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
        super.onDestroy();
    }

    private final class ArticleAdapter extends RecyclerView.Adapter<ArticleHolder> {

        @Override
        public ArticleHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_article_image, parent, false);
            return new ArticleHolder(view);
        }

        @Override
        @android.annotation.SuppressLint("RecyclerView")
        public void onBindViewHolder(ArticleHolder holder, int position) {
            if (position < 0 || position >= imageFiles.size()) {
                return;
            }
            // position 只在绑定当下取值；点击/长按回调里重新用 holder.getBindingAdapterPosition() 查询。
            final File file = imageFiles.get(position);
            final String path = file.getAbsolutePath();
            holder.index.setText(String.format(Locale.US, "%02d", position + 1));
            holder.thumb.setTag(path);
            holder.thumb.setContentDescription(getString(
                    R.string.article_image_desc_format, position + 1));
            Bitmap cached = thumbCache.get(path);
            if (cached != null) {
                holder.thumb.setImageBitmap(cached);
            } else {
                holder.thumb.setImageDrawable(null);
                thumbExecutor.execute(() -> {
                    Bitmap bitmap = null;
                    try {
                        bitmap = ImageLoader.decodeFile(file, 480).bitmap;
                    } catch (Throwable ignored) {
                        // 解码失败保持占位背景
                    }
                    if (bitmap != null) {
                        thumbCache.put(path, bitmap);
                    }
                    final Bitmap result = bitmap;
                    mainHandler.post(() -> {
                        if (result != null && path.equals(holder.thumb.getTag())) {
                            holder.thumb.setImageBitmap(result);
                        }
                    });
                });
            }
            holder.itemView.setOnClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION && pos < imageFiles.size()) {
                    openViewer(pos);
                }
            });
            holder.itemView.setOnLongClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION && pos < imageFiles.size()) {
                    showImageActions(imageFiles.get(pos));
                }
                return true;
            });
        }

        @Override
        public void onViewRecycled(ArticleHolder holder) {
            super.onViewRecycled(holder);
            holder.thumb.setTag(null);
            holder.thumb.setImageDrawable(null);
        }

        @Override
        public int getItemCount() {
            return imageFiles.size();
        }
    }

    private static final class ArticleHolder extends RecyclerView.ViewHolder {
        final ImageView thumb;
        final TextView index;

        ArticleHolder(View itemView) {
            super(itemView);
            thumb = itemView.findViewById(R.id.articleThumb);
            index = itemView.findViewById(R.id.articleIndex);
            thumb.setClipToOutline(true);
        }
    }
}
