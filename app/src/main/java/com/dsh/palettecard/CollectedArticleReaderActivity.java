package com.dsh.palettecard;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;

import org.json.JSONObject;
import androidx.recyclerview.widget.RecyclerView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 文章收藏阅读页：离线优先，按解析出来的富文本块还原排版
 * （标题、段落、图片、代码块、引用、列表、语音播放、视频封面/离线播放、直播卡片等）。
 */
public class CollectedArticleReaderActivity extends Activity {

    public static final String EXTRA_URL = "collected_article_url";

    private static final int STATE_LOADING = 0;
    private static final int STATE_CONTENT = 1;
    private static final int STATE_ERROR = 2;

    private static final int VT_HEADER = 0;
    private static final int VT_HEADING = 1;
    private static final int VT_TEXT = 2;
    private static final int VT_IMAGE = 3;
    private static final int VT_CODE = 4;
    private static final int VT_QUOTE = 5;
    private static final int VT_AUDIO = 6;
    private static final int VT_VIDEO = 7;
    private static final int VT_LIVE = 8;
    private static final int VT_HR = 9;
    private static final int VT_TABLE = 10;

    private static final String BASE_URL = "https://article.local/";
    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_READER_MODE = "reader_mode";
    private static final String MODE_WEB = "web";
    private static final String MODE_NATIVE = "native";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final List<RichArticleParser.Block> blocks = new ArrayList<>();

    private LruCache<String, Bitmap> imageCache;
    private ReaderAdapter adapter;
    private ImageView refreshButton;
    private TextView openOriginalButton;
    private TextView readerOverline;
    private TextView modeToggle;
    private WebView readerWebView;
    private RecyclerView readerList;
    private View loadingState;
    private TextView loadingText;
    private View errorState;
    private TextView errorTitle;
    private TextView errorBody;
    private TextView retryButton;
    private TextView hintView;

    private String url;
    private CollectedArticleLoader.CollectedArticle currentArticle;
    private String readerMode = MODE_WEB;
    private boolean showingWeb;
    private boolean loading;
    private int requestSerial;
    private int hintToken;

