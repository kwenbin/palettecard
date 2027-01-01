package com.dsh.palettecard;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 贴图浏览：类似聊天界面的链接管理页。
 * 底部输入框粘贴微信贴图链接并发送，聊天区出现可点击的深色气泡；
 * 点击气泡进入贴图页，长按气泡可删除记录；聊天记录持久化在本地。
 */
public class WeChatLinksActivity extends Activity {

    private static final int THUMB_DECODE_MAX_SIDE = 180;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService thumbExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService classifyExecutor = Executors.newSingleThreadExecutor();
    private final List<WeChatLinkStore.Link> links = new ArrayList<>();
    private boolean classifying;

    private LruCache<String, Bitmap> thumbCache;
    private RecyclerView listView;
    private LinearLayoutManager layoutManager;
    private LinkAdapter adapter;
    private View emptyState;
    private EditText linkInput;
    private TextView hintView;
    private int hintToken;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_wechat_links);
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
        loadLinks();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter == null) {
            return;
        }
        // 从贴图页 / 外部 VIEW 返回后：聊天记录可能新增，离线缓存摘要与首图也可能已更新
        List<WeChatLinkStore.Link> latest = WeChatLinkStore.load(this);
        if (!sameLinks(latest, links)) {
            links.clear();
            links.addAll(latest);
            adapter.notifyDataSetChanged();
            updateEmptyState();
            scrollToBottom();
        } else if (!links.isEmpty()) {
            adapter.notifyDataSetChanged();
        }
    }

    private static boolean sameLinks(List<WeChatLinkStore.Link> first,
            List<WeChatLinkStore.Link> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int i = 0; i < first.size(); i++) {
            WeChatLinkStore.Link a = first.get(i);
            WeChatLinkStore.Link b = second.get(i);
            if (!a.url.equals(b.url) || a.time != b.time) {
                return false;
            }
        }
        return true;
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
        listView = findViewById(R.id.linkList);
        emptyState = findViewById(R.id.emptyState);
        linkInput = findViewById(R.id.linkInput);
        hintView = findViewById(R.id.hintView);
    }

    private void configureViews() {
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        findViewById(R.id.sendButton).setOnClickListener(view -> submitInput());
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

        layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        listView.setLayoutManager(layoutManager);
        adapter = new LinkAdapter();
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

    private void loadLinks() {
        links.clear();
        links.addAll(WeChatLinkStore.load(this));
        adapter.notifyDataSetChanged();
        updateEmptyState();
        scrollToBottom();
    }

    private void updateEmptyState() {
        emptyState.setVisibility(links.isEmpty() ? View.VISIBLE : View.GONE);
        listView.setVisibility(links.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    private void scrollToBottom() {
        if (links.isEmpty()) {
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
            showHint(R.string.wechat_links_invalid);
            return;
        }
        if (CollectedArticleStore.contains(this, url) || CollectedArticleLoader.hasCached(this, url)) {
            linkInput.setText("");
            hideKeyboard();
            CollectedArticleReaderActivity.open(this, url);
            return;
        }
        classifying = true;
        showHint(R.string.collected_detecting);
        final Context appContext = getApplicationContext();
        classifyExecutor.execute(() -> {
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
                        CollectedArticleStore.addOrUpdate(appContext, url, title, result.account);
                        linkInput.setText("");
                        hideKeyboard();
                        CollectedArticleReaderActivity.open(this, url);
                    } else {
                        addLinkBubble(url);
                    }
                });
            } catch (final Throwable error) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    classifying = false;
                    addLinkBubble(url);
                });
            }
        });
    }

    private void addLinkBubble(String url) {
        links.clear();
        links.addAll(WeChatLinkStore.add(this, url));
        linkInput.setText("");
        adapter.notifyDataSetChanged();
        updateEmptyState();
        scrollToBottom();
        hideKeyboard();
    }

    private void deleteLink(WeChatLinkStore.Link target) {
        links.clear();
        links.addAll(WeChatLinkStore.remove(this, target.time));
        // 删除聊天记录的同时，清掉这条链接的离线缓存目录（图片与正文 meta.json）
        WeChatArticleLoader.deleteCache(this, target.url);
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
        adapter.notifyDataSetChanged();
        updateEmptyState();
    }

    private void hideKeyboard() {
        InputMethodManager manager =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(linkInput.getWindowToken(), 0);
        }
    }

    private String formatTime(long time) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(time));
    }

    private static String formatMegabytes(long bytes) {
        return String.format(Locale.US, "%.1f MB", Math.max(0L, bytes) / (1024.0 * 1024.0));
    }

    /** 一键复制链接到系统剪贴板。 */
    private void copyLink(String url) {
        if (url == null) {
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.wechat_links_clip_label), url));
            showHint(R.string.wechat_links_copied);
        }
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
        thumbExecutor.shutdownNow();
        classifyExecutor.shutdownNow();
        if (thumbCache != null) {
            thumbCache.evictAll();
        }
        super.onDestroy();
    }

    /** 绑定左侧方形缩略图：有缓存用第一张图（异步解码 + 内存缓存），否则显示通用占位。 */
    private void bindThumb(LinkHolder holder, String url, File cover) {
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
                // 解码失败保持通用占位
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

    private final class LinkAdapter extends RecyclerView.Adapter<LinkHolder> {

        @Override
        public LinkHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_link_message, parent, false);
            return new LinkHolder(view);
        }

        @Override
        public void onBindViewHolder(LinkHolder holder, int position) {
            WeChatLinkStore.Link link = links.get(position);
            WeChatArticleLoader.CachedInfo cachedInfo =
                    WeChatArticleLoader.cachedInfo(WeChatLinksActivity.this, link.url);
            holder.url.setText(link.url);
            holder.meta.setText(getString(
                    R.string.wechat_links_bubble_meta_format, formatTime(link.time)));
            String account = cachedInfo.account == null ? "" : cachedInfo.account.trim();
            if (account.isEmpty()) {
                holder.account.setVisibility(View.GONE);
                holder.account.setText("");
            } else {
                holder.account.setVisibility(View.VISIBLE);
                holder.account.setText(account);
            }
            if (!cachedInfo.isEmpty()) {
                String cacheLine = getString(R.string.wechat_links_bubble_cache_format,
                        cachedInfo.imageCount, formatMegabytes(cachedInfo.totalBytes));
                holder.cacheRow.setVisibility(View.VISIBLE);
                holder.cacheText.setText(cacheLine);
                holder.bubble.setContentDescription(getString(
                        R.string.wechat_links_bubble_desc_cached_format, link.url, cacheLine));
            } else {
                holder.cacheRow.setVisibility(View.GONE);
                holder.cacheText.setText("");
                holder.bubble.setContentDescription(
                        getString(R.string.wechat_links_bubble_desc_format, link.url));
            }
            bindThumb(holder, link.url, cachedInfo.coverFile);
            holder.copyButton.setOnClickListener(view -> copyLink(link.url));
            holder.bubble.setOnClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= links.size()) {
                    return;
                }
                ArticleActivity.open(WeChatLinksActivity.this, links.get(pos).url);
            });
            holder.bubble.setOnLongClickListener(view -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos < 0 || pos >= links.size()) {
                    return true;
                }
                final WeChatLinkStore.Link target = links.get(pos);
                final WeChatArticleLoader.CachedInfo info =
                        WeChatArticleLoader.cachedInfo(WeChatLinksActivity.this, target.url);
                String title = getString(info.isEmpty()
                        ? R.string.wechat_links_delete_title
                        : R.string.wechat_links_delete_title_cached);
                String message = info.isEmpty()
                        ? getString(R.string.wechat_links_delete_message_nocache)
                        : getString(R.string.wechat_links_delete_message_cached_format,
                                info.imageCount);
                WeChatImageActions.showConfirmDialog(
                        WeChatLinksActivity.this,
                        title,
                        message,
                        getString(R.string.dialog_delete_confirm),
                        () -> deleteLink(target));
                return true;
            });
        }

        @Override
        public void onViewRecycled(LinkHolder holder) {
            super.onViewRecycled(holder);
            holder.thumb.setTag(null);
            holder.thumb.setImageDrawable(null);
        }

        @Override
        public int getItemCount() {
            return links.size();
        }
    }

    private static final class LinkHolder extends RecyclerView.ViewHolder {
        final View bubble;
        final TextView url;
        final TextView account;
        final TextView meta;
        final View cacheRow;
        final TextView cacheText;
        final ImageView copyButton;
        final ImageView thumb;
        final ImageView thumbPlaceholder;

        LinkHolder(View itemView) {
            super(itemView);
            bubble = itemView.findViewById(R.id.bubble);
            url = itemView.findViewById(R.id.linkUrl);
            account = itemView.findViewById(R.id.linkAccount);
            meta = itemView.findViewById(R.id.linkMeta);
            cacheRow = itemView.findViewById(R.id.linkCacheRow);
            cacheText = itemView.findViewById(R.id.linkCache);
            copyButton = itemView.findViewById(R.id.copyLinkButton);
            thumb = itemView.findViewById(R.id.linkThumb);
            thumbPlaceholder = itemView.findViewById(R.id.linkThumbPlaceholder);
        }
    }
}
