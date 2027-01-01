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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 公众号文章收藏的抓取、资源下载（图片 / 语音 / 视频 / 头像 / 封面）与离线缓存管理：
 * - 缓存目录与贴图浏览共用 filesDir/wechat_articles/<链接 SHA-256>/（便于复用图片查看器与删除逻辑）；
 * - meta.json 里保存 type=article、标题/账号/头像、正文块 blocks（供离线还原排版）与全文 plainText（供搜索）。
 */
public final class CollectedArticleLoader {

    public static final String STAGE_FETCH = "fetch";
    public static final String STAGE_DOWNLOAD = "download";

    public interface ProgressListener {
        void onProgress(String stage, int done, int total, String title);
    }

    public static final class CollectedArticle {
        public final String url;
        public final String title;
        public final String account;
        public final String avatarFileName;
        public final String coverFileName;
        /** 离线 HTML 快照文件名（原版排版）；没有快照时为空字符串。 */
        public final String htmlFile;
        public final String plainText;
        public final long fetchedAt;
        public final List<WeChatArticleLoader.Image> images;
        public final List<RichArticleParser.Block> blocks;
        public final int imageCount;
        public final int audioCount;
        public final int videoCount;
        public final int failedCount;

        CollectedArticle(String url, String title, String account, String avatarFileName,
                String coverFileName, String htmlFile, String plainText, long fetchedAt,
                List<WeChatArticleLoader.Image> images, List<RichArticleParser.Block> blocks,
                int failedCount) {
            this.url = url;
            this.title = title;
            this.account = account;
            this.avatarFileName = avatarFileName == null ? "" : avatarFileName;
            this.coverFileName = coverFileName == null ? "" : coverFileName;
            this.htmlFile = htmlFile == null ? "" : htmlFile;
            this.plainText = plainText == null ? "" : plainText;
            this.fetchedAt = fetchedAt;
            this.images = images;
            this.blocks = blocks;
            this.failedCount = failedCount;
            int img = 0;
            int aud = 0;
            int vid = 0;
            for (RichArticleParser.Block block : blocks) {
                if (RichArticleParser.TYPE_IMAGE.equals(block.type)) {
                    img++;
                } else if (RichArticleParser.TYPE_AUDIO.equals(block.type)) {
                    aud++;
                } else if (RichArticleParser.TYPE_VIDEO.equals(block.type)) {
                    vid++;
                }
            }
            this.imageCount = img;
            this.audioCount = aud;
            this.videoCount = vid;
        }
    }

    /** 文章离线缓存摘要（给文章收藏聊天列表用）。 */
    public static final class Summary {
        public final String title;
        public final String account;
        public final int imageCount;
        public final int audioCount;
        public final int videoCount;
        public final long totalBytes;
        public final File coverFile;
        public final File avatarFile;

        Summary(String title, String account, int imageCount, int audioCount, int videoCount,
                long totalBytes, File coverFile, File avatarFile) {
            this.title = title == null ? "" : title;
            this.account = account == null ? "" : account;
            this.imageCount = imageCount;
            this.audioCount = audioCount;
            this.videoCount = videoCount;
            this.totalBytes = totalBytes;
            this.coverFile = coverFile;
            this.avatarFile = avatarFile;
        }
    }

    private static final String TAG = "CollectedArticleLoader";
    private static final String META_FILE = "meta.json";
    private static final String DEFAULT_TITLE = "公众号文章";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";
    private static final int CONNECT_TIMEOUT_MS = 20000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final long MAX_IMAGE_BYTES = 30L * 1024 * 1024;
    private static final long MAX_AUDIO_BYTES = 50L * 1024 * 1024;
    private static final long MAX_VIDEO_BYTES = 150L * 1024 * 1024;
    private static final int MAX_PLAIN_TEXT = 60000;

    private CollectedArticleLoader() {
    }

    public static File dirFor(Context context, String url) {
        return WeChatArticleLoader.articleDir(context, url);
    }

    public static File fileFor(Context context, String url, String fileName) {
        return new File(dirFor(context, url), fileName);
    }

    public static boolean deleteCache(Context context, String rawUrl) {
        return WeChatArticleLoader.deleteCache(context, rawUrl);
    }

    // ---------- 读取缓存 ----------

