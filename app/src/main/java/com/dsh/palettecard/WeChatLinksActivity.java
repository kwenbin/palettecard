package com.dsh.palettecard;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 贴图浏览：类似聊天界面的链接管理页。
 * 底部输入框粘贴微信贴图链接并发送，聊天区出现可点击的深色气泡；
 * 点击气泡进入贴图页，长按气泡可删除记录；聊天记录持久化在本地。
 */
public class WeChatLinksActivity extends Activity {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<WeChatLinkStore.Link> links = new ArrayList<>();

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
        bindViews();
        configureViews();
        loadLinks();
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
        String raw = linkInput.getText() == null ? "" : linkInput.getText().toString().trim();
        String url = WeChatUrl.extract(raw);
        if (url == null) {
            showHint(R.string.wechat_links_invalid);
            return;
        }
        links.clear();
        links.addAll(WeChatLinkStore.add(this, url));
        linkInput.setText("");
        adapter.notifyDataSetChanged();
        updateEmptyState();
        scrollToBottom();
        hideKeyboard();
    }

    private void deleteLink(long time) {
        links.clear();
        links.addAll(WeChatLinkStore.remove(this, time));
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
        super.onDestroy();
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
            holder.url.setText(link.url);
            holder.meta.setText(getString(
                    R.string.wechat_links_bubble_meta_format, formatTime(link.time)));
            holder.bubble.setContentDescription(
                    getString(R.string.wechat_links_bubble_desc_format, link.url));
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
                WeChatImageActions.showConfirmDialog(
                        WeChatLinksActivity.this,
                        getString(R.string.wechat_links_delete_title),
                        getString(R.string.wechat_links_delete_message),
                        getString(R.string.dialog_delete_confirm),
                        () -> deleteLink(target.time));
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return links.size();
        }
    }

    private static final class LinkHolder extends RecyclerView.ViewHolder {
        final View bubble;
        final TextView url;
        final TextView meta;

        LinkHolder(View itemView) {
            super(itemView);
            bubble = itemView.findViewById(R.id.bubble);
            url = itemView.findViewById(R.id.linkUrl);
            meta = itemView.findViewById(R.id.linkMeta);
        }
    }
}
