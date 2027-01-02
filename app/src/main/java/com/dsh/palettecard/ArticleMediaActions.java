package com.dsh.palettecard;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 文章离线语音 / 视频的操作：保存到系统“下载/拾色卡”目录，
 * 长按卡片时弹出操作确认框，下载按钮点击后直接保存。
 */
public final class ArticleMediaActions {

    public interface Listener {
        void onResult(String message);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SAVE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final String FOLDER = "拾色卡";

    private ArticleMediaActions() {
    }

    public static boolean isAudioFile(File file) {
        if (file == null) {
            return false;
        }
        String lower = file.getName().toLowerCase(Locale.US);
        return lower.endsWith(".mp3") || lower.endsWith(".m4a")
                || lower.endsWith(".aac") || lower.endsWith(".wav")
                || lower.endsWith(".ogg");
    }

    /** 弹出语音 / 视频操作对话框；保存操作在后台线程执行，结果回到主线程。 */
    public static void showDialog(final Activity activity, final File file, final Listener listener) {
        if (activity == null || activity.isFinishing() || file == null || !file.isFile()) {
            if (listener != null) {
                listener.onResult(activity == null
                        ? "文件不存在，未能保存"
                        : activity.getString(R.string.reader_media_missing));
            }
            return;
        }
        final boolean audio = isAudioFile(file);
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_media_actions);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.dimAmount = 0.45f;
            window.setAttributes(attributes);
        }
        TextView title = dialog.findViewById(R.id.mediaActionsTitle);
        title.setText(audio ? R.string.reader_media_audio_title : R.string.reader_media_video_title);
        View saveRow = dialog.findViewById(R.id.mediaSaveRow);
        View cancel = dialog.findViewById(R.id.mediaCancelButton);
        saveRow.setOnClickListener(view -> {
            dialog.dismiss();
            saveAsync(activity, file, listener);
        });
        cancel.setOnClickListener(view -> dialog.dismiss());
        dialog.show();
        if (window != null) {
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenWidth - dp(activity, 40), dp(activity, 340));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 后台保存到系统“下载/拾色卡”，完成后在主线程回调提示文案。 */
    public static void saveAsync(final Context context, final File file, final Listener listener) {
        if (context == null || file == null || !file.isFile()) {
            if (listener != null) {
                listener.onResult(context == null
                        ? "文件不存在，未能保存"
                        : context.getString(R.string.reader_media_missing));
            }
            return;
        }
        final Context appContext = context.getApplicationContext();
        SAVE_EXECUTOR.execute(() -> {
            final String message = saveToDownloads(appContext, file);
            MAIN.post(() -> {
                if (listener != null) {
                    listener.onResult(message);
                }
            });
        });
    }

    private static String saveToDownloads(Context context, File file) {
        boolean audio = isAudioFile(file);
        String extension = extensionOf(file, audio ? "mp3" : "mp4");
        String mime = mimeFor(extension, audio);
        String prefix = audio ? "wechat_audio_" : "wechat_video_";
        String name = prefix
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                + "." + extension;
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, mime);
        values.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri item = null;
        boolean success = false;
        try {
            item = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (item == null) {
                throw new IOException("MediaStore insert failed");
            }
            try (InputStream input = new FileInputStream(file);
                 OutputStream output = resolver.openOutputStream(item)) {
                if (output == null) {
                    throw new IOException("Cannot open Downloads output");
                }
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
            }
            ContentValues completed = new ContentValues();
            completed.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(item, completed, null, null);
            success = true;
            return context.getString(R.string.reader_media_saved);
        } catch (Throwable error) {
            return context.getString(R.string.reader_media_save_failed);
        } finally {
            if (!success && item != null) {
                try {
                    resolver.delete(item, null, null);
                } catch (RuntimeException ignored) {
                    // 清理失败不覆盖原始结果
                }
            }
        }
    }

    private static String extensionOf(File file, String fallback) {
        String name = file == null ? "" : file.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.US);
            if (ext.matches("[a-z0-9]{2,5}")) {
                return ext;
            }
        }
        return fallback;
    }

    private static String mimeFor(String extension, boolean audio) {
        switch (extension) {
            case "mp3":
                return "audio/mpeg";
            case "m4a":
                return "audio/mp4";
            case "aac":
                return "audio/aac";
            case "wav":
                return "audio/wav";
            case "ogg":
                return "audio/ogg";
            case "mp4":
                return "video/mp4";
            case "webm":
                return "video/webm";
            default:
                return audio ? "audio/mpeg" : "video/mp4";
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }
}
