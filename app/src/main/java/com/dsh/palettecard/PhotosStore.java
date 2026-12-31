package com.dsh.palettecard;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;

/**
 * 已添加照片的本地持久化存储：
 * - 从系统照片选择器选中的图片会复制到 filesDir/photos，文件名为内容 SHA-256，天然去重；
 * - 导入过程中的临时文件放在 filesDir/photo_pending，成功后才移入 photos；
 * - 取消选择、读取失败、重复或中断导入时清理临时文件；移除照片或恢复失败时删除对应文件，
 *   并在每次加载 / 移除后清理 photos 目录里没有被引用的孤儿文件。
 */
public final class PhotosStore {

    public static final String KEY_PREFIX = "local:";
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final String PENDING_DIR = "photo_pending";
    private static final String PHOTOS_DIR = "photos";

    private final File photosDir;
    private final File pendingDir;

    public PhotosStore(Context context) {
        File files = context.getFilesDir();
        photosDir = new File(files, PHOTOS_DIR);
        pendingDir = new File(files, PENDING_DIR);
    }

    /** 一次导入中的临时文件及其内容哈希对应的最终文件名。 */
    public static final class Imported {
        public final File pendingFile;
        public final String name;
        public final String key;

        Imported(File pendingFile, String name) {
            this.pendingFile = pendingFile;
            this.name = name;
            this.key = KEY_PREFIX + name;
        }
    }

    public static boolean isLocalKey(String key) {
        return key != null && key.startsWith(KEY_PREFIX);
    }

    public File fileForKey(String key) {
        if (!isLocalKey(key)) {
            return null;
        }
        String name = key.substring(KEY_PREFIX.length());
        if (name.isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        return new File(photosDir, name);
    }

    /** 把选择器返回的 Uri 复制到 pending 目录，同时计算内容哈希作为最终文件名。 */
    public Imported importUri(ContentResolver resolver, Uri uri) throws IOException {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Cannot open input stream");
            }
            return importStream(input);
        }
    }

    /** 把一个本地图片文件（例如贴图浏览里缓存的微信图片）导入到 pending 目录。 */
    public Imported importFile(File sourceFile) throws IOException {
        try (InputStream input = new FileInputStream(sourceFile)) {
            return importStream(input);
        }
    }

    private Imported importStream(InputStream input) throws IOException {
        if (!pendingDir.exists() && !pendingDir.mkdirs()) {
            throw new IOException("Cannot create pending directory");
        }
        File temp = new File(pendingDir, "import_" + System.nanoTime() + ".tmp");
        MessageDigest digest = sha256();
        boolean success = false;
        try {
            try (OutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
            }
            String name = toHex(digest.digest()) + ".img";
            success = true;
            return new Imported(temp, name);
        } finally {
            if (!success) {
                deleteQuietly(temp);
            }
        }
    }

    /** 丢弃一次未提交的导入，删除临时文件。 */
    public void discard(Imported imported) {
        if (imported != null) {
            deleteQuietly(imported.pendingFile);
        }
    }

    /** 把 pending 文件移动到 photos 目录并返回最终文件；失败时清理临时文件并抛异常。 */
    public File commit(Imported imported) throws IOException {
        if (!photosDir.exists() && !photosDir.mkdirs()) {
            throw new IOException("Cannot create photos directory");
        }
        File target = new File(photosDir, imported.name);
        if (target.exists()) {
            deleteQuietly(target);
        }
        if (imported.pendingFile.renameTo(target)) {
            return target;
        }
        // rename 失败时退化为复制。
        boolean ok = false;
        try (InputStream in = new FileInputStream(imported.pendingFile);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            ok = true;
        } finally {
            deleteQuietly(imported.pendingFile);
            if (!ok) {
                deleteQuietly(target);
            }
        }
        if (!ok) {
            throw new IOException("Cannot commit import");
        }
        return target;
    }

    public void deleteByKey(String key) {
        File file = fileForKey(key);
        if (file != null) {
            deleteQuietly(file);
        }
    }

    /** 清空导入中的临时目录（应用启动、导入批次结束、取消选择时调用）。 */
    public void cleanupPending() {
        deleteChildren(pendingDir);
    }

    /** 删除 photos 目录中没有被任何已保存照片引用的文件。 */
    public void cleanupOrphans(Collection<String> keepKeys) {
        File[] files = photosDir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isFile()) {
                String key = KEY_PREFIX + file.getName();
                if (keepKeys == null || !keepKeys.contains(key)) {
                    deleteQuietly(file);
                }
            }
        }
    }

    private static void deleteChildren(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                deleteChildren(file);
            }
            deleteQuietly(file);
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 unavailable", error);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }
}