    public static CollectedArticle loadCached(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return null;
        }
        File dir = dirFor(context, url);
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return null;
        }
        try {
            JSONObject json = new JSONObject(readTextFile(meta, 4 * 1024 * 1024));
            if (!"article".equals(json.optString("type", ""))) {
                return null;
            }
            String title = json.optString("title", DEFAULT_TITLE);
            if (title.trim().isEmpty()) {
                title = DEFAULT_TITLE;
            }
            String account = json.optString("account", "");
            String avatarName = metaFileName(dir, json.optString("avatarFile", ""));
            String coverName = metaFileName(dir, json.optString("coverFile", ""));
            String htmlName = metaFileName(dir, json.optString("htmlFile", ""));
            String plainText = json.optString("plainText", "");
            long fetchedAt = json.optLong("fetchedAt", 0L);
            int failedCount = json.optInt("failedCount", 0);
            List<WeChatArticleLoader.Image> images = new ArrayList<>();
            JSONArray imageArray = json.optJSONArray("images");
            if (imageArray != null) {
                for (int i = 0; i < imageArray.length(); i++) {
                    JSONObject item = imageArray.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String remote = item.optString("remoteUrl", "");
                    String fileName = item.optString("fileName", "");
                    if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\")) {
                        continue;
                    }
                    if (new File(dir, fileName).isFile()) {
                        images.add(new WeChatArticleLoader.Image(remote, fileName));
                    }
                }
            }
            List<RichArticleParser.Block> blocks = new ArrayList<>();
            JSONArray blockArray = json.optJSONArray("blocks");
            if (blockArray != null) {
                for (int i = 0; i < blockArray.length(); i++) {
                    JSONObject item = blockArray.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    RichArticleParser.Block block = blockFromJson(item);
                    if (!block.file.isEmpty() && !new File(dir, block.file).isFile()) {
                        block.file = "";
                        if (RichArticleParser.TYPE_IMAGE.equals(block.type)) {
                            block.imageIndex = -1;
                        }
                    }
                    if (!block.coverFile.isEmpty() && !new File(dir, block.coverFile).isFile()) {
                        block.coverFile = "";
                    }
                    if (RichArticleParser.TYPE_IMAGE.equals(block.type)
                            && block.imageIndex >= images.size()) {
                        block.imageIndex = -1;
                    }
                    blocks.add(block);
                }
            }
            if (blocks.isEmpty()) {
                return null;
            }
            return new CollectedArticle(url, title, account, avatarName, coverName, htmlName,
                    plainText, fetchedAt, images, blocks, failedCount);
        } catch (Exception error) {
            return null;
        }
    }

    public static boolean hasCached(Context context, String rawUrl) {
        return loadCached(context, rawUrl) != null;
    }

    /** 给聊天列表用的离线缓存摘要；没有离线缓存时返回 null。 */
    public static Summary summary(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return null;
        }
        File dir = dirFor(context, url);
        File meta = new File(dir, META_FILE);
        if (!meta.isFile()) {
            return null;
        }
        try {
            JSONObject json = new JSONObject(readTextFile(meta, 4 * 1024 * 1024));
            if (!"article".equals(json.optString("type", ""))) {
                return null;
            }
            JSONArray blocks = json.optJSONArray("blocks");
            if (blocks == null || blocks.length() == 0) {
                return null;
            }
            int images = 0;
            int audios = 0;
            int videos = 0;
            for (int i = 0; i < blocks.length(); i++) {
                JSONObject block = blocks.optJSONObject(i);
                if (block == null) {
                    continue;
                }
                String type = block.optString("type", "");
                if (RichArticleParser.TYPE_IMAGE.equals(type)) {
                    images++;
                } else if (RichArticleParser.TYPE_AUDIO.equals(type)) {
                    audios++;
                } else if (RichArticleParser.TYPE_VIDEO.equals(type)) {
                    videos++;
                }
            }
            long total = 0L;
            File[] files = dir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isFile()) {
                        total += file.length();
                    }
                }
            }
            File cover = null;
            JSONArray imageArray = json.optJSONArray("images");
            if (imageArray != null) {
                for (int i = 0; i < imageArray.length(); i++) {
                    JSONObject item = imageArray.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String name = metaFileName(dir, item.optString("fileName", ""));
                    if (!name.isEmpty()) {
                        cover = new File(dir, name);
                        break;
                    }
                }
            }
            if (cover == null) {
                String coverName = metaFileName(dir, json.optString("coverFile", ""));
                if (!coverName.isEmpty()) {
                    cover = new File(dir, coverName);
                }
            }
            String avatarName = metaFileName(dir, json.optString("avatarFile", ""));
            File avatar = avatarName.isEmpty() ? null : new File(dir, avatarName);
            return new Summary(json.optString("title", ""), json.optString("account", ""),
                    images, audios, videos, total, cover, avatar);
        } catch (Exception error) {
            return null;
        }
    }

    /** 读取全文搜索索引文本（plainText）；没有缓存时返回空字符串。 */
    public static String readSearchText(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return "";
        }
        File meta = new File(dirFor(context, url), META_FILE);
        if (!meta.isFile()) {
            return "";
        }
        try {
            JSONObject json = new JSONObject(readTextFile(meta, 4 * 1024 * 1024));
            if (!"article".equals(json.optString("type", ""))) {
                return "";
            }
            return json.optString("plainText", "");
        } catch (Exception error) {
            return "";
        }
    }

    // ---------- 抓取与下载 ----------

    public static CollectedArticle fetchAndCache(Context context, String rawUrl,
            ProgressListener listener) throws IOException {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            throw new IOException("链接格式不正确");
        }
        if (listener != null) {
            listener.onProgress(STAGE_FETCH, 0, 0, null);
        }
        RichArticleParser.Parsed parsed = null;
        String pageHtml = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            pageHtml = WeChatArticleLoader.fetchHtml(url);
            parsed = RichArticleParser.parse(pageHtml);
            if (!parsed.blocks.isEmpty()) {
                break;
            }
            if (attempt == 0) {
                sleepQuietly(600);
            }
        }
        if (parsed == null || parsed.blocks.isEmpty()) {
            throw new IOException("没有找到文章正文");
        }
        String title = parsed.title == null ? "" : parsed.title.trim();
        if (title.isEmpty()) {
            title = DEFAULT_TITLE;
        }
        String account = parsed.account == null ? "" : parsed.account.trim();
        if (listener != null) {
            listener.onProgress(STAGE_FETCH, 0, 0, title);
        }
        File dir = dirFor(context, url);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建缓存目录");
        }
        String referer = "https://mp.weixin.qq.com/";
        Set<String> keepNames = new HashSet<>();
        keepNames.add(META_FILE);
        int failures = 0;
        int total = parsed.imageCount + parsed.audioCount + parsed.videoCount;
        int done = 0;
        if (listener != null) {
            listener.onProgress(STAGE_DOWNLOAD, 0, total, title);
        }
        List<WeChatArticleLoader.Image> images = new ArrayList<>();
        Map<String, String> imageFileByUrl = new HashMap<>();
        Map<String, Integer> imageIndexByUrl = new HashMap<>();
        Map<String, String> audioFileByUrl = new HashMap<>();
        Map<String, VideoFiles> videoFilesByUrl = new HashMap<>();
        int uniqueAudio = 0;
        int uniqueVideo = 0;

        for (RichArticleParser.Block block : parsed.blocks) {
            if (RichArticleParser.TYPE_IMAGE.equals(block.type)) {
                String remote = block.remoteUrl;
                if (remote == null || remote.isEmpty()) {
                    block.file = "";
                    block.imageIndex = -1;
                    failures++;
                } else if (imageFileByUrl.containsKey(remote)) {
                    block.file = imageFileByUrl.get(remote);
                    block.imageIndex = imageIndexByUrl.get(remote);
                } else {
                    int seq = images.size() + 1;
                    String name = downloadResource(dir, remote, referer,
                            String.format(Locale.US, "img_%03d", seq), true, "jpg",
                            MAX_IMAGE_BYTES, keepNames);
                    if (!name.isEmpty()) {
                        images.add(new WeChatArticleLoader.Image(remote, name));
                        imageFileByUrl.put(remote, name);
                        imageIndexByUrl.put(remote, images.size() - 1);
                        block.file = name;
                        block.imageIndex = images.size() - 1;
                    } else {
                        block.file = "";
                        block.imageIndex = -1;
                        failures++;
                    }
                }
                done++;
                if (listener != null) {
                    listener.onProgress(STAGE_DOWNLOAD, done, total, title);
                }
            } else if (RichArticleParser.TYPE_AUDIO.equals(block.type)) {
                String remote = block.remoteUrl;
                if (remote == null || remote.isEmpty()) {
                    block.file = "";
                    failures++;
                } else if (audioFileByUrl.containsKey(remote)) {
                    block.file = audioFileByUrl.get(remote);
                } else {
                    uniqueAudio++;
                    String name = downloadResource(dir, remote, referer,
                            String.format(Locale.US, "audio_%03d", uniqueAudio), false, "mp3",
                            MAX_AUDIO_BYTES, keepNames);
                    if (!name.isEmpty()) {
                        audioFileByUrl.put(remote, name);
                        block.file = name;
                    } else {
                        block.file = "";
                        failures++;
                    }
                }
                done++;
                if (listener != null) {
                    listener.onProgress(STAGE_DOWNLOAD, done, total, title);
                }
            } else if (RichArticleParser.TYPE_VIDEO.equals(block.type)) {
                String remote = block.remoteUrl;
                if (remote == null || remote.isEmpty()) {
                    block.file = "";
                    // 没有解析到视频流时仍尝试保存封面
                    downloadVideoCover(dir, block, referer, keepNames, ++uniqueVideo);
                    failures++;
                } else if (videoFilesByUrl.containsKey(remote)) {
                    VideoFiles files = videoFilesByUrl.get(remote);
                    block.file = files.video;
                    block.coverFile = files.cover;
                } else {
                    uniqueVideo++;
                    VideoFiles files = new VideoFiles();
                    files.video = downloadResource(dir, remote, referer,
                            String.format(Locale.US, "video_%03d", uniqueVideo), false, "mp4",
                            MAX_VIDEO_BYTES, keepNames);
                    downloadVideoCover(dir, block, referer, keepNames, uniqueVideo);
                    // downloadVideoCover 会把封面文件名写到 block.coverFile
                    files.cover = block.coverFile;
                    if (files.video.isEmpty()) {
                        failures++;
                    }
                    videoFilesByUrl.put(remote, files);
                    block.file = files.video;
                }
                done++;
                if (listener != null) {
                    listener.onProgress(STAGE_DOWNLOAD, done, total, title);
                }
            }
        }

        // 直播/视频号卡片封面（不计入主进度）
        int liveSeq = 0;
        for (RichArticleParser.Block block : parsed.blocks) {
            if (RichArticleParser.TYPE_LIVE.equals(block.type)
                    && block.coverUrl != null && !block.coverUrl.isEmpty()) {
                liveSeq++;
                String name = downloadResource(dir, block.coverUrl, referer,
                        String.format(Locale.US, "live_%03d", liveSeq), true, "jpg",
                        MAX_IMAGE_BYTES, keepNames);
                block.coverFile = name;
            }
        }

        // 账号头像
        String avatarFileName = "";
        if (parsed.avatarUrl != null && !parsed.avatarUrl.isEmpty()) {
            avatarFileName = downloadResource(dir, parsed.avatarUrl, referer, "avatar",
                    true, "jpg", MAX_IMAGE_BYTES, keepNames);
        }
        // 文章没有正文图片时，用 og:image 作为聊天列表缩略图
        String coverName = "";
        if (images.isEmpty() && parsed.coverUrl != null && !parsed.coverUrl.isEmpty()) {
            coverName = downloadResource(dir, parsed.coverUrl, referer, "cover",
                    true, "jpg", MAX_IMAGE_BYTES, keepNames);
        }

        // 生成浏览器式离线快照（article.html + 本地 CSS + 资源引用改写），失败时降级为纯精简阅读
        String htmlFileName = "";
        try {
            htmlFileName = ArticleSnapshotBuilder.build(pageHtml, url, title, account,
                    avatarFileName, images, parsed.blocks, dir, keepNames);
        } catch (Throwable error) {
            Log.w(TAG, "build snapshot failed: " + error.getClass().getSimpleName()
                    + ": " + error.getMessage());
            htmlFileName = "";
        }
        cleanupStaleFiles(dir, keepNames);
        long now = System.currentTimeMillis();
        String plainText = truncate(parsed.plainText, MAX_PLAIN_TEXT);
        CollectedArticle article = new CollectedArticle(url, title, account, avatarFileName,
                coverName, htmlFileName, plainText, now, images, parsed.blocks, failures);
        writeMeta(dir, article);
        if (listener != null) {
            listener.onProgress(STAGE_DOWNLOAD, total, total, title);
        }
        return article;
    }

    private static final class VideoFiles {
        String video = "";
        String cover = "";
    }

    private static void downloadVideoCover(File dir, RichArticleParser.Block block, String referer,
            Set<String> keepNames, int seq) {
        if (block.coverUrl == null || block.coverUrl.isEmpty()) {
            block.coverFile = "";
            return;
        }
        block.coverFile = downloadResource(dir, block.coverUrl, referer,
                String.format(Locale.US, "video_%03d_cover", seq), true, "jpg",
                MAX_IMAGE_BYTES, keepNames);
    }

    /** 下载单个资源到缓存目录（失败自动重试一次），返回最终文件名；失败返回空字符串。 */
    private static String downloadResource(File dir, String remoteUrl, String referer,
            String baseName, boolean detectExt, String forcedExt, long maxBytes,
            Set<String> keepNames) {
        if (remoteUrl == null || remoteUrl.isEmpty()) {
            return "";
        }
        File temp = new File(dir, baseName + ".tmp");
        boolean downloaded = false;
        for (int attempt = 0; attempt < 2 && !downloaded; attempt++) {
            try {
                downloadFile(remoteUrl, referer, temp, maxBytes);
                downloaded = true;
            } catch (Throwable error) {
                Log.w(TAG, "download " + baseName + " attempt " + (attempt + 1) + " failed: "
                        + error.getClass().getSimpleName() + ": " + error.getMessage());
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                if (attempt == 0) {
                    sleepQuietly(400);
                }
            }
        }
        if (!downloaded) {
            return "";
        }
        try {
            String ext = detectExt ? WeChatArticleLoader.detectImageExtension(temp) : forcedExt;
            String name = baseName + "." + ext;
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

    private static void downloadFile(String urlString, String referer, File target, long maxBytes)
            throws IOException {
        String current = urlString;
        if (current.startsWith("http://")) {
            current = "https://" + current.substring("http://".length());
        }
        for (int redirect = 0; redirect < 5; redirect++) {
            HttpURLConnection connection =
                    (HttpURLConnection) new URL(current).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "*/*");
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
            try (InputStream input = connection.getInputStream();
                 OutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                long total = 0;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new IOException("资源过大");
                    }
                    output.write(buffer, 0, read);
                }
                if (total == 0) {
                    throw new IOException("资源为空");
                }
            } finally {
                connection.disconnect();
            }
            return;
        }
        throw new IOException("重定向次数过多");
    }

    // ---------- 元数据读写 ----------

    private static void writeMeta(File dir, CollectedArticle article) throws IOException {
        try {
            JSONObject json = new JSONObject();
            json.put("type", "article");
            json.put("url", article.url);
            json.put("title", article.title);
            json.put("text", truncate(article.plainText, 20000));
            json.put("plainText", article.plainText);
            json.put("account", article.account);
            json.put("avatarFile", article.avatarFileName);
            json.put("coverFile", article.coverFileName);
            json.put("htmlFile", article.htmlFile);
            json.put("snapshotVersion", article.htmlFile.isEmpty() ? 0 : 1);
            json.put("fetchedAt", article.fetchedAt);
            json.put("failedCount", article.failedCount);
            JSONArray imageArray = new JSONArray();
            for (WeChatArticleLoader.Image image : article.images) {
                JSONObject item = new JSONObject();
                item.put("remoteUrl", image.remoteUrl);
                item.put("fileName", image.fileName);
                imageArray.put(item);
            }
            json.put("images", imageArray);
            JSONArray blockArray = new JSONArray();
            for (RichArticleParser.Block block : article.blocks) {
                blockArray.put(blockToJson(block));
            }
            json.put("blocks", blockArray);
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
            throw new IOException("保存文章缓存失败", error);
        }
    }

    private static JSONObject blockToJson(RichArticleParser.Block block) throws Exception {
        JSONObject json = new JSONObject();
        json.put("type", block.type);
        if (!block.text.isEmpty()) {
            json.put("text", block.text);
        }
        if (block.level != 0) {
            json.put("level", block.level);
        }
        if (!block.color.isEmpty()) {
            json.put("color", block.color);
        }
        if (!block.remoteUrl.isEmpty()) {
            json.put("remoteUrl", block.remoteUrl);
        }
        if (!block.file.isEmpty()) {
            json.put("file", block.file);
        }
        if (!block.coverUrl.isEmpty()) {
            json.put("coverUrl", block.coverUrl);
        }
        if (!block.coverFile.isEmpty()) {
            json.put("coverFile", block.coverFile);
        }
        if (!block.title.isEmpty()) {
            json.put("title", block.title);
        }
        if (!block.subtitle.isEmpty()) {
            json.put("subtitle", block.subtitle);
        }
        if (!block.intro.isEmpty()) {
            json.put("intro", block.intro);
        }
        if (block.durationMs != 0) {
            json.put("durationMs", block.durationMs);
        }
        if (block.ratio != 0) {
            json.put("ratio", block.ratio);
        }
        if (!block.lang.isEmpty()) {
            json.put("lang", block.lang);
        }
        if (block.imageIndex >= 0) {
            json.put("imageIndex", block.imageIndex);
        }
        if (block.widthPx > 0) {
            json.put("widthPx", block.widthPx);
        }
        if (RichArticleParser.TYPE_TABLE.equals(block.type) && !block.table.isEmpty()) {
            JSONArray rows = new JSONArray();
            for (List<RichArticleParser.TableCell> row : block.table) {
                JSONArray cells = new JSONArray();
                for (RichArticleParser.TableCell cell : row) {
                    JSONObject c = new JSONObject();
                    c.put("text", cell.text);
                    if (cell.colspan > 1) {
                        c.put("colspan", cell.colspan);
                    }
                    if (cell.rowspan > 1) {
                        c.put("rowspan", cell.rowspan);
                    }
                    if (cell.header) {
                        c.put("header", true);
                    }
                    if (cell.bold) {
                        c.put("bold", true);
                    }
                    if (!cell.background.isEmpty()) {
                        c.put("background", cell.background);
                    }
                    if (!cell.color.isEmpty()) {
                        c.put("color", cell.color);
                    }
                    if (cell.fontSize > 0) {
                        c.put("fontSize", cell.fontSize);
                    }
                    if (!cell.align.isEmpty()) {
                        c.put("align", cell.align);
                    }
                    cells.put(c);
                }
                rows.put(cells);
            }
            json.put("rows", rows);
        }
        return json;
    }

    private static RichArticleParser.Block blockFromJson(JSONObject json) {
        RichArticleParser.Block block = new RichArticleParser.Block();
        block.type = json.optString("type", "");
        block.text = json.optString("text", "");
        block.level = json.optInt("level", 0);
        block.color = json.optString("color", "");
        block.remoteUrl = json.optString("remoteUrl", "");
        block.file = json.optString("file", "");
        block.coverUrl = json.optString("coverUrl", "");
        block.coverFile = json.optString("coverFile", "");
        block.title = json.optString("title", "");
        block.subtitle = json.optString("subtitle", "");
        block.intro = json.optString("intro", "");
        block.durationMs = json.optLong("durationMs", 0L);
        block.ratio = json.optDouble("ratio", 0);
        block.lang = json.optString("lang", "");
        block.imageIndex = json.optInt("imageIndex", -1);
        block.widthPx = json.optInt("widthPx", 0);
        JSONArray rows = json.optJSONArray("rows");
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONArray rowArray = rows.optJSONArray(i);
                if (rowArray == null) {
                    continue;
                }
                List<RichArticleParser.TableCell> row = new ArrayList<>();
                for (int j = 0; j < rowArray.length(); j++) {
                    JSONObject c = rowArray.optJSONObject(j);
                    if (c == null) {
                        continue;
                    }
                    RichArticleParser.TableCell cell = new RichArticleParser.TableCell();
                    cell.text = c.optString("text", "");
                    cell.colspan = Math.max(1, c.optInt("colspan", 1));
                    cell.rowspan = Math.max(1, c.optInt("rowspan", 1));
                    cell.header = c.optBoolean("header", false);
                    cell.bold = c.optBoolean("bold", false);
                    cell.background = c.optString("background", "");
                    cell.color = c.optString("color", "");
                    cell.fontSize = c.optInt("fontSize", 0);
                    cell.align = c.optString("align", "");
                    row.add(cell);
                }
                if (!row.isEmpty()) {
                    block.table.add(row);
                }
            }
        }
        return block;
    }

    private static String metaFileName(File dir, String name) {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")) {
            return "";
        }
        return new File(dir, name).isFile() ? name : "";
    }

    private static void cleanupStaleFiles(File dir, Set<String> keepNames) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (!file.isFile()) {
                continue;
            }
            String name = file.getName();
            if (keepNames.contains(name)) {
                continue;
            }
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String readTextFile(File file, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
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

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        return value.length() <= max ? value : value.substring(0, max).trim() + "…";
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
