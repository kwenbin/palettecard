package com.dsh.palettecard;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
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

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final List<RichArticleParser.Block> blocks = new ArrayList<>();

    private LruCache<String, Bitmap> imageCache;
    private ReaderAdapter adapter;
    private ImageView refreshButton;
    private TextView openOriginalButton;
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
    private boolean loading;
    private int requestSerial;
    private int hintToken;

    // 语音播放（同一时间只播放一段）
    private MediaPlayer mediaPlayer;
    private final Handler audioHandler = new Handler(Looper.getMainLooper());
    private int audioAdapterPos = -1;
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
        currentArticle = article;
        if (url != null) {
            CollectedArticleStore.addOrUpdate(getApplicationContext(), url,
                    article.title, article.account);
        }
        blocks.clear();
        blocks.addAll(article.blocks);
        adapter.setArticle(article);
        showState(STATE_CONTENT);
        readerList.scrollToPosition(0);
    }

    private void showState(int state) {
        loadingState.setVisibility(state == STATE_LOADING ? View.VISIBLE : View.GONE);
        errorState.setVisibility(state == STATE_ERROR ? View.VISIBLE : View.GONE);
        readerList.setVisibility(state == STATE_CONTENT ? View.VISIBLE : View.GONE);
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

    private void openOriginalInBrowser() {
        if (url == null) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            showHint(R.string.reader_hint_no_browser);
        }
    }

    // ---------- 图片加载 ----------

    private void loadImage(final ImageView target, final File file, final int maxSide) {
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

    private File localFile(String fileName) {
        if (url == null || fileName == null || fileName.isEmpty()) {
            return null;
        }
        File file = CollectedArticleLoader.fileFor(this, url, fileName);
        return file.isFile() ? file : null;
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
        audioPreparing = false;
        audioPlaying = false;
        audioPositionMs = 0;
        audioDurationMs = 0;
        if (old >= 0 && adapter != null && old < adapter.getItemCount()) {
            adapter.notifyItemChanged(old);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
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
                float size = block.level <= 1 ? 21f : (block.level == 2 ? 18.5f : 16.5f);
                h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
                int color = parseColor(block.color, getColor(R.color.ink));
                h.text.setTextColor(color);
                h.text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            } else if (holder instanceof TextHolder) {
                TextHolder h = (TextHolder) holder;
                h.text.setText(Html.fromHtml(block.text, Html.FROM_HTML_MODE_LEGACY));
                if (RichArticleParser.TYPE_LIST.equals(block.type)) {
                    h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                    h.text.setLineSpacing(0, 1.55f);
                    h.text.setPadding(dp(24), dp(4), dp(20), dp(4));
                } else {
                    h.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
                    h.text.setLineSpacing(0, 1.65f);
                    h.text.setPadding(dp(20), dp(6), dp(20), dp(6));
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
            } else if (holder instanceof ImageHolder) {
                final ImageHolder h = (ImageHolder) holder;
                final File file = localFile(block.file);
                if (file == null) {
                    h.itemView.setVisibility(View.GONE);
                    return;
                }
                h.itemView.setVisibility(View.VISIBLE);
                loadImage(h.image, file, 1280);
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
            } else if (holder instanceof LiveHolder) {
                final LiveHolder h = (LiveHolder) holder;
                h.badge.setText(R.string.reader_live_badge);
                h.title.setText(block.title == null || block.title.isEmpty()
                        ? getString(R.string.reader_live_badge_generic) : block.title);
                setOptionalText(h.sub, block.subtitle);
                setOptionalText(h.intro, block.intro);
                h.itemView.setOnClickListener(view -> openOriginalInBrowser());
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
                ((ImageHolder) holder).image.setTag(null);
                ((ImageHolder) holder).image.setImageDrawable(null);
            } else if (holder instanceof VideoHolder) {
                ((VideoHolder) holder).cover.setTag(null);
                ((VideoHolder) holder).cover.setImageDrawable(null);
            } else if (holder instanceof HeaderHolder) {
                ((HeaderHolder) holder).avatar.setTag(null);
                ((HeaderHolder) holder).avatar.setImageDrawable(null);
            }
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

        CodeHolder(View itemView) {
            super(itemView);
            lang = itemView.findViewById(R.id.codeLang);
            text = itemView.findViewById(R.id.codeText);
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
        final TextView title;
        final TextView sub;
        final ProgressBar progress;

        AudioHolder(View itemView) {
            super(itemView);
            playButton = itemView.findViewById(R.id.audioPlayButton);
            title = itemView.findViewById(R.id.audioTitle);
            sub = itemView.findViewById(R.id.audioSub);
            progress = itemView.findViewById(R.id.audioProgress);
        }
    }

    private static final class VideoHolder extends RecyclerView.ViewHolder {
        final ImageView cover;
        final TextView badge;

        VideoHolder(View itemView) {
            super(itemView);
            cover = itemView.findViewById(R.id.videoCover);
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
}
