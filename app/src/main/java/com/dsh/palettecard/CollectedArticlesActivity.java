package com.dsh.palettecard;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 文章收藏：聊天式的公众号文章收藏管理页。
 * 底部粘贴链接发送（自动识别文章/贴图类型），气泡显示文章标题；右上角搜索可按标题、账号和正文内容过滤；
 * 长按气泡可删除记录及离线缓存，点击进入离线文章阅读页。
 */
public class CollectedArticlesActivity extends Activity {

    private static final int THUMB_DECODE_MAX_SIDE = 180;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor();
    private final List<CollectedArticleStore.Entry> allLinks = new ArrayList<>();
    private final List<CollectedArticleStore.Entry> visibleLinks = new ArrayList<>();
    private final Map<String, String> searchTextCache = new ConcurrentHashMap<>();

    private LruCache<String, Bitmap> thumbCache;
    private RecyclerView listView;
    private LinearLayoutManager layoutManager;
    private ArticleAdapter adapter;
    private View emptyState;
    private TextView emptyTitle;
    private TextView emptyBody;
    private TextView emptyExample;
    private EditText linkInput;
    private TextView hintView;
    private View searchToggle;
    private View searchBar;
    private EditText searchInput;
    private int hintToken;
    private int searchToken;
    private boolean classifying;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_collected_articles);
        applySystemBars();
        int cacheKb = (int) Math.min(8 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 16);
        thumbCache = new LruCache<String, Bitmap>(Math.max(1024, cacheKb)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        bindViews();
        configureViews();
        loadLinks(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter == null) {
            return;
        }
        List<CollectedArticleStore.Entry> latest = CollectedArticleStore.load(this);
        if (!sameLinks(latest, allLinks)) {
            reloadLinks(false);
        } else if (!visibleLinks.isEmpty()) {
            adapter.notifyDataSetChanged();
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
        listView = findViewById(R.id.articleList);
        emptyState = findViewById(R.id.emptyState);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptyBody = findViewById(R.id.emptyBody);
        emptyExample = findViewById(R.id.emptyExample);
        linkInput = findViewById(R.id.linkInput);
        hintView = findViewById(R.id.hintView);
        searchToggle = findViewById(R.id.searchToggle);
        searchBar = findViewById(R.id.searchBar);
        searchInput = findViewById(R.id.searchInput);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        findViewById(R.id.sendButton).setOnClickListener(view -> submitInput());
        findViewById(R.id.searchClose).setOnClickListener(view -> closeSearch());
        searchToggle.setOnClickListener(view -> openSearch());
        linkInput.setOnEditorActionListener((view, actionId, event) -> {
            boolean enterDown = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || enterDown) {
                submitInput();
                return true;
            }
            return false;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                onQueryChanged(s == null ? "" : s.toString());
            }
        });
        layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        listView.setLayoutManager(layoutManager);
        adapter = new ArticleAdapter();
        listView.setAdapter(adapter);
        disableFocusHighlight(listView);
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

    private void loadLinks(boolean scroll) {
        reloadLinks(scroll);
    }

    private void reloadLinks(boolean scroll) {
        allLinks.clear();
        allLinks.addAll(CollectedArticleStore.load(this));
        searchTextCache.clear();
        String query = getSearchQuery();
        if (query.isEmpty()) {
            searchToken++;
            visibleLinks.clear();
            visibleLinks.addAll(allLinks);
            adapter.notifyDataSetChanged();
            updateEmptyState();
            if (scroll) {
                scrollToBottom();
            }
        } else {
            onQueryChanged(query);
        }
    }

    private String getSearchQuery() {
        if (searchInput == null || searchInput.getText() == null) {
            return "";
        }
        return searchInput.getText().toString().trim();
    }

    private static boolean sameLinks(List<CollectedArticleStore.Entry> first,
            List<CollectedArticleStore.Entry> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int i = 0; i < first.size(); i++) {
            CollectedArticleStore.Entry a = first.get(i);
            CollectedArticleStore.Entry b = second.get(i);
            if (!a.url.equals(b.url) || a.time != b.time || !a.title.equals(b.title)
                    || !a.account.equals(b.account)) {
                return false;
            }
        }
        return true;
    }

    private void openSearch() {
        searchBar.setVisibility(View.VISIBLE);
        searchInput.requestFocus();
        searchInput.postDelayed(() -> {
            InputMethodManager manager =
                    (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (manager != null) {
                manager.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 120);
    }

    private void closeSearch() {
        searchBar.setVisibility(View.GONE);
        searchInput.setText("");
        hideKeyboard(searchInput);
        searchToken++;
        visibleLinks.clear();
        visibleLinks.addAll(allLinks);
        adapter.notifyDataSetChanged();
        updateEmptyState();
    }

    private void hideKeyboard(View target) {
        InputMethodManager manager =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (manager != null && target != null) {
            manager.hideSoftInputFromWindow(target.getWindowToken(), 0);
        }
    }

    private void onQueryChanged(String rawQuery) {
        final String query = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        final int token = ++searchToken;
        if (query.isEmpty()) {
            visibleLinks.clear();
            visibleLinks.addAll(allLinks);
            adapter.notifyDataSetChanged();
            updateEmptyState();
            return;
        }
        final List<CollectedArticleStore.Entry> snapshot = new ArrayList<>(allLinks);
        final Context appContext = getApplicationContext();
        ioExecutor.execute(() -> {
            List<CollectedArticleStore.Entry> matched = new ArrayList<>();
            for (CollectedArticleStore.Entry entry : snapshot) {
                boolean hit = entry.title.toLowerCase(Locale.ROOT).contains(query)
                        || entry.account.toLowerCase(Locale.ROOT).contains(query)
                        || entry.url.toLowerCase(Locale.ROOT).contains(query);
                if (!hit) {
                    String content = searchTextCache.get(entry.url);
                    if (content == null) {
                        content = CollectedArticleLoader.readSearchText(appContext, entry.url);
                        searchTextCache.put(entry.url, content == null ? "" : content);
                    }
                    hit = content.toLowerCase(Locale.ROOT).contains(query);
                }
                if (hit) {
                    matched.add(entry);
                }
            }
            final List<CollectedArticleStore.Entry> result = matched;
            mainHandler.post(() -> {
                if (token != searchToken || isFinishing() || isDestroyed()) {
                    return;
                }
                visibleLinks.clear();
                visibleLinks.addAll(result);
                adapter.notifyDataSetChanged();
                updateEmptyState();
                if (!result.isEmpty()) {
                    listView.scrollToPosition(0);
                }
            });
        });
    }

    private void updateEmptyState() {
        boolean empty = visibleLinks.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        if (!empty) {
            return;
        }
        boolean searching = !getSearchQuery().isEmpty();
        if (searching) {
            emptyTitle.setText(R.string.collected_search_empty_title);
            emptyBody.setText(R.string.collected_search_empty_body);
            emptyExample.setVisibility(View.GONE);
        } else {
            emptyTitle.setText(R.string.collected_empty_title);
            emptyBody.setText(R.string.collected_empty_body);
            emptyExample.setVisibility(View.VISIBLE);
        }
    }

    private void scrollToBottom() {
        if (visibleLinks.isEmpty()) {
            return;
        }
        listView.post(() -> {
            if (!isFinishing() && adapter.getItemCount() > 0) {
                listView.smoothScrollToPosition(adapter.getItemCount() - 1);
            }
        });
    }

    private void submitInput() {
        if (classifying) {
            return;
        }
        String raw = linkInput.getText() == null ? "" : linkInput.getText().toString().trim();
        final String url = WeChatUrl.extract(raw);
        if (url == null) {
            showHint(R.string.collected_invalid);
            return;
        }
        if (CollectedArticleStore.contains(this, url)) {
            linkInput.setText("");
            hideKeyboard(linkInput);
            reloadLinks(true);
            return;
        }
        classifying = true;
        showHint(R.string.collected_detecting);
        ioExecutor.execute(() -> {
            try {
                final WeChatLinkClassifier.Result result = WeChatLinkClassifier.classify(url);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    classifying = false;
                    if (result.type == WeChatHtmlParser.PageType.ARTICLE) {
                        String title = result.title.trim().isEmpty()
                                ? getString(R.string.collected_placeholder_title)
                                : result.title.trim();
                        CollectedArticleStore.addOrUpdate(appContext(), url, title, result.account);
                        linkInput.setText("");
                        hideKeyboard(linkInput);
                        reloadLinks(true);
                        showHint(R.string.collected_added_article);
                    } else if (result.type == WeChatHtmlParser.PageType.PICTURE) {
                        WeChatLinkStore.add(appContext(), url);
                        linkInput.setText("");
                        hideKeyboard(linkInput);
                        showHint(R.string.collected_added_picture);
                    } else {
                        showHint(R.string.collected_type_failed);
                    }
                });
            } catch (final Throwable error) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    classifying = false;
                    showHint(R.string.collected_type_failed);
                });
            }
        });
    }

    private Context appContext() {
        return getApplicationContext();
    }

    private void deleteEntry(CollectedArticleStore.Entry entry) {
        CollectedArticleStore.remove(this, entry.time);
        CollectedArticleLoader.deleteCache(this, entry.url);
        searchTextCache.remove(entry.url);
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
        reloadLinks(false);
    }

    private void copyLink(String url) {
        if (url == null) {
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.collected_clip_label), url));
            showHint(R.string.collected_copied);
        }
    }

    private String formatTime(long time) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(time));
    }

    private static String formatMegabytes(long bytes) {
        return String.format(Locale.US, "%.1f MB", Math.max(0L, bytes) / (1024.0 * 1024.0));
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

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
        super.onDestroy();
    }

    private void bindThumb(ArticleHolder holder, String url, File cover) {
        holder.thumb.setTag(null);
        if (cover == null || !cover.isFile()) {
            holder.thumb.setImageDrawable(null);
            holder.thumb.setVisibility(View.GONE);
            holder.thumbPlaceholder.setVisibility(View.VISIBLE);
            return;
        }
        final String key = url + "|" + cover.getAbsolutePath() + "|"
                + cover.lastModified() + "|" + cover.length();
        holder.thumb.setTag(key);
        Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            holder.thumb.setImageBitmap(cached);
            holder.thumb.setVisibility(View.VISIBLE);
            holder.thumbPlaceholder.setVisibility(View.GONE);
            return;
        }
        holder.thumb.setImageDrawable(null);
        holder.thumb.setVisibility(View.GONE);
        holder.thumbPlaceholder.setVisibility(View.VISIBLE);
        final File file = cover;
        thumbExecutor.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = ImageLoader.decodeFile(file, THUMB_DECODE_MAX_SIDE).bitmap;
            } catch (Throwable ignored) {
                // 解码失败保持占位
            }
            if (bitmap != null) {
                thumbCache.put(key, bitmap);
            }
            final Bitmap result = bitmap;
            mainHandler.post(() -> {
                if (result == null || isFinishing() || isDestroyed()) {
                    return;
                }
                if (key.equals(holder.thumb.getTag())) {
                    holder.thumb.setImageBitmap(result);
                    holder.thumb.setVisibility(View.VISIBLE);
                    holder.thumbPlaceholder.setVisibility(View.GONE);
                }
            });
        });
    }

    private final class ArticleAdapter extends RecyclerView.Adapter<ArticleHolder> {

        @Override
        public ArticleHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_collected_article, parent, false);
            return new ArticleHolder(view);
        }

        @Override
        public void onBindViewHolder(ArticleHolder holder, int position) {
            final CollectedArticleStore.Entry entry = visibleLinks.get(position);
            CollectedArticleLoader.Summary summary =
                    CollectedArticleLoader.summary(CollectedArticlesActivity.this, entry.url);
            String title = entry.title;
            if (title == null || title.trim().isEmpty()) {
                title = summary != null && !summary.title.trim().isEmpty()
                        ? summary.title
                        : getString(R.string.collected_placeholder_title);
            }
            holder.title.setText(title);
            String account = entry.account;
            if (account == null || account.trim().isEmpty()) {
                account = summary != null ? summary.account : "";
            }
            if (account == null || account.trim().isEmpty()) {
                holder.account.setVisibility(View.GONE);
                holder.account.setText("");
            } else {
                holder.account.setVisibility(View.VISIBLE);
                holder.account.setText(account.trim());
            }
            holder.meta.setText(getString(
                    R.string.collected_bubble_meta_format, formatTime(entry.time)));
            if (summary != null) {
                String cacheLine;
                if (summary.imageCount == 0 && summary.audioCount == 0
                        && summary.videoCount == 0) {
                    cacheLine = getString(R.string.collected_bubble_cache_no_media_format,
                            formatMegabytes(summary.totalBytes));
                } else {
                    cacheLine = getString(R.string.collected_bubble_cache_format,
                            summary.imageCount, summary.audioCount, summary.videoCount,
                            formatMegabytes(summary.totalBytes));
                }
                holder.cacheRow.setVisibility(View.VISIBLE);
                holder.cacheText.setText(cacheLine);
                holder.bubble.setContentDescription(getString(
                        R.string.collected_bubble_desc_cached_format, title, cacheLine));
            } else {
                holder.cacheRow.setVisibility(View.GONE);
                holder.cacheText.setText("");
                holder.bubble.setContentDescription(
                        getString(R.string.collected_bubble_desc_format, title));
            }
            bindThumb(holder, entry.url, summary == null ? null : summary.coverFile);
            holder.copyButton.setOnClickListener(view -> copyLink(entry.url));
            holder.bubble.setOnClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= visibleLinks.size()) {
                    return;
                }
                CollectedArticleReaderActivity.open(
                        CollectedArticlesActivity.this, visibleLinks.get(pos).url);
            });
            holder.bubble.setOnLongClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= visibleLinks.size()) {
                    return true;
                }
                final CollectedArticleStore.Entry target = visibleLinks.get(pos);
                final CollectedArticleLoader.Summary info =
                        CollectedArticleLoader.summary(CollectedArticlesActivity.this, target.url);
                String dialogTitle = getString(info == null
                        ? R.string.collected_delete_title
                        : R.string.collected_delete_title_cached);
                String dialogMessage = getString(info == null
                        ? R.string.collected_delete_message_nocache
                        : R.string.collected_delete_message_cached);
                WeChatImageActions.showConfirmDialog(
                        CollectedArticlesActivity.this,
                        dialogTitle, dialogMessage,
                        getString(R.string.dialog_delete_confirm),
                        () -> deleteEntry(target));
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
            return visibleLinks.size();
        }
    }

    private static final class ArticleHolder extends RecyclerView.ViewHolder {
        final View bubble;
        final TextView title;
        final TextView account;
        final TextView meta;
        final View cacheRow;
        final TextView cacheText;
        final ImageView copyButton;
        final ImageView thumb;
        final ImageView thumbPlaceholder;

        ArticleHolder(View itemView) {
            super(itemView);
            bubble = itemView.findViewById(R.id.collectBubble);
            title = itemView.findViewById(R.id.collectedTitle);
            account = itemView.findViewById(R.id.collectedAccount);
            meta = itemView.findViewById(R.id.collectedMeta);
            cacheRow = itemView.findViewById(R.id.collectedCacheRow);
            cacheText = itemView.findViewById(R.id.collectedCache);
            copyButton = itemView.findViewById(R.id.collectCopyButton);
            thumb = itemView.findViewById(R.id.collectThumb);
            thumbPlaceholder = itemView.findViewById(R.id.collectThumbPlaceholder);
        }
    }
}
