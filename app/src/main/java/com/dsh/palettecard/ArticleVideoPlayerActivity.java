package com.dsh.palettecard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Window;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;

/** 文章收藏里的离线视频播放页：直接播放已下载到本地的 mp4 文件。 */
public class ArticleVideoPlayerActivity extends Activity {

    public static final String EXTRA_PATH = "video_path";

    private VideoView videoView;

    public static void start(Context context, String path) {
        Intent intent = new Intent(context, ArticleVideoPlayerActivity.class);
        intent.putExtra(EXTRA_PATH, path);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video_player);
        Window window = getWindow();
        window.setStatusBarColor(0xFF000000);
        window.setNavigationBarColor(0xFF000000);
        window.getDecorView().setSystemUiVisibility(0);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        String path = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PATH);
        if (path == null || !new File(path).isFile()) {
            Toast.makeText(this, R.string.video_player_error, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        videoView = findViewById(R.id.videoView);
        videoView.setOnPreparedListener(player -> {
            try {
                player.setLooping(false);
                videoView.start();
            } catch (Throwable ignored) {
                // 播放失败由错误监听处理
            }
        });
        videoView.setOnErrorListener((player, what, extra) -> {
            Toast.makeText(this, R.string.video_player_error, Toast.LENGTH_SHORT).show();
            finish();
            return true;
        });
        videoView.setOnCompletionListener(player -> finish());
        videoView.setVideoPath(path);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (videoView != null && videoView.isPlaying()) {
            videoView.pause();
        }
    }

    @Override
    protected void onDestroy() {
        if (videoView != null) {
            try {
                videoView.stopPlayback();
            } catch (Throwable ignored) {
                // 忽略停止播放异常
            }
        }
        super.onDestroy();
    }
}
