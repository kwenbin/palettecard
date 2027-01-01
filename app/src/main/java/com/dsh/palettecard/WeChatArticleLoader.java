package com.dsh.palettecard;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 微信贴图文章的抓取与离线缓存：
 * - 缓存目录：filesDir/wechat_articles/<规范化链接的 SHA-256>/
 * - 图片下载到同一目录（img_001.jpg ...），元数据写入 meta.json；
 * - 再次打开同一链接时优先直接读取本地缓存，离线也能浏览已下载的图片。
 */
public final class WeChatArticleLoader {

    public static final String STAGE_FETCH = "fetch";
    public static final String STAGE_DOWNLOAD = "download";

    public interface ProgressListener {
        void onProgress(String stage, int done, int total, String title);
    }

    public static final class Image {
        public final String remoteUrl;
        public final String fileName;

        public Image(String remoteUrl, String fileName) {
            this.remoteUrl = remoteUrl;
            this.fileName = fileName;
        }
    }

    public static final class Article {
        public final String url;
        public final String title;
        /** 贴图 / 文章正文文字（保留换行）；没有文字时为空字符串。 */
        public final String text;
        /** 发布账号名称；取不到时为空字符串。 */
        public final String account;
        /** 本地头像文件名（位于该链接缓存目录下）；没有头像时为空字符串。 */
        public final String avatarFileName;
        public final long fetchedAt;
        public final List<Image> images;
        public int failedCount;

        Article(String url, String title, String text, String account, String avatarFileName,
                long fetchedAt, List<Image> images) {
            this.url = url;
            this.title = title;
            this.text = text == null ? "" : text;
            this.account = account == null ? "" : account;
            this.avatarFileName = avatarFileName == null ? "" : avatarFileName;
            this.fetchedAt = fetchedAt;
            this.images = images;
        }
    }

    /** 一条链接当前离线缓存的摘要：图片张数、缓存目录总字节数、用作缩略图的首张图片、账号名与头像。 */
    public static final class CachedInfo {
        public final int imageCount;
        public final long totalBytes;
        public final File coverFile;
        public final String account;
        public final File avatarFile;

        CachedInfo(int imageCount, long totalBytes, File coverFile, String account, File avatarFile) {
            this.imageCount = imageCount;
            this.totalBytes = totalBytes;
            this.coverFile = coverFile;
            this.account = account == null ? "" : account;
            this.avatarFile = avatarFile;
        }

        public boolean isEmpty() {
            return imageCount <= 0;
        }
    }

    private static final CachedInfo EMPTY_CACHE = new CachedInfo(0, 0L, null, "", null);

    private static final String TAG = "WeChatArticleLoader";
    private static final String ARTICLES_DIR = "wechat_articles";
    private static final String META_FILE = "meta.json";
    private static final String DEFAULT_TITLE = "微信贴图";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";
    private static final int MAX_HTML_BYTES = 12 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 30 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 30000;
    /** 单张图片下载失败（网络抖动 / 超时）时的尝试次数。 */
    private static final int DOWNLOAD_ATTEMPTS = 2;

    private WeChatArticleLoader() {
    }

    public static File articleDir(Context context, String url) {
        File base = new File(context.getApplicationContext().getFilesDir(), ARTICLES_DIR);
        return new File(base, WeChatUrl.cacheKey(url));
    }

    public static File fileFor(Context context, String url, Image image) {
        return new File(articleDir(context, url), image.fileName);
    }

