package com.dsh.palettecard;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 贴图图片的通用操作：长按/点击后弹出“存入主色取色 / 保存到相册”，
 * 同时被贴图浏览页与全屏查看页复用。
 */
public final class WeChatImageActions {

    public interface Listener {
        void onResult(String message);
    }

    private interface Task {
        String run();
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_SOURCES = "sources";
    private static final String KEY_ACTIVE_INDEX = "active_index";
    private static final String PICTURE_FOLDER = "拾色卡";

    private WeChatImageActions() {
    }

    /** 弹出图片操作对话框；操作在后台线程执行，结果通过 listener 回到主线程。 */
    public static void showDialog(Activity activity, File imageFile, Listener listener) {
        if (activity == null || activity.isFinishing() || imageFile == null || !imageFile.isFile()) {
            if (listener != null) {
                listener.onResult(activity == null ? "图片不存在" : activity.getString(R.string.image_action_failed));
            }
            return;
        }
        Context appContext = activity.getApplicationContext();
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_image_actions);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.dimAmount = 0.45f;
            window.setAttributes(attributes);
        }
        View importRow = dialog.findViewById(R.id.importRow);
        View saveRow = dialog.findViewById(R.id.saveRow);
        View cancel = dialog.findViewById(R.id.cancelButton);
        importRow.setOnClickListener(view -> {
            dialog.dismiss();
            runAsync(listener, () -> importToPalette(appContext, imageFile));
        });
        saveRow.setOnClickListener(view -> {
            dialog.dismiss();
            runAsync(listener, () -> saveToGallery(appContext, imageFile));
        });
        cancel.setOnClickListener(view -> dialog.dismiss());
        dialog.show();
        if (window != null) {
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenWidth - dp(activity, 40), dp(activity, 340));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** 删除确认对话框（用于删除贴图浏览里的某条链接记录）。 */
    public static void showConfirmDialog(Activity activity, String title, String message,
            String confirmLabel, Runnable onConfirm) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_confirm);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.dimAmount = 0.45f;
            window.setAttributes(attributes);
        }
        ((android.widget.TextView) dialog.findViewById(R.id.confirmTitle)).setText(title);
        ((android.widget.TextView) dialog.findViewById(R.id.confirmMessage)).setText(message);
        ((android.widget.TextView) dialog.findViewById(R.id.confirmOk)).setText(confirmLabel);
        dialog.findViewById(R.id.confirmCancel).setOnClickListener(view -> dialog.dismiss());
        dialog.findViewById(R.id.confirmOk).setOnClickListener(view -> {
            dialog.dismiss();
            if (onConfirm != null) {
                onConfirm.run();
            }
        });
        dialog.show();
        if (window != null) {
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenWidth - dp(activity, 48), dp(activity, 340));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * 把图片复制到 App 私有的色卡取色照片目录，并把引用追加到保存的 sources 列表里；
     * MainActivity 回到前台时会自动加载新增的照片。重复图片会按内容哈希识别并跳过。
     */
    public static String importToPalette(Context context, File imageFile) {
        Context app = context.getApplicationContext();
        PhotosStore store = new PhotosStore(app);
        PhotosStore.Imported imported = null;
        try {
            imported = store.importFile(imageFile);
            SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String raw = prefs.getString(KEY_SOURCES, "");
            List<String> keys = new ArrayList<>();
            if (raw != null) {
                for (String part : raw.split("\n")) {
                    String key = part.trim();
                    if (!key.isEmpty() && !keys.contains(key)) {
                        keys.add(key);
                    }
                }
            }
            if (keys.contains(imported.key)) {
                store.discard(imported);
                imported = null;
                store.cleanupPending();
                return app.getString(R.string.image_action_import_duplicate);
            }
            store.commit(imported);
            String key = imported.key;
            imported = null;
            keys.add(key);
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) {
                    builder.append('\n');
                }
                builder.append(keys.get(i));
            }
            SharedPreferences.Editor editor = prefs.edit().putString(KEY_SOURCES, builder.toString());
            if (!prefs.contains(KEY_ACTIVE_INDEX)) {
                editor.putInt(KEY_ACTIVE_INDEX, 0);
            }
            editor.apply();
            store.cleanupPending();
            return app.getString(R.string.image_action_imported);
        } catch (Throwable error) {
            if (imported != null) {
                store.discard(imported);
            }
            store.cleanupPending();
            return app.getString(R.string.image_action_import_failed);
        }
    }

    /** 把图片按原始格式写入相册 Pictures/拾色卡（保留原图质量与动图）。 */
    public static String saveToGallery(Context context, File imageFile) {
        Context app = context.getApplicationContext();
        String extension = WeChatArticleLoader.detectImageExtension(imageFile);
        String mime = WeChatArticleLoader.mimeForExtension(extension);
        String name = "wechat_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                + "." + extension;
        ContentResolver resolver = app.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, mime);
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/" + PICTURE_FOLDER);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri item = null;
        boolean success = false;
        try {
            item = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (item == null) {
                throw new IOException("MediaStore insert failed");
            }
            try (InputStream input = new FileInputStream(imageFile);
                 OutputStream output = resolver.openOutputStream(item)) {
                if (output == null) {
                    throw new IOException("Cannot open Gallery output");
                }
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
            }
            ContentValues completed = new ContentValues();
            completed.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(item, completed, null, null);
            success = true;
            return app.getString(R.string.image_action_saved);
        } catch (Throwable error) {
            return app.getString(R.string.image_action_save_failed);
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

    /** 读取已保存到 sources 的本地图片 key 列表（供 MainActivity 同步新增照片时复用）。 */
    public static List<String> readSavedKeys(SharedPreferences prefs) {
        List<String> keys = new ArrayList<>();
        String raw = prefs.getString(KEY_SOURCES, "");
        if (raw != null) {
            for (String part : raw.split("\n")) {
                String key = part.trim();
                if (!key.isEmpty() && !keys.contains(key)) {
                    keys.add(key);
                }
            }
        }
        return keys;
    }

    private static void runAsync(Listener listener, Task task) {
        Thread thread = new Thread(() -> {
            String message;
            try {
                message = task.run();
            } catch (Throwable error) {
                message = null;
            }
            final String result = message;
            MAIN.post(() -> {
                if (listener != null) {
                    listener.onResult(result == null ? "操作失败，请稍后再试" : result);
                }
            });
        }, "wechat-image-action");
        thread.start();
    }

    private static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }
}