    // 语音播放（同一时间只播放一段）
    private MediaPlayer mediaPlayer;
    private final Handler audioHandler = new Handler(Looper.getMainLooper());
    private int audioAdapterPos = -1;
    private String activeAudioFile = "";
    private boolean audioPlaying;
    private boolean audioPreparing;
    private int audioPositionMs;
    private int audioDurationMs;
    private final Runnable audioTick = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && audioPlaying) {
                try {
                    audioPositionMs = mediaPlayer.getCurrentPosition();
                    if (audioDurationMs <= 0) {
                        audioDurationMs = mediaPlayer.getDuration();
                    }
                } catch (Throwable ignored) {
                    // 忽略读取进度异常
                }
                if (audioAdapterPos >= 0 && adapter != null
                        && audioAdapterPos < adapter.getItemCount()) {
                    adapter.notifyItemChanged(audioAdapterPos);
                }
                audioHandler.postDelayed(this, 250);
            }
        }
    };

    public static void open(Context context, String url) {
        Intent intent = new Intent(context, CollectedArticleReaderActivity.class);
        intent.putExtra(EXTRA_URL, url);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_collected_reader);
        applySystemBars();
        int cacheKb = (int) Math.min(32 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 10);
        imageCache = new LruCache<String, Bitmap>(Math.max(4 * 1024, cacheKb)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedMode = prefs.getString(KEY_READER_MODE, MODE_WEB);
        readerMode = MODE_NATIVE.equals(savedMode) ? MODE_NATIVE : MODE_WEB;
        bindViews();
        configureViews();
        url = WeChatUrl.normalize(getIntent().getStringExtra(EXTRA_URL));
        if (url == null) {
            showErrorState(getString(R.string.open_error_invalid_title),
                    getString(R.string.open_error_invalid_body), false);
            refreshButton.setAlpha(0.4f);
            openOriginalButton.setAlpha(0.5f);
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
        readerOverline = findViewById(R.id.readerOverline);
        modeToggle = findViewById(R.id.modeToggle);
        readerWebView = findViewById(R.id.readerWebView);
        readerList = findViewById(R.id.readerList);
        loadingState = findViewById(R.id.loadingState);
        loadingText = findViewById(R.id.loadingText);
        errorState = findViewById(R.id.errorState);
        errorTitle = findViewById(R.id.errorTitle);
        errorBody = findViewById(R.id.errorBody);
        retryButton = findViewById(R.id.retryButton);
        hintView = findViewById(R.id.hintView);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        openOriginalButton.setOnClickListener(view -> openOriginalInBrowser());
        modeToggle.setOnClickListener(view -> toggleReaderMode());
        configureWebView();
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
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        readerList.setLayoutManager(layoutManager);
        adapter = new ReaderAdapter();
        readerList.setAdapter(adapter);
        readerList.setDefaultFocusHighlightEnabled(false);
        readerList.setItemAnimator(null);
    }

    private void loadArticle(boolean forceRefresh) {
        if (url == null || loading) {
            return;
        }
        final CollectedArticleLoader.CollectedArticle cached =
                currentArticle != null ? currentArticle : CollectedArticleLoader.loadCached(this, url);
        if (cached != null && !forceRefresh) {
            showArticle(cached);
            return;
        }
        final boolean hadCache = cached != null;
        final int serial = ++requestSerial;
        loading = true;
        refreshButton.setAlpha(0.4f);
        if (hadCache) {
            showHint(R.string.reader_loading_text);
        } else {
            loadingText.setText(R.string.reader_loading_text);
            showState(STATE_LOADING);
        }
        final Context appContext = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                final CollectedArticleLoader.CollectedArticle loaded =
                        CollectedArticleLoader.fetchAndCache(appContext, url,
                                (stage, done, total, title) -> mainHandler.post(
                                        () -> onProgress(serial, stage, done, total)));
                mainHandler.post(() -> {
                    if (serial != requestSerial || isFinishing() || isDestroyed()) {
                        return;
                    }
                    loading = false;
                    refreshButton.setAlpha(1f);
                    CollectedArticleStore.addOrUpdate(appContext, url, loaded.title, loaded.account);
                    showArticle(loaded);
                    if (loaded.failedCount > 0) {
                        showHint(getString(R.string.reader_hint_partial_format, loaded.failedCount));
                    } else if (forceRefresh) {
                        showHint(R.string.reader_hint_refresh_done);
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
                        showHint(R.string.reader_hint_refresh_failed);
                        if (readerList.getVisibility() != View.VISIBLE) {
                            showArticle(cached);
                        }
                    } else {
                        showError(error);
                    }
                });
            }
        });
    }

    private void onProgress(int serial, String stage, int done, int total) {
        if (serial != requestSerial || !loading || isFinishing()) {
            return;
        }
        if (loadingState.getVisibility() != View.VISIBLE) {
            return;
        }
        if (CollectedArticleLoader.STAGE_FETCH.equals(stage)) {
            loadingText.setText(R.string.reader_loading_text);
        } else if (CollectedArticleLoader.STAGE_DOWNLOAD.equals(stage) && total > 0) {
            int current = Math.min(done + 1, total);
            loadingText.setText(getString(
                    R.string.reader_loading_progress_format, current, total));
        }
    }

    private void showArticle(CollectedArticleLoader.CollectedArticle article) {
        stopAudio();
        pauseWebMedia();
        currentArticle = article;
        if (url != null) {
            CollectedArticleStore.addOrUpdate(getApplicationContext(), url,
                    article.title, article.account);
        }
        showState(STATE_CONTENT);
        applyReaderMode();
    }

    private void showState(int state) {
        loadingState.setVisibility(state == STATE_LOADING ? View.VISIBLE : View.GONE);
        errorState.setVisibility(state == STATE_ERROR ? View.VISIBLE : View.GONE);
        if (state != STATE_CONTENT) {
            readerList.setVisibility(View.GONE);
            readerWebView.setVisibility(View.GONE);
            readerOverline.setText(R.string.reader_overline_plain);
            modeToggle.setAlpha(0.45f);
        }
    }

    // ---------- 原版排版（WebView 离线快照）/ 精简阅读（原生块）----------

    private void toggleReaderMode() {
        if (currentArticle == null || loading) {
            return;
        }
        stopAudio();
        pauseWebMedia();
        String target = showingWeb ? MODE_NATIVE : MODE_WEB;
        readerMode = target;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString(KEY_READER_MODE, target).apply();
        applyReaderMode();
    }

    private boolean snapshotAvailable(CollectedArticleLoader.CollectedArticle article) {
        return article != null && article.htmlFile != null && !article.htmlFile.isEmpty()
                && localFile(article.htmlFile) != null;
    }

    private void applyReaderMode() {
        if (currentArticle == null) {
            return;
        }
        boolean wantWeb = MODE_WEB.equals(readerMode);
        boolean webAvailable = snapshotAvailable(currentArticle);
        if (wantWeb && !webAvailable) {
            showHint(R.string.reader_snapshot_missing);
        }
        boolean useWeb = wantWeb && webAvailable;
        if (useWeb) {
            if (showWebSnapshot(currentArticle)) {
                showingWeb = true;
                readerList.setVisibility(View.GONE);
                readerWebView.setVisibility(View.VISIBLE);
            } else {
                useWeb = false;
            }
        }
        if (!useWeb) {
            pauseWebMedia();
            showingWeb = false;
            readerWebView.setVisibility(View.GONE);
            readerList.setVisibility(View.VISIBLE);
            blocks.clear();
            blocks.addAll(currentArticle.blocks);
            adapter.setArticle(currentArticle);
            readerList.scrollToPosition(0);
        }
        updateModeBar(useWeb);
    }

    private void updateModeBar(boolean useWeb) {
        readerOverline.setText(useWeb ? R.string.reader_overline_web : R.string.reader_overline_native);
        modeToggle.setText(useWeb ? R.string.reader_mode_to_native : R.string.reader_mode_to_web);
        modeToggle.setContentDescription(getString(useWeb
                ? R.string.reader_mode_to_native_desc : R.string.reader_mode_to_web_desc));
        modeToggle.setAlpha(1f);
    }

    private boolean showWebSnapshot(CollectedArticleLoader.CollectedArticle article) {
        if (readerWebView == null) {
            return false;
        }
        File htmlFile = localFile(article.htmlFile);
        if (htmlFile == null) {
            return false;
        }
        String html = readTextFile(htmlFile);
        if (html == null || html.isEmpty()) {
            return false;
        }
        stopAudio();
        readerWebView.onResume();
        readerWebView.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null);
        return true;
    }

    private void pauseWebMedia() {
        if (readerWebView != null) {
            try {
                readerWebView.evaluateJavascript(
                        "window.__pauseMedia && window.__pauseMedia();", null);
            } catch (Throwable ignored) {
                // WebView 尚未初始化时忽略
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = readerWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(false);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(94);
        settings.setDefaultTextEncodingName("utf-8");
        settings.setMediaPlaybackRequiresUserGesture(true);
        readerWebView.setBackgroundColor(getColor(R.color.background));
        readerWebView.setLongClickable(true);
        readerWebView.setVerticalScrollBarEnabled(false);
        readerWebView.setHorizontalScrollBarEnabled(false);
        readerWebView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        readerWebView.addJavascriptInterface(new ReaderJsBridge(), "PaletteReader");
        readerWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view,
                    WebResourceRequest request) {
                return interceptLocalRequest(request == null ? null : request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request == null ? null : request.getUrl();
                if (uri == null) {
                    return true;
                }
                if ("article.local".equals(uri.getHost())) {
                    return false;
                }
                String scheme = uri.getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    openExternalUrl(uri.toString());
                }
                return true;
            }
        });
    }

    private WebResourceResponse interceptLocalRequest(Uri uri) {
        if (uri == null) {
            return emptyResponse();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            // data: / about: / blob: 等交给 WebView 自己处理（loadDataWithBaseURL 的主文档就是 data:）
            return null;
        }
        if (!"article.local".equals(uri.getHost())) {
            return emptyResponse();
        }
        String path = uri.getPath();
        if (path == null) {
            path = "/";
        }
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.isEmpty() || path.contains("..") || path.contains("/") || path.contains("\\")) {
            return emptyResponse();
        }
        File file = url == null ? null
                : new File(CollectedArticleLoader.dirFor(this, url), path);
        if (file == null || !file.isFile()) {
            return emptyResponse();
        }
        try {
            InputStream input = new FileInputStream(file);
            String mime = mimeForName(path);
            String encoding = mime.startsWith("text/")
                    || "application/javascript".equals(mime)
                    || "application/json".equals(mime) ? "utf-8" : null;
            return new WebResourceResponse(mime, encoding, input);
        } catch (IOException error) {
            return emptyResponse();
        }
    }

    private static WebResourceResponse emptyResponse() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                headers, new ByteArrayInputStream(new byte[0]));
    }

    private static String mimeForName(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "text/html";
        }
        if (lower.endsWith(".css")) {
            return "text/css";
        }
        if (lower.endsWith(".js")) {
            return "application/javascript";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".bmp")) {
            return "image/bmp";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".mp3")) {
            return "audio/mpeg";
        }
        if (lower.endsWith(".m4a")) {
            return "audio/mp4";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        return "application/octet-stream";
    }

    private String readTextFile(File file) {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception error) {
            return null;
        }
    }

    private final class ReaderJsBridge {
        @JavascriptInterface
        public void openImage(final int index) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || currentArticle == null || url == null) {
                    return;
                }
                if (index < 0 || index >= currentArticle.images.size()) {
                    return;
                }
                Intent intent = new Intent(CollectedArticleReaderActivity.this,
                        ArticleViewerActivity.class);
                intent.putExtra(ArticleViewerActivity.EXTRA_URL, url);
                intent.putExtra(ArticleViewerActivity.EXTRA_INDEX, index);
                startActivity(intent);
            });
        }

        @JavascriptInterface
        public void longPressImage(final int index) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || currentArticle == null) {
                    return;
                }
                if (index < 0 || index >= currentArticle.images.size()) {
                    return;
                }
                WeChatArticleLoader.Image image = currentArticle.images.get(index);
                final File file = localFile(image.fileName);
                if (file == null) {
                    showHint(R.string.image_action_failed);
                    return;
                }
                WeChatImageActions.showDialog(CollectedArticleReaderActivity.this, file,
                        message -> {
                            if (message != null) {
                                showHint(message);
                            }
                        });
            });
        }

        @JavascriptInterface
        public void playVideo(final String fileName) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                File file = localFile(fileName);
                if (file == null) {
                    showHint(R.string.reader_hint_video_missing);
                    return;
                }
                ArticleVideoPlayerActivity.start(
                        CollectedArticleReaderActivity.this, file.getAbsolutePath());
            });
        }

        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || text == null || text.isEmpty()) {
                    return;
                }
                copyToClipboard("code", text, R.string.reader_hint_code_copied);
            });
        }

        @JavascriptInterface
        public void downloadFile(final String fileName) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                File file = localFile(fileName);
                if (file == null) {
                    showHint(isAudioName(fileName)
                            ? R.string.reader_hint_audio_missing : R.string.reader_hint_video_missing);
                    return;
                }
                saveMediaFile(file);
            });
        }

        @JavascriptInterface
        public void longPressFile(final String fileName) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                File file = localFile(fileName);
                if (file == null) {
                    showHint(R.string.reader_media_missing);
                    return;
                }
                showMediaActions(file);
            });
        }

        @JavascriptInterface
        public void playAudio(final String fileName) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || currentArticle == null
                        || fileName == null || fileName.isEmpty()) {
                    return;
                }
                if (localFile(fileName) == null) {
                    showHint(R.string.reader_hint_audio_missing);
                    return;
                }
                RichArticleParser.Block target = null;
                for (RichArticleParser.Block block : currentArticle.blocks) {
                    if (RichArticleParser.TYPE_AUDIO.equals(block.type)
                            && fileName.equals(block.file)) {
                        target = block;
                        break;
                    }
                }
                if (target == null) {
                    showHint(R.string.reader_hint_audio_missing);
                    return;
                }
                toggleAudio(-1, target);
            });
        }

        @JavascriptInterface
        public void openUrl(final String link) {
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && link != null
                        && (link.startsWith("http://") || link.startsWith("https://"))) {
                    openExternalUrl(link);
                }
            });
        }
    }

    private void showError(Throwable error) {
        String message = error == null ? null : error.getMessage();
        String body;
        if (error instanceof UnknownHostException
                || error instanceof SocketTimeoutException
                || error instanceof ConnectException) {
            body = getString(R.string.reader_error_network);
        } else if (message != null && message.contains("没有找到文章正文")) {
            body = getString(R.string.reader_error_no_content);
        } else if (message != null && message.startsWith("HTTP ")) {
            body = getString(R.string.reader_error_http);
        } else if (error instanceof IOException && message == null) {
            body = getString(R.string.reader_error_network);
        } else {
            body = getString(R.string.reader_error_generic);
        }
        showErrorState(getString(R.string.reader_error_title), body, true);
    }

    private void showErrorState(String title, String body, boolean showRetry) {
        errorTitle.setText(title);
        errorBody.setText(body);
        retryButton.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        showState(STATE_ERROR);
    }

    private static boolean isAudioName(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.US);
        return lower.endsWith(".mp3") || lower.endsWith(".m4a")
                || lower.endsWith(".aac") || lower.endsWith(".wav")
                || lower.endsWith(".ogg");
    }

    private void copyToClipboard(String label, String text, int hintRes) {
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null) {
            return;
        }
        manager.setPrimaryClip(ClipData.newPlainText(label, text));
        showHint(hintRes);
    }

    private void saveMediaFile(final File file) {
        if (file == null || !file.isFile()) {
            showHint(R.string.reader_media_missing);
            return;
        }
        ArticleMediaActions.saveAsync(this, file, message -> {
            if (!isFinishing() && !isDestroyed()) {
                showHint(message);
            }
        });
    }

    private void showMediaActions(final File file) {
        ArticleMediaActions.showDialog(this, file, message -> {
            if (!isFinishing() && !isDestroyed()) {
                showHint(message);
            }
        });
    }

    private void openOriginalInBrowser() {
        if (url == null) {
            return;
        }
        openExternalUrl(url);
    }

    private void openExternalUrl(String link) {
        if (link == null || link.trim().isEmpty()) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link.trim()));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException | IllegalArgumentException error) {
            showHint(R.string.reader_hint_no_browser);
        }
    }

    // ---------- 图片加载 ----------

    private void loadImage(final ImageView target, final File file, final int maxSide) {
        stopImageAnimation(target);
        final String key = file.getAbsolutePath() + "|" + file.lastModified() + "|"
                + file.length() + "|" + maxSide;
        target.setTag(key);
        Bitmap cached = imageCache.get(key);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);
        imageExecutor.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = ImageLoader.decodeFile(file, maxSide).bitmap;
            } catch (Throwable ignored) {
                // 解码失败保持占位
            }
            if (bitmap != null) {
                imageCache.put(key, bitmap);
            }
            final Bitmap result = bitmap;
            mainHandler.post(() -> {
                if (result == null || isFinishing() || isDestroyed()) {
                    return;
                }
                if (key.equals(target.getTag())) {
                    target.setImageBitmap(result);
                }
            });
        });
    }

    /** 文章内图片：GIF / WebP 走 Drawable 解码保留动画，静态图沿用位图缓存。 */
    private void loadNativeImage(final ImageView target, final File file, final int maxSide) {
        String lower = file.getName().toLowerCase(Locale.US);
        boolean maybeAnimated = lower.endsWith(".gif") || lower.endsWith(".webp");
        if (!maybeAnimated) {
            loadImage(target, file, maxSide);
            return;
        }
        stopImageAnimation(target);
        final String key = "anim|" + file.getAbsolutePath() + "|" + file.lastModified()
                + "|" + file.length() + "|" + maxSide;
        target.setTag(key);
        target.setImageDrawable(null);
        imageExecutor.execute(() -> {
            ImageLoader.LoadedDrawable loaded = null;
            try {
                loaded = ImageLoader.decodeDrawable(file, maxSide);
            } catch (Throwable ignored) {
                // 解码失败保持占位
            }
            final ImageLoader.LoadedDrawable result = loaded;
            mainHandler.post(() -> {
                if (result == null || isFinishing() || isDestroyed()) {
                    return;
                }
                if (key.equals(target.getTag())) {
                    target.setImageDrawable(result.drawable);
                    if (result.animated) {
                        startImageAnimation(result.drawable);
                    }
                }
            });
        });
    }

    private static void startImageAnimation(Drawable drawable) {
        if (drawable instanceof Animatable) {
            try {
                Animatable animatable = (Animatable) drawable;
                if (!animatable.isRunning()) {
                    animatable.start();
                }
            } catch (Throwable ignored) {
                // 非动画或已回收时忽略
            }
        }
    }

    private static void stopImageAnimation(ImageView image) {
        if (image == null) {
            return;
        }
        Drawable drawable = image.getDrawable();
        if (drawable instanceof Animatable) {
            try {
                ((Animatable) drawable).stop();
            } catch (Throwable ignored) {
                // 已回收时忽略
            }
        }
    }

    private File localFile(String fileName) {
        if (url == null || fileName == null || fileName.isEmpty()) {
            return null;
        }
        if (fileName.contains("..") || fileName.indexOf('/') >= 0
                || fileName.indexOf('\\') >= 0) {
            return null;
        }
        File dir = CollectedArticleLoader.dirFor(this, url);
        File file = new File(dir, fileName);
        if (!file.isFile()) {
            return null;
        }
        try {
            String dirPath = dir.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            if (!filePath.startsWith(dirPath + File.separator)) {
                return null;
            }
        } catch (IOException error) {
            return null;
        }
        return file;
    }

    // ---------- 语音播放 ----------

    private void toggleAudio(int adapterPos, RichArticleParser.Block block) {
        if (audioAdapterPos == adapterPos && mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.pause();
                    audioPlaying = false;
                } else {
                    mediaPlayer.start();
                    audioPlaying = true;
                    startAudioTicker();
                }
            } catch (Throwable ignored) {
                showHint(R.string.reader_hint_audio_missing);
            }
            notifyAudioItem();
            return;
        }
        stopAudio();
        File file = localFile(block.file);
        if (file == null) {
            showHint(R.string.reader_hint_audio_missing);
            return;
        }
        try {
            MediaPlayer player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                if (mediaPlayer != mp) {
                    return;
                }
                audioPreparing = false;
                audioPlaying = true;
                audioDurationMs = mp.getDuration() > 0
                        ? mp.getDuration() : (int) block.durationMs;
                mp.start();
                notifyAudioItem();
                startAudioTicker();
            });
            player.setOnCompletionListener(mp -> {
                if (mediaPlayer != mp) {
                    return;
                }
                audioPlaying = false;
                audioPositionMs = 0;
                notifyAudioItem();
                audioHandler.removeCallbacks(audioTick);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mediaPlayer == mp) {
                    showHint(R.string.reader_hint_audio_missing);
                    stopAudio();
                }
                return true;
            });
            mediaPlayer = player;
            audioAdapterPos = adapterPos;
            activeAudioFile = block.file == null ? "" : block.file;
            audioPreparing = true;
            audioPlaying = false;
            audioPositionMs = 0;
            audioDurationMs = (int) block.durationMs;
            player.prepareAsync();
            notifyAudioItem();
        } catch (Throwable error) {
            showHint(R.string.reader_hint_audio_missing);
            stopAudio();
        }
    }

    private void startAudioTicker() {
        audioHandler.removeCallbacks(audioTick);
        audioHandler.post(audioTick);
    }

    private void notifyAudioItem() {
        if (adapter != null && audioAdapterPos >= 0
                && audioAdapterPos < adapter.getItemCount()) {
            adapter.notifyItemChanged(audioAdapterPos);
        }
        updateWebAudioState();
    }

    private void updateWebAudioState() {
        if (readerWebView == null || !showingWeb) {
            return;
        }
        String file = audioPlaying ? activeAudioFile : "";
        try {
            readerWebView.evaluateJavascript(
                    "window.__setAudioState && window.__setAudioState("
                            + JSONObject.quote(file == null ? "" : file) + ","
                            + (audioPlaying ? "true" : "false") + ");", null);
        } catch (Throwable ignored) {
            // WebView 尚未就绪时忽略
        }
    }

    private void stopAudio() {
        audioHandler.removeCallbacks(audioTick);
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.pause();
                }
                mediaPlayer.release();
            } catch (Throwable ignored) {
                // 释放失败忽略
            }
            mediaPlayer = null;
        }
        int old = audioAdapterPos;
        audioAdapterPos = -1;
        activeAudioFile = "";
        audioPreparing = false;
        audioPlaying = false;
        audioPositionMs = 0;
        audioDurationMs = 0;
        if (old >= 0 && adapter != null && old < adapter.getItemCount()) {
            adapter.notifyItemChanged(old);
        }
        updateWebAudioState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (readerWebView != null && showingWeb) {
            try {
                readerWebView.onResume();
            } catch (Throwable ignored) {
                // 忽略恢复异常
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        pauseWebMedia();
        if (readerWebView != null && showingWeb) {
            try {
                readerWebView.onPause();
            } catch (Throwable ignored) {
                // 忽略暂停异常
            }
        }
        if (mediaPlayer != null && audioPlaying) {
            try {
                mediaPlayer.pause();
                audioPlaying = false;
                notifyAudioItem();
            } catch (Throwable ignored) {
                // 忽略暂停异常
            }
        }
    }

    @Override
    protected void onDestroy() {
        requestSerial++;
        stopAudio();
        if (readerWebView != null) {
            try {
                pauseWebMedia();
                readerWebView.stopLoading();
                readerWebView.loadUrl("about:blank");
                readerWebView.removeAllViews();
                readerWebView.destroy();
            } catch (Throwable ignored) {
                // 忽略 WebView 销毁异常
            }
            readerWebView = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        imageExecutor.shutdownNow();
        if (imageCache != null) {
            imageCache.evictAll();
        }
        super.onDestroy();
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

    private static String formatDuration(long millis) {
        if (millis <= 0) {
            return "00:00";
        }
        long seconds = millis / 1000L;
        return String.format(Locale.US, "%02d:%02d", seconds / 60L, seconds % 60L);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    // ---------- 富文本列表适配器 ----------

    private final class ReaderAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private CollectedArticleLoader.CollectedArticle article;

        void setArticle(CollectedArticleLoader.CollectedArticle value) {
            this.article = value;
            notifyDataSetChanged();
        }

        @Override
        public int getItemCount() {
            return article == null ? 0 : blocks.size() + 1;
        }

        @Override
        public int getItemViewType(int position) {
            if (position == 0) {
                return VT_HEADER;
            }
            RichArticleParser.Block block = blocks.get(position - 1);
            switch (block.type) {
                case RichArticleParser.TYPE_HEADING:
                    return VT_HEADING;
                case RichArticleParser.TYPE_IMAGE:
                    return VT_IMAGE;
                case RichArticleParser.TYPE_CODE:
                    return VT_CODE;
                case RichArticleParser.TYPE_QUOTE:
                    return VT_QUOTE;
                case RichArticleParser.TYPE_AUDIO:
                    return VT_AUDIO;
                case RichArticleParser.TYPE_VIDEO:
                    return VT_VIDEO;
                case RichArticleParser.TYPE_LIVE:
                    return VT_LIVE;
                case RichArticleParser.TYPE_HR:
                    return VT_HR;
                case RichArticleParser.TYPE_TABLE:
                    return VT_TABLE;
                case RichArticleParser.TYPE_PARAGRAPH:
                case RichArticleParser.TYPE_LIST:
                default:
                    return VT_TEXT;
            }
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            switch (viewType) {
                case VT_HEADER:
                    return new HeaderHolder(inflater.inflate(
                            R.layout.item_article_header, parent, false));
                case VT_HEADING:
                    return new HeadingHolder(inflater.inflate(
                            R.layout.item_article_heading, parent, false));
                case VT_IMAGE:
                    return new ImageHolder(inflater.inflate(
                            R.layout.item_article_block_image, parent, false));
                case VT_CODE:
                    return new CodeHolder(inflater.inflate(
                            R.layout.item_article_code, parent, false));
                case VT_QUOTE:
                    return new QuoteHolder(inflater.inflate(
                            R.layout.item_article_quote, parent, false));
                case VT_AUDIO:
                    return new AudioHolder(inflater.inflate(
                            R.layout.item_article_audio, parent, false));
                case VT_VIDEO:
                    return new VideoHolder(inflater.inflate(
                            R.layout.item_article_video, parent, false));
                case VT_LIVE:
                    return new LiveHolder(inflater.inflate(
                            R.layout.item_article_live, parent, false));
                case VT_HR:
                    return new SimpleHolder(inflater.inflate(
                            R.layout.item_article_hr, parent, false));
                case VT_TABLE:
                    return new TableHolder(inflater.inflate(
                            R.layout.item_article_table, parent, false));
                case VT_TEXT:
                default:
                    return new TextHolder(inflater.inflate(
                            R.layout.item_article_text, parent, false));
            }
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (position == 0) {
                bindHeader((HeaderHolder) holder);
                return;
            }
            final RichArticleParser.Block block = blocks.get(position - 1);
            if (holder instanceof HeadingHolder) {
                HeadingHolder h = (HeadingHolder) holder;
                h.text.setText(Html.fromHtml(block.text, Html.FROM_HTML_MODE_LEGACY));
                float size = block.level <= 1 ? 20f : (block.level == 2 ? 17.5f : 15.5f);
                h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
                int color = parseColor(block.color, getColor(R.color.ink));
                h.text.setTextColor(color);
                h.text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            } else if (holder instanceof TextHolder) {
                TextHolder h = (TextHolder) holder;
                h.text.setText(Html.fromHtml(block.text, Html.FROM_HTML_MODE_LEGACY));
                if (RichArticleParser.TYPE_LIST.equals(block.type)) {
                    h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                    h.text.setLineSpacing(0, 1.5f);
                    h.text.setPadding(dp(22), dp(4), dp(18), dp(4));
                } else {
                    h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    h.text.setLineSpacing(0, 1.6f);
                    h.text.setPadding(dp(18), dp(6), dp(18), dp(6));
                }
            } else if (holder instanceof QuoteHolder) {
                QuoteHolder h = (QuoteHolder) holder;
                h.text.setText(Html.fromHtml(block.text, Html.FROM_HTML_MODE_LEGACY));
            } else if (holder instanceof CodeHolder) {
                CodeHolder h = (CodeHolder) holder;
                if (block.lang != null && !block.lang.trim().isEmpty()) {
                    h.lang.setVisibility(View.VISIBLE);
                    h.lang.setText(getString(R.string.reader_code_lang_format, block.lang.trim()));
                } else {
                    h.lang.setVisibility(View.GONE);
                }
                h.text.setText(block.text);
                final String code = block.text == null ? "" : block.text;
                h.copyButton.setOnClickListener(view -> {
                    if (!code.trim().isEmpty()) {
                        copyToClipboard("code", code, R.string.reader_hint_code_copied);
                    }
                });
            } else if (holder instanceof ImageHolder) {
                final ImageHolder h = (ImageHolder) holder;
                final File file = localFile(block.file);
                if (file == null) {
                    stopImageAnimation(h.image);
                    h.image.setTag(null);
                    h.image.setImageDrawable(null);
                    h.itemView.setVisibility(View.GONE);
                    return;
                }
                h.itemView.setVisibility(View.VISIBLE);
                applyImageWidth(h.image, block.widthPx);
                loadNativeImage(h.image, file, 1280);
                h.itemView.setOnClickListener(view -> {
                    if (block.imageIndex >= 0 && url != null) {
                        Intent intent = new Intent(CollectedArticleReaderActivity.this,
                                ArticleViewerActivity.class);
                        intent.putExtra(ArticleViewerActivity.EXTRA_URL, url);
                        intent.putExtra(ArticleViewerActivity.EXTRA_INDEX, block.imageIndex);
                        startActivity(intent);
                    }
                });
            } else if (holder instanceof AudioHolder) {
                final AudioHolder h = (AudioHolder) holder;
                final int adapterPos = position;
                boolean isCurrent = audioAdapterPos == adapterPos;
                h.title.setText(block.title == null || block.title.isEmpty()
                        ? getString(R.string.reader_top_title) : block.title);
                long shownDuration = isCurrent && audioDurationMs > 0
                        ? audioDurationMs : block.durationMs;
                String sub = formatDuration(shownDuration);
                if (block.subtitle != null && !block.subtitle.trim().isEmpty()) {
                    sub = block.subtitle.trim() + " · " + sub;
                }
                boolean missing = localFile(block.file) == null;
                if (missing) {
                    sub = sub + " · " + getString(R.string.reader_hint_audio_missing);
                }
                h.sub.setText(sub);
                boolean playing = isCurrent && audioPlaying;
                h.playButton.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
                h.playButton.setContentDescription(getString(playing
                        ? R.string.reader_audio_pause_desc
                        : R.string.reader_audio_play_desc));
                h.playButton.setAlpha(missing ? 0.45f : 1f);
                int progress = 0;
                if (isCurrent && audioDurationMs > 0) {
                    progress = (int) Math.max(0, Math.min(1000,
                            1000L * audioPositionMs / audioDurationMs));
                }
                h.progress.setProgress(progress);
                h.playButton.setOnClickListener(view -> {
                    if (missing) {
                        showHint(R.string.reader_hint_audio_missing);
                    } else {
                        toggleAudio(adapterPos, block);
                    }
                });
                h.downloadButton.setAlpha(missing ? 0.45f : 1f);
                h.downloadButton.setOnClickListener(view -> {
                    if (missing) {
                        showHint(R.string.reader_hint_audio_missing);
                    } else {
                        saveMediaFile(localFile(block.file));
                    }
                });
                h.itemView.setOnLongClickListener(view -> {
                    if (missing) {
                        showHint(R.string.reader_hint_audio_missing);
                    } else {
                        showMediaActions(localFile(block.file));
                    }
                    return true;
                });
            } else if (holder instanceof VideoHolder) {
                final VideoHolder h = (VideoHolder) holder;
                File cover = localFile(block.coverFile);
                if (cover != null) {
                    loadImage(h.cover, cover, 1280);
                } else {
                    h.cover.setTag(null);
                    h.cover.setImageDrawable(null);
                }
                if (block.durationMs > 0) {
                    h.badge.setText(getString(R.string.reader_video_badge_format,
                            formatDuration(block.durationMs)));
                } else {
                    h.badge.setText(R.string.reader_video_badge);
                }
                h.itemView.setOnClickListener(view -> playVideo(block));
                h.downloadButton.setOnClickListener(view -> {
                    File file = localFile(block.file);
                    if (file == null) {
                        showHint(R.string.reader_hint_video_missing);
                    } else {
                        saveMediaFile(file);
                    }
                });
                h.itemView.setOnLongClickListener(view -> {
                    File file = localFile(block.file);
                    if (file == null) {
                        showHint(R.string.reader_hint_video_missing);
                    } else {
                        showMediaActions(file);
                    }
                    return true;
                });
            } else if (holder instanceof LiveHolder) {
                final LiveHolder h = (LiveHolder) holder;
                h.badge.setText(R.string.reader_live_badge);
                h.title.setText(block.title == null || block.title.isEmpty()
                        ? getString(R.string.reader_live_badge_generic) : block.title);
                setOptionalText(h.sub, block.subtitle);
                setOptionalText(h.intro, block.intro);
                h.itemView.setOnClickListener(view -> openOriginalInBrowser());
            } else if (holder instanceof TableHolder) {
                bindTable((TableHolder) holder, block);
            }
        }

        private void bindHeader(HeaderHolder h) {
            if (article == null) {
                return;
            }
            h.title.setText(article.title == null || article.title.trim().isEmpty()
                    ? getString(R.string.collected_placeholder_title) : article.title);
            File avatar = localFile(article.avatarFileName);
            boolean hasAccount = article.account != null && !article.account.trim().isEmpty();
            if (hasAccount) {
                h.account.setText(article.account.trim());
                h.account.setVisibility(View.VISIBLE);
            } else {
                h.account.setVisibility(View.GONE);
            }
            if (avatar != null) {
                h.avatar.setVisibility(View.VISIBLE);
                loadImage(h.avatar, avatar, 96);
            } else {
                h.avatar.setTag(null);
                h.avatar.setImageDrawable(null);
                h.avatar.setVisibility(View.GONE);
            }
            if (!hasAccount && avatar == null) {
                h.accountRow.setVisibility(View.GONE);
            } else {
                h.accountRow.setVisibility(View.VISIBLE);
                if (!hasAccount) {
                    h.account.setText("");
                }
            }
        }

        @Override
        public void onViewRecycled(RecyclerView.ViewHolder holder) {
            super.onViewRecycled(holder);
            if (holder instanceof ImageHolder) {
                stopImageAnimation(((ImageHolder) holder).image);
                ((ImageHolder) holder).image.setTag(null);
                ((ImageHolder) holder).image.setImageDrawable(null);
            } else if (holder instanceof VideoHolder) {
                stopImageAnimation(((VideoHolder) holder).cover);
                ((VideoHolder) holder).cover.setTag(null);
                ((VideoHolder) holder).cover.setImageDrawable(null);
            } else if (holder instanceof HeaderHolder) {
                stopImageAnimation(((HeaderHolder) holder).avatar);
                ((HeaderHolder) holder).avatar.setTag(null);
                ((HeaderHolder) holder).avatar.setImageDrawable(null);
            } else if (holder instanceof TableHolder) {
                ((TableHolder) holder).container.removeAllViews();
            }
        }

        @Override
        public void onViewAttachedToWindow(RecyclerView.ViewHolder holder) {
            super.onViewAttachedToWindow(holder);
            if (holder instanceof ImageHolder) {
                startImageAnimation(((ImageHolder) holder).image.getDrawable());
            }
        }

        @Override
        public void onViewDetachedFromWindow(RecyclerView.ViewHolder holder) {
            if (holder instanceof ImageHolder) {
                stopImageAnimation(((ImageHolder) holder).image);
            } else if (holder instanceof VideoHolder) {
                stopImageAnimation(((VideoHolder) holder).cover);
            }
            super.onViewDetachedFromWindow(holder);
        }
    }

    /** 按原文内联样式的 CSS px 宽度显示图片（小图不再撑满正文宽度），未指定则满宽。 */
    private void applyImageWidth(ImageView image, int widthPx) {
        ViewGroup.LayoutParams params = image.getLayoutParams();
        if (params == null) {
            return;
        }
        int target;
        if (widthPx <= 0) {
            target = ViewGroup.LayoutParams.MATCH_PARENT;
        } else {
            int contentWidth = getResources().getDisplayMetrics().widthPixels - dp(36);
            target = Math.max(dp(12), Math.min(dp(widthPx), contentWidth));
        }
        if (params.width != target) {
            params.width = target;
            image.setLayoutParams(params);
        }
    }

    /** 原生表格：固定列宽保证各行列对齐，列数较多时外层横向滚动。 */
    private void bindTable(TableHolder holder, RichArticleParser.Block block) {
        holder.container.removeAllViews();
        List<List<RichArticleParser.TableCell>> rows = block.table;
        if (rows == null || rows.isEmpty()) {
            holder.itemView.setVisibility(View.GONE);
            return;
        }
        holder.itemView.setVisibility(View.VISIBLE);
        int maxCols = 1;
        for (List<RichArticleParser.TableCell> row : rows) {
            int cols = 0;
            for (RichArticleParser.TableCell cell : row) {
                cols += Math.max(1, cell.colspan);
            }
            if (cols > maxCols) {
                maxCols = cols;
            }
        }
        int contentWidth = getResources().getDisplayMetrics().widthPixels - dp(36);
        int colWidth = Math.max(dp(84), contentWidth / maxCols);
        int borderWidth = Math.max(1, Math.round(getResources().getDisplayMetrics().density * 0.5f));
        int borderColor = parseColor("#E8DDD1", getColor(R.color.background));
        for (List<RichArticleParser.TableCell> row : rows) {
            TableRow tableRow = new TableRow(this);
            tableRow.setLayoutParams(new TableLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (RichArticleParser.TableCell cell : row) {
                TextView cellView = new TextView(this);
                int span = Math.max(1, cell.colspan);
                TableRow.LayoutParams lp = new TableRow.LayoutParams(
                        colWidth * span, ViewGroup.LayoutParams.WRAP_CONTENT);
                cellView.setLayoutParams(lp);
                cellView.setText(Html.fromHtml(cell.text == null ? "" : cell.text,
                        Html.FROM_HTML_MODE_LEGACY));
                float size = cell.fontSize > 0
                        ? Math.min(18f, Math.max(11f, cell.fontSize)) : 13.5f;
                cellView.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
                cellView.setTextColor(parseColor(cell.color, getColor(R.color.ink)));
                if (cell.bold) {
                    cellView.setTypeface(Typeface.DEFAULT_BOLD);
                }
                String align = cell.align == null ? "" : cell.align.toLowerCase(Locale.US);
                if (align.contains("center")) {
                    cellView.setGravity(Gravity.CENTER);
                } else if (align.contains("right")) {
                    cellView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                } else {
                    cellView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                }
                cellView.setLineSpacing(0f, 1.35f);
                cellView.setPadding(dp(8), dp(7), dp(8), dp(7));
                cellView.setIncludeFontPadding(false);
                cellView.setTextIsSelectable(true);
                GradientDrawable bg = new GradientDrawable();
                int fallback = cell.header
                        ? parseColor("#F1E8DE", getColor(R.color.background))
                        : getColor(R.color.background);
                bg.setColor(parseColor(cell.background, fallback));
                bg.setStroke(borderWidth, borderColor);
                cellView.setBackground(bg);
                tableRow.addView(cellView);
            }
            holder.container.addView(tableRow);
        }
    }

    private void setOptionalText(TextView view, String text) {
        if (text == null || text.trim().isEmpty()) {
            view.setVisibility(View.GONE);
        } else {
            view.setVisibility(View.VISIBLE);
            view.setText(text.trim());
        }
    }

    private void playVideo(RichArticleParser.Block block) {
        File file = localFile(block.file);
        if (file == null) {
            showHint(R.string.reader_hint_video_missing);
            return;
        }
        ArticleVideoPlayerActivity.start(this, file.getAbsolutePath());
    }

    private static int parseColor(String value, int fallback) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            return Color.parseColor(value);
        } catch (Exception error) {
            return fallback;
        }
    }

    private static final class HeaderHolder extends RecyclerView.ViewHolder {
        final View accountRow;
        final ImageView avatar;
        final TextView account;
        final TextView title;

        HeaderHolder(View itemView) {
            super(itemView);
            accountRow = itemView.findViewById(R.id.headerAccountRow);
            avatar = itemView.findViewById(R.id.headerAvatar);
            account = itemView.findViewById(R.id.headerAccount);
            title = itemView.findViewById(R.id.headerTitle);
        }
    }

    private static final class HeadingHolder extends RecyclerView.ViewHolder {
        final TextView text;

        HeadingHolder(View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.headingText);
        }
    }

    private static final class TextHolder extends RecyclerView.ViewHolder {
        final TextView text;

        TextHolder(View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.blockText);
        }
    }

    private static final class QuoteHolder extends RecyclerView.ViewHolder {
        final TextView text;

        QuoteHolder(View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.quoteText);
        }
    }

    private static final class CodeHolder extends RecyclerView.ViewHolder {
        final TextView lang;
        final TextView text;
        final TextView copyButton;

        CodeHolder(View itemView) {
            super(itemView);
            lang = itemView.findViewById(R.id.codeLang);
            text = itemView.findViewById(R.id.codeText);
            copyButton = itemView.findViewById(R.id.codeCopyButton);
        }
    }

    private static final class ImageHolder extends RecyclerView.ViewHolder {
        final ImageView image;

        ImageHolder(View itemView) {
            super(itemView);
            image = itemView.findViewById(R.id.blockImage);
        }
    }

    private static final class AudioHolder extends RecyclerView.ViewHolder {
        final ImageView playButton;
        final ImageView downloadButton;
        final TextView title;
        final TextView sub;
        final ProgressBar progress;

        AudioHolder(View itemView) {
            super(itemView);
            playButton = itemView.findViewById(R.id.audioPlayButton);
            downloadButton = itemView.findViewById(R.id.audioDownloadButton);
            title = itemView.findViewById(R.id.audioTitle);
            sub = itemView.findViewById(R.id.audioSub);
            progress = itemView.findViewById(R.id.audioProgress);
        }
    }

    private static final class VideoHolder extends RecyclerView.ViewHolder {
        final ImageView cover;
        final ImageView downloadButton;
        final TextView badge;

        VideoHolder(View itemView) {
            super(itemView);
            cover = itemView.findViewById(R.id.videoCover);
            downloadButton = itemView.findViewById(R.id.videoDownloadButton);
            badge = itemView.findViewById(R.id.videoBadge);
        }
    }

    private static final class LiveHolder extends RecyclerView.ViewHolder {
        final TextView badge;
        final TextView title;
        final TextView sub;
        final TextView intro;

        LiveHolder(View itemView) {
            super(itemView);
            badge = itemView.findViewById(R.id.liveBadge);
            title = itemView.findViewById(R.id.liveTitle);
            sub = itemView.findViewById(R.id.liveSub);
            intro = itemView.findViewById(R.id.liveIntro);
        }
    }

    private static final class SimpleHolder extends RecyclerView.ViewHolder {
        SimpleHolder(View itemView) {
            super(itemView);
        }
    }

    private static final class TableHolder extends RecyclerView.ViewHolder {
        final TableLayout container;

        TableHolder(View itemView) {
            super(itemView);
            container = itemView.findViewById(R.id.tableContainer);
        }
    }
}