    /** 读取本地缓存（只保留文件仍存在的图片）；没有可用缓存时返回 null。 */
    public static Article loadCached(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return null;
        }
        File dir = articleDir(context, url);
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return null;
        }
        try {
            String metaText = readTextFile(meta, 1024 * 1024);
            JSONObject json = new JSONObject(metaText);
            String title = json.optString("title", DEFAULT_TITLE);
            String postText = json.optString("text", "");
            String account = json.optString("account", "");
            String avatarName = json.optString("avatarFile", "");
            if (avatarName.isEmpty() || avatarName.contains("/") || avatarName.contains("\\")
                    || !new File(dir, avatarName).isFile()) {
                avatarName = "";
            }
            long fetchedAt = json.optLong("fetchedAt", 0L);
            JSONArray array = json.optJSONArray("images");
            List<Image> images = new ArrayList<>();
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String remote = item.optString("remoteUrl", "");
                    String fileName = item.optString("fileName", "");
                    if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\")) {
                        continue;
                    }
                    if (new File(dir, fileName).isFile()) {
                        images.add(new Image(remote, fileName));
                    }
                }
            }
            if (images.isEmpty()) {
                return null;
            }
            return new Article(
                    url, title.isEmpty() ? DEFAULT_TITLE : title, postText, account, avatarName,
                    fetchedAt, images);
        } catch (Exception error) {
            return null;
        }
    }

    /**
     * 读取某条链接的离线缓存摘要（不联网）。没有可用缓存（meta.json 缺失 / 图片已被清理）时返回空摘要。
     */
    public static CachedInfo cachedInfo(Context context, String rawUrl) {
        Article article = loadCached(context, rawUrl);
        if (article == null || article.images.isEmpty()) {
            return EMPTY_CACHE;
        }
        File dir = articleDir(context, article.url);
        long total = 0L;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    total += file.length();
                }
            }
        }
        File cover = fileFor(context, article.url, article.images.get(0));
        if (!cover.isFile()) {
            cover = null;
        }
        File avatar = null;
        if (!article.avatarFileName.isEmpty()) {
            File candidate = new File(dir, article.avatarFileName);
            if (candidate.isFile()) {
                avatar = candidate;
            }
        }
        return new CachedInfo(article.images.size(), total, cover, article.account, avatar);
    }

    /** 删除某条链接的整个离线缓存目录（图片、正文 meta.json 等）；没有缓存时返回 false。 */
    public static boolean deleteCache(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return false;
        }
        return deleteRecursively(articleDir(context, url));
    }

    private static boolean deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return false;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return file.delete();
    }

    /**
     * 联网获取文章 HTML、解析图片并逐张下载到本地缓存，全部完成后写入 meta.json。
     * 下载失败的图片会被跳过；一张都没有下载成功时抛出 IOException。
     */
    public static Article fetchAndCache(Context context, String rawUrl, ProgressListener listener)
            throws IOException {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            throw new IOException("链接格式不正确");
        }
        if (listener != null) {
            listener.onProgress(STAGE_FETCH, 0, 0, null);
        }
        // 微信偶尔会对首次请求返回验证页或空壳页（没有图片），失败时稍等再试一次。
        WeChatHtmlParser.Parsed parsed = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String html = httpGetText(url);
            parsed = WeChatHtmlParser.parse(html);
            if (!parsed.imageUrls.isEmpty()) {
                break;
            }
            if (attempt == 0) {
                try {
                    Thread.sleep(700);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (parsed == null) {
            throw new IOException("没有找到图片");
        }
        String title = parsed.title == null ? "" : parsed.title.trim();
        if (title.isEmpty()) {
            title = DEFAULT_TITLE;
        }
        if (parsed.imageUrls.isEmpty()) {
            throw new IOException("没有找到图片");
        }

        File dir = articleDir(context, url);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建缓存目录");
        }
        int total = parsed.imageUrls.size();
        List<Image> images = new ArrayList<>();
        Set<String> keepNames = new HashSet<>();
        int failures = 0;
        String referer = originOf(url) + "/";
        for (int i = 0; i < total; i++) {
            if (listener != null) {
                listener.onProgress(STAGE_DOWNLOAD, i, total, title);
            }
            String remote = parsed.imageUrls.get(i);
            File temp = new File(dir, String.format(Locale.US, "img_%03d.tmp", i + 1));
            boolean downloaded = false;
            for (int attempt = 0; attempt < DOWNLOAD_ATTEMPTS && !downloaded; attempt++) {
                try {
                    downloadImage(remote, referer, temp);
                    downloaded = true;
                } catch (Throwable error) {
                    Log.w(TAG, "download image #" + (i + 1) + " attempt " + (attempt + 1)
                            + " failed: " + error.getClass().getSimpleName() + ": "
                            + error.getMessage());
                    //noinspection ResultOfMethodCallIgnored
                    temp.delete();
                    if (attempt + 1 < DOWNLOAD_ATTEMPTS) {
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            if (!downloaded) {
                failures++;
                continue;
            }
            try {
                String ext = detectImageExtension(temp);
                String name = String.format(Locale.US, "img_%03d.%s", i + 1, ext);
                File target = new File(dir, name);
                if (target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                if (!temp.renameTo(target)) {
                    copyFile(temp, target);
                    //noinspection ResultOfMethodCallIgnored
                    temp.delete();
                }
                images.add(new Image(remote, name));
                keepNames.add(name);
            } catch (Throwable error) {
                failures++;
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
        if (listener != null) {
            listener.onProgress(STAGE_DOWNLOAD, total, total, title);
        }
        if (images.isEmpty()) {
            cleanupStaleFiles(dir, keepNames);
            throw new IOException("图片下载失败");
        }
        String avatarFileName = downloadAvatar(dir, parsed.avatarUrl, referer, keepNames);
        cleanupStaleFiles(dir, keepNames);
        long now = System.currentTimeMillis();
        Article article = new Article(url, title, parsed.text, parsed.account, avatarFileName,
                now, images);
        article.failedCount = failures;
        writeMeta(dir, article);
        return article;
    }

    /** 下载账号头像到缓存目录（失败不影响主体内容），返回本地文件名；失败返回空字符串。 */
    private static String downloadAvatar(File dir, String avatarUrl, String referer,
            Set<String> keepNames) {
        if (avatarUrl == null || avatarUrl.isEmpty()) {
            return "";
        }
        File temp = new File(dir, "avatar.tmp");
        boolean downloaded = false;
        for (int attempt = 0; attempt < DOWNLOAD_ATTEMPTS && !downloaded; attempt++) {
            try {
                downloadImage(avatarUrl, referer, temp);
                downloaded = true;
            } catch (Throwable error) {
                Log.w(TAG, "download avatar attempt " + (attempt + 1) + " failed: "
                        + error.getClass().getSimpleName() + ": " + error.getMessage());
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                if (attempt + 1 < DOWNLOAD_ATTEMPTS) {
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        if (!downloaded) {
            return "";
        }
        try {
            String ext = detectImageExtension(temp);
            String name = "avatar." + ext;
            File target = new File(dir, name);
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            if (!temp.renameTo(target)) {
                copyFile(temp, target);
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            keepNames.add(name);
            return name;
        } catch (Throwable error) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return "";
        }
    }

    // ---------- 网络 ----------

    private static HttpURLConnection openConnection(String urlString, String referer, String accept)
            throws IOException {
        return openConnection(urlString, referer, accept,
                CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    private static HttpURLConnection openConnection(String urlString, String referer, String accept,
            int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String current = urlString;
        for (int redirect = 0; redirect < 5; redirect++) {
            HttpURLConnection connection = (HttpURLConnection) new URL(current).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
            connection.setRequestProperty("Referer", referer);
            connection.setRequestProperty("Connection", "close");
            int code = connection.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("重定向失败");
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                connection.disconnect();
                throw new IOException("HTTP " + code);
            }
            return connection;
        }
        throw new IOException("重定向次数过多");
    }

    /** 联网获取页面 HTML（供链接类型识别与公众号文章收藏复用）。 */
    public static String fetchHtml(String url) throws IOException {
        return httpGetText(url);
    }

    /** 带超时的页面/样式获取，供离线快照抓取样式时限制等待时间。 */
    public static String fetchHtml(String url, int connectTimeoutMs, int readTimeoutMs)
            throws IOException {
        return httpGetText(url, connectTimeoutMs, readTimeoutMs);
    }

    private static String httpGetText(String url) throws IOException {
        return httpGetText(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    private static String httpGetText(String url, int connectTimeoutMs, int readTimeoutMs)
            throws IOException {
        HttpURLConnection connection = openConnection(
                url, "https://mp.weixin.qq.com/",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                connectTimeoutMs, readTimeoutMs);
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            int total = 0;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_HTML_BYTES) {
                    break;
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
    }

    private static void downloadImage(String imageUrl, String referer, File target) throws IOException {
        String url = imageUrl;
        if (url.startsWith("http://")) {
            url = "https://" + url.substring("http://".length());
        }
        HttpURLConnection connection = openConnection(
                url, referer, "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
        try (InputStream input = connection.getInputStream();
             OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            int total = 0;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_IMAGE_BYTES) {
                    throw new IOException("图片过大");
                }
                output.write(buffer, 0, read);
            }
            if (total == 0) {
                throw new IOException("图片为空");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String originOf(String url) {
        try {
            URL parsed = new URL(url);
            return parsed.getProtocol() + "://" + parsed.getHost();
        } catch (Exception error) {
            return "https://mp.weixin.qq.com";
        }
    }

    // ---------- 文件与元数据 ----------

    private static void writeMeta(File dir, Article article) throws IOException {
        try {
            JSONObject json = new JSONObject();
            json.put("url", article.url);
            json.put("title", article.title);
            json.put("text", article.text);
            json.put("account", article.account);
            json.put("avatarFile", article.avatarFileName);
            json.put("fetchedAt", article.fetchedAt);
            JSONArray array = new JSONArray();
            for (Image image : article.images) {
                JSONObject item = new JSONObject();
                item.put("remoteUrl", image.remoteUrl);
                item.put("fileName", image.fileName);
                array.put(item);
            }
            json.put("images", array);
            File temp = new File(dir, META_FILE + ".tmp");
            try (OutputStream output = new FileOutputStream(temp)) {
                output.write(json.toString().getBytes(StandardCharsets.UTF_8));
            }
            File target = new File(dir, META_FILE);
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            if (!temp.renameTo(target)) {
                copyFile(temp, target);
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        } catch (Exception error) {
            throw new IOException("保存缓存信息失败", error);
        }
    }

    private static void cleanupStaleFiles(File dir, Set<String> keepNames) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            if (META_FILE.equals(name) || keepNames.contains(name)) {
                continue;
            }
            if (file.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private static String readTextFile(File file, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8 * 1024];
            int read;
            int total = 0;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    break;
                }
                output.write(buffer, 0, read);
            }
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void copyFile(File source, File target) throws IOException {
        try (InputStream input = new FileInputStream(source);
             OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
    }

    // ---------- 图片格式 ----------

    /** 通过文件头判断图片扩展名（jpg / png / gif / webp / bmp），无法识别时返回 "jpg"。 */
    public static String detectImageExtension(File file) {
        byte[] header = new byte[12];
        int read = 0;
        try (InputStream input = new FileInputStream(file)) {
            int count;
            while (read < header.length) {
                count = input.read(header, read, header.length - read);
                if (count < 0) {
                    break;
                }
                read += count;
            }
        } catch (Exception ignored) {
            return "jpg";
        }
        if (read >= 3) {
            int b0 = header[0] & 0xFF;
            int b1 = header[1] & 0xFF;
            int b2 = header[2] & 0xFF;
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
                return "jpg";
            }
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E) {
                return "png";
            }
            if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) {
                return "gif";
            }
            if (b0 == 0x42 && b1 == 0x4D) {
                return "bmp";
            }
        }
        if (read >= 12) {
            String riff = new String(header, 0, 4, StandardCharsets.US_ASCII);
            String webp = new String(header, 8, 4, StandardCharsets.US_ASCII);
            if ("RIFF".equals(riff) && "WEBP".equals(webp)) {
                return "webp";
            }
        }
        return "jpg";
    }

    public static String mimeForExtension(String extension) {
        String ext = extension == null ? "" : extension.toLowerCase(Locale.US);
        switch (ext) {
            case "png":
                return "image/png";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "bmp":
                return "image/bmp";
            case "jpg":
            case "jpeg":
            default:
                return "image/jpeg";
        }
    }
}
