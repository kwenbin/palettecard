package com.dsh.palettecard;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 贴图全屏查看：ViewPager2 左右滑动，ZoomImageView 支持双击/双指缩放与拖动；
 * 长按图片或点右上角按钮弹出“存入主色取色 / 保存到相册”。
 */
public class ArticleViewerActivity extends Activity {

    public static final String EXTRA_URL = "article_url";
    public static final String EXTRA_INDEX = "article_index";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService loadExecutor = Executors.newSingleThreadExecutor();
    private final List<File> files = new ArrayList<>();

    private String url;
    private int currentIndex;
    private ViewPager2 pager;
    private TextView counter;
    private TextView hintView;
    private int hintToken;
    private ViewerAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_article_viewer);
        applyDarkSystemBars();
        url = WeChatUrl.normalize(getIntent().getStringExtra(EXTRA_URL));
        WeChatArticleLoader.Article article =
                url == null ? null : WeChatArticleLoader.loadCached(this, url);
        if (article == null || article.images.isEmpty()) {
            finish();
            return;
        }
        for (WeChatArticleLoader.Image image : article.images) {
            files.add(WeChatArticleLoader.fileFor(this, url, image));
        }
        currentIndex = Math.max(0, Math.min(
                getIntent().getIntExtra(EXTRA_INDEX, 0), files.size() - 1));
        pager = findViewById(R.id.viewerPager);
        counter = findViewById(R.id.viewerCounter);
        hintView = findViewById(R.id.hintView);
        findViewById(R.id.viewerBack).setOnClickListener(view -> finish());
        findViewById(R.id.viewerActions).setOnClickListener(
                view -> showActionsFor(currentIndex));
        adapter = new ViewerAdapter();
        pager.setAdapter(adapter);
        pager.setOffscreenPageLimit(1);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                currentIndex = Math.max(0, Math.min(position, files.size() - 1));
                updateCounter();
            }
        });
        pager.setCurrentItem(currentIndex, false);
        updateCounter();
    }

    private void applyDarkSystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.viewer_background));
        window.setNavigationBarColor(getColor(R.color.viewer_background));
        window.getDecorView().setSystemUiVisibility(0);
    }

    private void updateCounter() {
        counter.setText(getString(R.string.viewer_counter_format, currentIndex + 1, files.size()));
    }

    private void showActionsFor(int index) {
        if (index < 0 || index >= files.size()) {
            return;
        }
        WeChatImageActions.showDialog(this, files.get(index), message -> {
            if (message != null) {
                showHint(message);
            }
        });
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
        loadExecutor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private final class ViewerAdapter extends RecyclerView.Adapter<ViewerHolder> {

        @Override
        public ViewerHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_viewer_page, parent, false);
            return new ViewerHolder(view);
        }

        @Override
        public void onBindViewHolder(ViewerHolder holder, int position) {
            if (position < 0 || position >= files.size()) {
                return;
            }
            final File file = files.get(position);
            final String path = file.getAbsolutePath();
            holder.boundPath = path;
            holder.image.setBitmapAndReset(null);
            holder.image.setOnLongPressListener(() -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) {
                    showActionsFor(pos);
                }
            });
            loadExecutor.execute(() -> {
                Bitmap bitmap = null;
                try {
                    bitmap = ImageLoader.decodeFile(file, 2048).bitmap;
                } catch (Throwable ignored) {
                    // 解码失败保持空白
                }
                final Bitmap result = bitmap;
                mainHandler.post(() -> {
                    if (path.equals(holder.boundPath)) {
                        holder.image.setBitmapAndReset(result);
                    }
                });
            });
        }

        @Override
        public void onViewRecycled(ViewerHolder holder) {
            super.onViewRecycled(holder);
            holder.boundPath = null;
            holder.image.setOnLongPressListener(null);
            holder.image.setBitmapAndReset(null);
        }

        @Override
        public int getItemCount() {
            return files.size();
        }
    }

    private static final class ViewerHolder extends RecyclerView.ViewHolder {
        final ZoomImageView image;
        String boundPath;

        ViewerHolder(View itemView) {
            super(itemView);
            image = itemView.findViewById(R.id.viewerImage);
        }
    }
}
