package com.dsh.palettecard;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生成公众号文章的“浏览器式”离线快照：
 * - 保留 js_content 正文的原始 HTML（含表格 / 代码块 / 内联样式），去掉脚本与事件属性；
 * - 图片、语音、视频、封面、直播卡片改写成本地资源或可离线使用的卡片；
 * - 抽取页面里包含正文样式的 CSS 文件保存到本地，并追加一份本地基础样式；
 * - 输出 article.html + style_xxx.css + local_article.css，供 WebView 在断网下加载。
 */
public final class ArticleSnapshotBuilder {

    public static final String HTML_FILE = "article.html";
    public static final String LOCAL_CSS_FILE = "local_article.css";
    private static final int MAX_CSS_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CSS_FETCH = 6;

    private ArticleSnapshotBuilder() {
    }

    private static final class VideoMatch {
        final List<RichArticleParser.Block> videos = new ArrayList<>();
        final List<RichArticleParser.Block> audios = new ArrayList<>();
        final List<RichArticleParser.Block> lives = new ArrayList<>();
    }

    public static String build(String pageHtml, String url, String title, String account,
            String avatarFileName, List<WeChatArticleLoader.Image> images,
            List<RichArticleParser.Block> blocks, File dir, Set<String> keepNames)
            throws IOException {
        if (pageHtml == null || pageHtml.isEmpty() || dir == null) {
            return "";
        }
        String content = extractContentInner(pageHtml);
        if (content == null || content.trim().isEmpty()) {
            return "";
        }
        Map<String, Integer> imageIndexByUrl = new HashMap<>();
        Map<String, String> imageFileByUrl = new HashMap<>();
        List<RichArticleParser.Block> videoBlocks = new ArrayList<>();
        List<RichArticleParser.Block> audioBlocks = new ArrayList<>();
        List<RichArticleParser.Block> liveBlocks = new ArrayList<>();
        for (int i = 0; i < images.size(); i++) {
            WeChatArticleLoader.Image image = images.get(i);
            String normalized = WeChatHtmlParser.normalizeImageUrl(image.remoteUrl);
            String key = normalized == null ? image.remoteUrl : normalized;
            if (!imageIndexByUrl.containsKey(key)) {
                imageIndexByUrl.put(key, i);
                imageFileByUrl.put(key, image.fileName);
            }
        }
        for (RichArticleParser.Block block : blocks) {
            if (RichArticleParser.TYPE_VIDEO.equals(block.type)) {
                videoBlocks.add(block);
            } else if (RichArticleParser.TYPE_AUDIO.equals(block.type)) {
                audioBlocks.add(block);
            } else if (RichArticleParser.TYPE_LIVE.equals(block.type)) {
                liveBlocks.add(block);
            }
        }

        // 1) 去掉注释、脚本、内联样式、危险标签
        content = content.replaceAll("(?s)<!--.*?-->", "");
        content = content.replaceAll("(?is)<script\\b[^>]*>.*?</script\\s*>", "");
        content = content.replaceAll("(?is)<script\\b[^>]*/>", "");
        content = content.replaceAll("(?is)<style\\b[^>]*>.*?</style\\s*>", "");
        content = content.replaceAll("(?is)<noscript\\b[^>]*>.*?</noscript\\s*>", "");
        content = content.replaceAll("(?is)<object\\b[^>]*>.*?</object\\s*>", "");
        content = content.replaceAll("(?is)<embed\\b[^>]*>", "");
        content = content.replaceAll("(?is)<meta\\b[^>]*>", "");
        content = content.replaceAll("(?is)<link\\b[^>]*>", "");

        // 2) 语音 / 直播卡片 / 视频 iframe
        content = replaceAudioTags(content, audioBlocks, dir);
        content = replaceLiveTags(content, liveBlocks, url, dir);
        content = replaceIframes(content, videoBlocks, dir);
        // 3) 图片改写成本地文件
        content = replaceImages(content, imageIndexByUrl, imageFileByUrl, dir);
        // 4) 去掉内联事件与 javascript: 协议
        content = content.replaceAll("(?i)\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", "");
        content = content.replaceAll("(?i)javascript\\s*:", "");
        // 5) 表格外层包一层横向滚动容器（嵌套表格不常见，按顺序非贪婪匹配）
        content = wrapTables(content);

        // 6) 站点样式：挑选包含正文/组件样式的 CSS 下载到本地
        List<String> cssLinks = new ArrayList<>();
        String mainCss = fetchMainCss(pageHtml);
        if (mainCss != null && !mainCss.isEmpty()) {
            String cssName = "style_001.css";
            writeFile(new File(dir, cssName), mainCss);
            keepNames.add(cssName);
            cssLinks.add(cssName);
        }
        writeFile(new File(dir, LOCAL_CSS_FILE), LOCAL_CSS);
        keepNames.add(LOCAL_CSS_FILE);
        cssLinks.add(LOCAL_CSS_FILE);

        String header = buildHeader(title, account, avatarFileName, dir);
        StringBuilder html = new StringBuilder(content.length() + 4096);
        html.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
                .append("<title>").append(escape(title)).append("</title>");
        for (String css : cssLinks) {
            html.append("<link rel=\"stylesheet\" href=\"").append(css).append("\">");
        }
        html.append("</head><body>")
                .append(header)
                .append("<div class=\"rich_media_content js_underline_content\" id=\"js_content\">")
                .append(content)
                .append("</div>")
                .append("<script>").append(LOCAL_JS).append("</script>")
                .append("</body></html>");
        writeFile(new File(dir, HTML_FILE), html.toString());
        keepNames.add(HTML_FILE);
        return HTML_FILE;
    }

    // ---------- 正文抽取 ----------

    private static String extractContentInner(String html) {
        int marker = indexOfIgnoreCase(html, "id=\"js_content\"");
        int markerLen = "id=\"js_content\"".length();
        if (marker < 0) {
            marker = indexOfIgnoreCase(html, "id='js_content'");
            markerLen = "id='js_content'".length();
        }
        if (marker < 0) {
            marker = indexOfIgnoreCase(html, "id=js_content");
            markerLen = "id=js_content".length();
        }
        if (marker < 0) {
            return null;
        }
        int tagStart = lastIndexOfIgnoreCase(html, "<div", marker);
        if (tagStart < 0) {
            return null;
        }
        int openEnd = findTagEnd(html, tagStart);
        if (openEnd < 0) {
            return null;
        }
        int depth = 1;
        int i = openEnd + 1;
        int n = html.length();
        while (i < n) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                break;
            }
            if (html.startsWith("<!--", lt)) {
                int end = html.indexOf("-->", lt + 4);
                i = end < 0 ? n : end + 3;
                continue;
            }
            if (html.startsWith("<![CDATA[", lt)) {
                int end = html.indexOf("]]>", lt + 9);
                i = end < 0 ? n : end + 3;
                continue;
            }
            if (startsWithIgnoreCase(html, "<script", lt) || startsWithIgnoreCase(html, "<style", lt)) {
                boolean script = startsWithIgnoreCase(html, "<script", lt);
                int close = indexOfIgnoreCase(html, script ? "</script" : "</style", lt + 2);
                if (close < 0) {
                    i = n;
                    continue;
                }
                int gt = html.indexOf('>', close);
                i = gt < 0 ? n : gt + 1;
                continue;
            }
            if (startsWithIgnoreCase(html, "</div", lt)) {
                int gt = html.indexOf('>', lt + 2);
                if (gt < 0) {
                    break;
                }
                depth--;
                if (depth == 0) {
                    return html.substring(openEnd + 1, lt);
                }
                i = gt + 1;
                continue;
            }
            if (startsWithIgnoreCase(html, "<div", lt) && isTagNameBoundary(html, lt + 4)) {
                depth++;
                int gt = findTagEnd(html, lt);
                i = gt < 0 ? n : gt + 1;
                continue;
            }
            int gt = findTagEnd(html, lt);
            i = gt < 0 ? lt + 1 : gt + 1;
        }
        return null;
    }

    private static boolean isTagNameBoundary(String text, int index) {
        if (index >= text.length()) {
            return true;
        }
        char c = text.charAt(index);
        return Character.isWhitespace(c) || c == '>' || c == '/';
    }

    private static int findTagEnd(String text, int start) {
        char quote = 0;
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    // ---------- 媒体/图片替换 ----------

    private static String replaceAudioTags(String html, List<RichArticleParser.Block> audioBlocks,
            File dir) {
        Pattern pattern = Pattern.compile(
                "(?is)<mp-common-mpaudio\\b[^>]*>(?:\\s*</mp-common-mpaudio>)?");
        Matcher matcher = pattern.matcher(html);
        StringBuffer sb = new StringBuffer();
        int fallbackIndex = 0;
        while (matcher.find()) {
            String tag = matcher.group();
            Map<String, String> attrs = parseAttrs(tag);
            String fileId = attr(attrs, "voice_encode_fileid", "data-voice_encode_fileid");
            RichArticleParser.Block matched = null;
            if (!fileId.isEmpty()) {
                for (RichArticleParser.Block block : audioBlocks) {
                    if (block.remoteUrl != null && block.remoteUrl.contains(fileId)) {
                        matched = block;
                        break;
                    }
                }
            }
            if (matched == null && fallbackIndex < audioBlocks.size()) {
                matched = audioBlocks.get(fallbackIndex);
            }
            fallbackIndex++;
            String replacement;
            String title = matched != null && !matched.title.isEmpty()
                    ? matched.title : cleanAttr(attrs.get("name"));
            if (title.isEmpty()) {
                title = "语音";
            }
            String author = matched != null && !matched.subtitle.isEmpty()
                    ? matched.subtitle : cleanAttr(attrs.get("author"));
            long duration = matched != null && matched.durationMs > 0
                    ? matched.durationMs : parseLong(cleanAttr(attrs.get("play_length")));
            String file = matched == null ? "" : matched.file;
            StringBuilder card = new StringBuilder();
            if (file != null && !file.isEmpty() && new File(dir, file).isFile()) {
                String sub = author.isEmpty() ? formatDuration(duration)
                        : (formatDuration(duration).isEmpty() ? author
                        : author + " · " + formatDuration(duration));
                card.append("<div class=\"local-audio-card\" role=\"button\" data-audio-file=\"")
                        .append(escapeAttr(file)).append("\">")
                        .append("<div class=\"local-audio-play\">&#9654;</div>")
                        .append("<div class=\"local-audio-body\">")
                        .append("<div class=\"local-audio-title\">").append(escape(title)).append("</div>")
                        .append("<div class=\"local-audio-sub\">").append(escape(sub)).append("</div>")
                        .append("</div>")
                        .append("<button type=\"button\" class=\"local-dl-btn\" data-download-file=\"")
                        .append(escapeAttr(file)).append("\" aria-label=\"下载语音\">")
                        .append(DOWNLOAD_SVG).append("</button></div>");
            } else {
                card.append("<div class=\"local-missing\">语音未能离线保存</div>");
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(card.toString()));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String replaceLiveTags(String html, List<RichArticleParser.Block> liveBlocks,
            String articleUrl, File dir) {
        Pattern pattern = Pattern.compile(
                "(?is)<mp-common-videosnap\\b[^>]*>(?:\\s*</mp-common-videosnap>)?");
        Matcher matcher = pattern.matcher(html);
        StringBuffer sb = new StringBuffer();
        int index = 0;
        while (matcher.find()) {
            String tag = matcher.group();
            Map<String, String> attrs = parseAttrs(tag);
            String nickname = cleanAttr(attrs.get("data-nickname"));
            String desc = cleanAttr(attrs.get("data-desc"));
            String intro = cleanAttr(attrs.get("data-intro"));
            String coverFile = "";
            if (index < liveBlocks.size()) {
                coverFile = liveBlocks.get(index).coverFile;
            }
            index++;
            if (nickname.isEmpty() && desc.isEmpty() && intro.isEmpty()) {
                matcher.appendReplacement(sb, "");
                continue;
            }
            StringBuilder card = new StringBuilder();
            card.append("<a class=\"local-live-card\" href=\"")
                    .append(escapeAttr(articleUrl)).append("\">");
            if (coverFile != null && !coverFile.isEmpty() && new File(dir, coverFile).isFile()) {
                card.append("<img class=\"local-live-avatar\" src=\"")
                        .append(escapeAttr(coverFile)).append("\" alt=\"\">");
            }
            card.append("<div class=\"local-live-badge\">直播 · 预告</div>");
            if (!nickname.isEmpty()) {
                card.append("<div class=\"local-live-title\">").append(escape(nickname)).append("</div>");
            }
            if (!desc.isEmpty()) {
                card.append("<div class=\"local-live-sub\">").append(escape(desc)).append("</div>");
            }
            if (!intro.isEmpty()) {
                card.append("<div class=\"local-live-intro\">").append(escape(intro)).append("</div>");
            }
            card.append("</a>");
            matcher.appendReplacement(sb, Matcher.quoteReplacement(card.toString()));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String replaceIframes(String html, List<RichArticleParser.Block> videoBlocks,
            File dir) {
        Pattern pattern = Pattern.compile("(?is)<iframe\\b[^>]*>(?:\\s*</iframe>)?");
        Matcher matcher = pattern.matcher(html);
        StringBuffer sb = new StringBuffer();
        int index = 0;
        while (matcher.find()) {
            String tag = matcher.group();
            Map<String, String> attrs = parseAttrs(tag);
            String cls = attr(attrs, "class").toLowerCase(Locale.US);
            boolean video = cls.contains("video_iframe") || !attr(attrs, "data-mpvid").isEmpty();
            String replacement = "";
            if (video) {
                RichArticleParser.Block block = index < videoBlocks.size()
                        ? videoBlocks.get(index) : null;
                index++;
                if (block != null && block.file != null && !block.file.isEmpty()
                        && new File(dir, block.file).isFile()) {
                    StringBuilder card = new StringBuilder();
                    card.append("<div class=\"local-video-card\" data-video-file=\"")
                            .append(escapeAttr(block.file)).append("\" role=\"button\">");
                    if (block.coverFile != null && !block.coverFile.isEmpty()
                            && new File(dir, block.coverFile).isFile()) {
                        card.append("<img class=\"local-video-cover\" src=\"")
                                .append(escapeAttr(block.coverFile)).append("\" alt=\"\">");
                    }
                    card.append("<div class=\"local-video-play\">▶</div>")
                            .append("<div class=\"local-video-badge\">")
                            .append(escape(block.durationMs > 0
                                    ? "视频 · " + formatDuration(block.durationMs) : "视频"))
                            .append("</div>")
                            .append("<button type=\"button\" class=\"local-dl-btn local-dl-btn-overlay\" data-download-file=\"")
                            .append(escapeAttr(block.file)).append("\" aria-label=\"下载视频\">")
                            .append(DOWNLOAD_SVG).append("</button></div>");
                    replacement = card.toString();
                } else {
                    replacement = "<div class=\"local-missing\">视频未能离线保存</div>";
                }
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String replaceImages(String html, Map<String, Integer> imageIndexByUrl,
            Map<String, String> imageFileByUrl, File dir) {
        Pattern pattern = Pattern.compile("(?is)<img\\b[^>]*>");
        Matcher matcher = pattern.matcher(html);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String tag = matcher.group();
            if (tag.contains("local-video-cover") || tag.contains("local-live-avatar")) {
                // 前面步骤插入的本地封面/头像图，保持原样
                matcher.appendReplacement(sb, Matcher.quoteReplacement(tag));
                continue;
            }
            Map<String, String> attrs = parseAttrs(tag);
            String rawUrl = attr(attrs, "data-src", "src");
            String normalized = WeChatHtmlParser.normalizeImageUrl(
                    WeChatHtmlParser.decodeEntities(rawUrl));
            Integer index = normalized == null ? null : imageIndexByUrl.get(normalized);
            String fileName = normalized == null ? null : imageFileByUrl.get(normalized);
            if (index == null || fileName == null || !new File(dir, fileName).isFile()) {
                matcher.appendReplacement(sb, "");
                continue;
            }
            StringBuilder out = new StringBuilder("<img");
            String classes = attr(attrs, "class");
            boolean hasIndexClass = false;
            for (Map.Entry<String, String> entry : attrs.entrySet()) {
                String key = entry.getKey();
                if ("data-src".equals(key) || "src".equals(key) || "srcset".equals(key)
                        || "data-original".equals(key) || "loading".equals(key)
                        || "onerror".equals(key) || "onload".equals(key)
                        || key.startsWith("on")) {
                    continue;
                }
                if ("class".equals(key)) {
                    hasIndexClass = true;
                    String value = entry.getValue();
                    out.append(" class=\"").append(escapeAttr(value))
                            .append(" local-article-img\"");
                } else if ("style".equals(key)) {
                    out.append(" style=\"").append(escapeAttr(
                            stabilizeImageStyle(entry.getValue()))).append("\"");
                } else {
                    out.append(' ').append(key).append("=\"")
                            .append(escapeAttr(entry.getValue())).append("\"");
                }
            }
            if (!hasIndexClass) {
                out.append(" class=\"local-article-img\"");
            }
            out.append(" src=\"").append(escapeAttr(fileName)).append("\"")
                    .append(" data-img-index=\"").append(index).append("\"/>");
            matcher.appendReplacement(sb, Matcher.quoteReplacement(out.toString()));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 内联样式里显式写了 px 宽度（例如小 GIF 的 width:42px）时提高优先级，
     * 避免站点 CSS 的 img{width:100%} 把小图重新撑满正文宽度。
     */
    private static String stabilizeImageStyle(String style) {
        if (style == null || style.isEmpty()) {
            return "";
        }
        String value = style.replaceAll(
                "(?i)(^|;)(\\s*max-width\\s*:\\s*\\d+(?:\\.\\d+)?px)", "$1$2 !important");
        value = value.replaceAll(
                "(?i)(^|;)(\\s*width\\s*:\\s*\\d+(?:\\.\\d+)?px)", "$1$2 !important");
        return value;
    }

    private static String wrapTables(String html) {
        Pattern pattern = Pattern.compile("(?is)<table\\b[\\s\\S]*?</table\\s*>");
        Matcher matcher = pattern.matcher(html);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String table = matcher.group();
            matcher.appendReplacement(sb, Matcher.quoteReplacement(
                    "<div class=\"local-table-scroll\">" + table + "</div>"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String buildHeader(String title, String account, String avatarFileName,
            File dir) {
        StringBuilder sb = new StringBuilder();
        sb.append("<header class=\"local-article-header\">");
        String avatar = avatarFileName == null ? "" : avatarFileName;
        boolean hasAvatar = !avatar.isEmpty() && new File(dir, avatar).isFile();
        String acc = account == null ? "" : account.trim();
        if (hasAvatar || !acc.isEmpty()) {
            sb.append("<div class=\"local-account-row\">");
            if (hasAvatar) {
                sb.append("<img class=\"local-avatar\" src=\"")
                        .append(escapeAttr(avatar)).append("\" alt=\"\">");
            }
            if (!acc.isEmpty()) {
                sb.append("<span class=\"local-account-name\">")
                        .append(escape(acc)).append("</span>");
            }
            sb.append("</div>");
        }
        String safeTitle = title == null ? "" : title.trim();
        sb.append("<h1>").append(escape(safeTitle.isEmpty() ? "公众号文章" : safeTitle))
                .append("</h1><hr></header>");
        return sb.toString();
    }

    // ---------- CSS ----------

    private static String fetchMainCss(String html) {
        List<String> candidates = new ArrayList<>();
        Pattern linkPattern = Pattern.compile("(?is)<link\\b[^>]*>");
        Matcher matcher = linkPattern.matcher(html);
        final Map<String, Integer> scores = new HashMap<>();
        while (matcher.find()) {
            Map<String, String> attrs = parseAttrs(matcher.group());
            String rel = attr(attrs, "rel").toLowerCase(Locale.US);
            if (!rel.contains("stylesheet")) {
                continue;
            }
            String href = WeChatHtmlParser.decodeEntities(attr(attrs, "href")).trim();
            if (href.isEmpty()) {
                continue;
            }
            if (href.startsWith("//")) {
                href = "https:" + href;
            } else if (href.startsWith("/")) {
                href = "https://mp.weixin.qq.com" + href;
            }
            if (!href.startsWith("https://")) {
                continue;
            }
            if (!scores.containsKey(href)) {
                candidates.add(href);
                String lower = href.toLowerCase(Locale.US);
                int score = 0;
                if (lower.contains("portfolio")) {
                    score += 20;
                }
                if (lower.contains("qqmail") || lower.contains("appmsg")) {
                    score += 10;
                }
                if (lower.contains("index")) {
                    score += 4;
                }
                if (lower.contains("rich") || lower.contains("article")) {
                    score += 15;
                }
                scores.put(href, score);
            }
        }
        Collections.sort(candidates, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return scores.get(b) - scores.get(a);
            }
        });
        int attempts = 0;
        long deadline = System.currentTimeMillis() + 25000L;
        for (String href : candidates) {
            if (attempts >= MAX_CSS_FETCH) {
                break;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining < 1500L) {
                break;
            }
            attempts++;
            try {
                int connectTimeout = (int) Math.min(6000L, remaining);
                int readTimeout = (int) Math.min(10000L, remaining);
                String css = WeChatArticleLoader.fetchHtml(href, connectTimeout, readTimeout);
                if (css == null || css.isEmpty() || css.length() > MAX_CSS_BYTES) {
                    continue;
                }
                if (css.contains(".rich_media_content")
                        && (css.contains(".wxw-img") || css.contains(".rich_pages")
                        || css.contains(".code-snippet"))) {
                    return sanitizeCss(css);
                }
            } catch (Throwable ignored) {
                // 单个样式下载失败继续尝试下一个候选
            }
        }
        return null;
    }

    private static String sanitizeCss(String css) {
        String value = css.replaceAll("(?i)@import\\s+[^;]+;", "");
        return value;
    }

    private static final String DOWNLOAD_SVG = "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" "
            + "fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.9\" stroke-linecap=\"round\" "
            + "stroke-linejoin=\"round\"><path d=\"M12 3.5V15\"/><path d=\"M7.5 10.5 12 15l4.5-4.5\"/>"
            + "<path d=\"M4.5 19.5h15\"/></svg>";

    private static final String LOCAL_CSS = ""
            + "html,body{margin:0;padding:0;background:#F6F1EA!important;color:#4E433B;"
            + "-webkit-user-select:text;user-select:text;}\n"
            + "body{padding:0 18px 28px!important;font-family:-apple-system,BlinkMacSystemFont,"
            + "'PingFang SC','Noto Sans CJK SC','Microsoft YaHei',sans-serif;}\n"
            + ".local-article-header{padding:10px 2px 0;}\n"
            + ".local-account-row{display:flex;align-items:center;gap:8px;margin-bottom:8px;"
            + "font-size:13px;font-weight:600;color:#4E433B;}\n"
            + ".local-avatar{width:28px;height:28px;border-radius:8px;object-fit:cover;"
            + "background:#EFE7DD;}\n"
            + ".local-article-header h1{margin:0;font-family:Georgia,'Songti SC',"
            + "'Noto Serif CJK SC',serif;font-size:22px;line-height:1.3;font-weight:700;"
            + "color:#211A16;word-break:break-word;}\n"
            + ".local-article-header hr{border:0;border-top:1px solid #EEE5DB;margin:16px 0 4px;}\n"
            + "#js_content,.rich_media_content{max-width:100%!important;width:auto!important;"
            + "min-height:0!important;margin:0!important;padding:0!important;"
            + "background:transparent!important;color:#4E433B;font-size:15px;line-height:1.62;"
            + "word-break:break-word;overflow-wrap:break-word;}\n"
            + ".rich_media_content p{margin:0 0 14px;}\n"
            + ".rich_media_content img{max-width:100%!important;height:auto!important;"
            + "-webkit-touch-callout:none;-webkit-user-select:none;user-select:none;}\n"
            + ".rich_media_content img.local-article-img{border-radius:12px;}\n"
            + ".rich_media_content mp-style-type{display:none!important;}\n"
            + ".local-table-scroll{overflow-x:auto;-webkit-overflow-scrolling:touch;"
            + "margin:10px 0;}\n"
            + ".local-table-scroll table{margin:0;}\n"
            + ".code-snippet__fix{position:relative!important;background:#F5EFE7!important;"
            + "border:1px solid #E8DDD1!important;border-radius:14px!important;"
            + "padding:38px 12px 12px!important;margin:10px 0!important;"
            + "overflow:visible!important;display:block!important;}\n"
            + ".code-snippet__fix .code-snippet__line-index{display:none!important;}\n"
            + ".code-snippet__fix pre{background:transparent!important;padding:0!important;"
            + "margin:0!important;white-space:pre!important;font-family:Menlo,Consolas,monospace!important;"
            + "font-size:12.5px!important;line-height:1.55!important;color:#4E433B!important;"
            + "overflow-x:auto!important;overflow-y:hidden!important;}\n"
            + ".code-snippet__fix code{font-family:Menlo,Consolas,monospace!important;"
            + "background:transparent!important;padding:0!important;white-space:pre!important;}\n"
            + ".local-code-wrap{position:relative;margin:10px 0;}\n"
            + ".local-code-wrap pre{background:#F5EFE7!important;border:1px solid #E8DDD1!important;"
            + "border-radius:14px!important;padding:38px 12px 12px!important;margin:0!important;"
            + "white-space:pre!important;font-family:Menlo,Consolas,monospace!important;"
            + "font-size:12.5px!important;line-height:1.55!important;color:#4E433B!important;"
            + "overflow-x:auto!important;overflow-y:hidden!important;}\n"
            + ".local-copy-btn{position:absolute;top:8px;right:8px;display:inline-flex;"
            + "align-items:center;justify-content:center;height:26px;padding:0 10px;"
            + "border-radius:99px;border:1px solid #E8DDD1;background:#fff;color:#4E433B;"
            + "font-size:11px;line-height:1;cursor:pointer;-webkit-user-select:none;"
            + "user-select:none;box-shadow:0 2px 6px rgba(154,122,98,.12);}\n"
            + ".code-snippet__attr{color:#A85B3C!important;}"
            + ".code-snippet__property{color:#6880C8!important;}"
            + ".code-snippet__comment{color:#8B7D72!important;}"
            + ".code-snippet__string{color:#5C9276!important;}"
            + ".code-snippet__number,.code-snippet__literal{color:#A85B3C!important;}\n"
            + "blockquote{margin:10px 0;padding:6px 12px;border-left:3px solid #B6A99D;"
            + "color:#4E433B;background:rgba(0,0,0,.025);}\n"
            + ".local-video-card{position:relative;margin:10px 0;border-radius:14px;"
            + "overflow:hidden;background:#EFE7DD;min-height:120px;"
            + "-webkit-user-select:none;user-select:none;cursor:pointer;}\n"
            + ".local-video-card .local-video-cover{display:block;width:100%;height:auto;"
            + "border-radius:0!important;}\n"
            + ".local-video-play{position:absolute;left:50%;top:50%;width:52px;height:52px;"
            + "margin:-26px 0 0 -26px;border-radius:50%;background:rgba(0,0,0,.55);"
            + "color:#fff;font-size:20px;line-height:52px;text-align:center;}\n"
            + ".local-video-badge{position:absolute;left:10px;bottom:10px;"
            + "background:rgba(33,26,22,.82);color:#fff;font-size:11px;"
            + "padding:4px 9px;border-radius:99px;}\n"
            + ".local-audio-card{display:flex;align-items:center;background:#fff;border-radius:18px;"
            + "padding:12px;margin:10px 0;box-shadow:0 4px 14px rgba(154,122,98,.12);"
            + "-webkit-user-select:none;user-select:none;cursor:pointer;}\n"
            + ".local-audio-play{flex:0 0 auto;width:36px;height:36px;margin-right:10px;"
            + "border-radius:50%;background:#211A16;color:#fff;font-size:13px;line-height:36px;"
            + "text-align:center;}\n"
            + ".local-audio-body{flex:1 1 auto;min-width:0;}\n"
            + ".local-audio-title{font-size:14px;font-weight:600;color:#211A16;}\n"
            + ".local-audio-sub{font-size:11px;color:#8B7D72;margin-top:3px;}\n"
            + ".local-dl-btn{flex:0 0 auto;display:inline-flex;align-items:center;justify-content:center;"
            + "width:32px;height:32px;margin-left:8px;padding:0;border-radius:50%;"
            + "border:1px solid #EADFD4;background:#fff;color:#4E433B;cursor:pointer;"
            + "-webkit-user-select:none;user-select:none;}\n"
            + ".local-dl-btn svg{display:block;}\n"
            + ".local-dl-btn-overlay{position:absolute;top:10px;right:10px;margin:0;"
            + "background:rgba(255,255,255,.94);box-shadow:0 2px 8px rgba(0,0,0,.18);}\n"
            + ".rich_media_content table{border-collapse:collapse;}\n"
            + ".rich_media_content th,.rich_media_content td{border:1px solid #E6DACE!important;"
            + "padding:6px 8px!important;font-size:13.5px;line-height:1.5;}\n"
            + ".rich_media_content th{background:#F1E8DE!important;font-weight:600;}\n"
            + ".local-live-card{display:block;text-decoration:none;background:#fff;"
            + "border-radius:18px;padding:14px;margin:10px 0;color:inherit;"
            + "box-shadow:0 4px 14px rgba(154,122,98,.12);}\n"
            + ".local-live-avatar{float:right;width:44px;height:44px;border-radius:50%;"
            + "object-fit:cover;margin-left:10px;}\n"
            + ".local-live-badge{font-size:10px;font-weight:600;letter-spacing:.06em;color:#A85B3C;}\n"
            + ".local-live-title{font-size:14px;font-weight:600;color:#211A16;margin-top:6px;}\n"
            + ".local-live-sub{font-size:12.5px;color:#4E433B;margin-top:4px;line-height:1.4;}\n"
            + ".local-live-intro{font-size:12px;color:#8B7D72;margin-top:3px;line-height:1.4;}\n"
            + ".local-missing{font-size:13px;color:#8B7D72;padding:14px;background:#EFE7DD;"
            + "border-radius:14px;margin:10px 0;text-align:center;}\n";

    private static final String LOCAL_JS = ""
            + "(function(){"
            + "function copyTextFor(pre){"
            + "var clone=pre.cloneNode(true);"
            + "var rm=clone.querySelectorAll('.local-copy-btn,.code-snippet__line-index');"
            + "for(var i=0;i<rm.length;i++){if(rm[i].parentNode){rm[i].parentNode.removeChild(rm[i]);}}"
            + "var t=clone.textContent||'';"
            + "t=t.replace(/^\\s*\\n/,'').replace(/\\s+$/,'');"
            + "return t;}"
            + "function bindCodeCopy(){"
            + "var pres=document.querySelectorAll('#js_content pre');"
            + "for(var i=0;i<pres.length;i++){(function(pre){"
            + "if(pre.getAttribute('data-copy-bound'))return;"
            + "pre.setAttribute('data-copy-bound','1');"
            + "if(!copyTextFor(pre).trim())return;"
            + "var host=null;"
            + "if(pre.closest){host=pre.closest('.code-snippet__fix');}"
            + "if(!host){var wrap=document.createElement('div');wrap.className='local-code-wrap';"
            + "pre.parentNode.insertBefore(wrap,pre);wrap.appendChild(pre);host=wrap;}"
            + "if(host.querySelector('.local-copy-btn'))return;"
            + "var btn=document.createElement('button');"
            + "btn.type='button';btn.className='local-copy-btn';btn.textContent='复制';"
            + "btn.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();"
            + "var text=copyTextFor(pre);"
            + "try{if(window.PaletteReader){window.PaletteReader.copyText(text);}}catch(err){}});"
            + "host.appendChild(btn);})(pres[i]);}}"
            + "function bind(){"
            + "var suppressClickUntil=0;"
            + "function addLongPress(el,fn){"
            + "var timer=null;"
            + "function clearTimer(){if(timer){clearTimeout(timer);timer=null;}}"
            + "function trigger(){timer=null;suppressClickUntil=Date.now()+1200;fn();}"
            + "function ignored(e){return e&&e.target&&e.target.closest&&e.target.closest('[data-download-file]');}"
            + "el.addEventListener('touchstart',function(e){if(ignored(e))return;clearTimer();timer=setTimeout(trigger,600);},{passive:true});"
            + "el.addEventListener('touchend',clearTimer,{passive:true});"
            + "el.addEventListener('touchcancel',clearTimer,{passive:true});"
            + "el.addEventListener('touchmove',clearTimer,{passive:true});"
            + "el.addEventListener('mousedown',function(e){if(ignored(e))return;clearTimer();timer=setTimeout(trigger,600);});"
            + "el.addEventListener('mouseup',clearTimer);"
            + "el.addEventListener('mouseleave',clearTimer);"
            + "el.addEventListener('contextmenu',function(e){e.preventDefault();});}"
            + "var imgs=document.querySelectorAll('img[data-img-index]');"
            + "for(var i=0;i<imgs.length;i++){(function(img){"
            + "var idx=parseInt(img.getAttribute('data-img-index'),10);"
            + "if(isNaN(idx))return;"
            + "addLongPress(img,function(){try{if(window.PaletteReader){window.PaletteReader.longPressImage(idx);}}catch(e){}});"
            + "img.addEventListener('click',function(e){"
            + "if(Date.now()<suppressClickUntil){e.preventDefault();return;}"
            + "try{if(window.PaletteReader){window.PaletteReader.openImage(idx);}}catch(err){}});"
            + "})(imgs[i]);}"
            + "var vids=document.querySelectorAll('[data-video-file]');"
            + "for(var j=0;j<vids.length;j++){(function(el){"
            + "var f=el.getAttribute('data-video-file');"
            + "addLongPress(el,function(){try{if(f&&window.PaletteReader){window.PaletteReader.longPressFile(f);}}catch(e){}});"
            + "el.addEventListener('click',function(e){"
            + "if(Date.now()<suppressClickUntil){e.preventDefault();return;}"
            + "try{if(f&&window.PaletteReader){window.PaletteReader.playVideo(f);}}catch(err){}});"
            + "})(vids[j]);}"
            + "var auds=document.querySelectorAll('[data-audio-file]');"
            + "for(var a=0;a<auds.length;a++){(function(el){"
            + "var f=el.getAttribute('data-audio-file');"
            + "addLongPress(el,function(){try{if(f&&window.PaletteReader){window.PaletteReader.longPressFile(f);}}catch(e){}});"
            + "el.addEventListener('click',function(e){"
            + "if(Date.now()<suppressClickUntil){e.preventDefault();return;}"
            + "try{if(f&&window.PaletteReader){window.PaletteReader.playAudio(f);}}catch(err){}});"
            + "})(auds[a]);}"
            + "var dls=document.querySelectorAll('[data-download-file]');"
            + "for(var d=0;d<dls.length;d++){(function(el){"
            + "el.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();"
            + "var f=el.getAttribute('data-download-file');"
            + "try{if(f&&window.PaletteReader){window.PaletteReader.downloadFile(f);}}catch(err){}});"
            + "el.addEventListener('contextmenu',function(e){e.preventDefault();});"
            + "})(dls[d]);}"
            + "bindCodeCopy();"
            + "window.__setAudioState=function(file,playing){"
            + "var list=document.querySelectorAll('[data-audio-file]');"
            + "for(var q=0;q<list.length;q++){"
            + "var on=playing&&list[q].getAttribute('data-audio-file')===file;"
            + "var ico=list[q].querySelector('.local-audio-play');"
            + "if(ico){ico.innerHTML=on?'&#10074;&#10074;':'&#9654;';}}};"
            + "window.__pauseMedia=function(){"
            + "var m=document.querySelectorAll('audio,video');"
            + "for(var k=0;k<m.length;k++){try{m[k].pause();}catch(e){}}};"
            + "}"
            + "if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',bind);}"
            + "else{bind();}"
            + "})();";

    // ---------- 工具 ----------

    private static Map<String, String> parseAttrs(String tag) {
        Map<String, String> attrs = new HashMap<>();
        if (tag == null) {
            return attrs;
        }
        // 跳过开头的 <tagName
        int start = 0;
        int n = tag.length();
        while (start < n && tag.charAt(start) != '<') {
            start++;
        }
        start++;
        while (start < n && !Character.isWhitespace(tag.charAt(start))
                && tag.charAt(start) != '>' && tag.charAt(start) != '/') {
            start++;
        }
        int i = start;
        while (i < n) {
            while (i < n && (Character.isWhitespace(tag.charAt(i)) || tag.charAt(i) == '/')) {
                i++;
            }
            if (i >= n || tag.charAt(i) == '>') {
                break;
            }
            int nameStart = i;
            while (i < n && !Character.isWhitespace(tag.charAt(i))
                    && tag.charAt(i) != '=' && tag.charAt(i) != '>' && tag.charAt(i) != '/') {
                i++;
            }
            String name = tag.substring(nameStart, i).toLowerCase(Locale.US);
            while (i < n && Character.isWhitespace(tag.charAt(i))) {
                i++;
            }
            if (i < n && tag.charAt(i) == '=') {
                i++;
                while (i < n && Character.isWhitespace(tag.charAt(i))) {
                    i++;
                }
                String value;
                if (i < n && (tag.charAt(i) == '"' || tag.charAt(i) == '\'')) {
                    char q = tag.charAt(i++);
                    int valueStart = i;
                    while (i < n && tag.charAt(i) != q) {
                        i++;
                    }
                    value = tag.substring(valueStart, Math.min(i, n));
                    if (i < n) {
                        i++;
                    }
                } else {
                    int valueStart = i;
                    while (i < n && !Character.isWhitespace(tag.charAt(i)) && tag.charAt(i) != '>') {
                        i++;
                    }
                    value = tag.substring(valueStart, i);
                }
                if (!name.isEmpty()) {
                    attrs.put(name, value);
                }
            } else if (!name.isEmpty()) {
                attrs.put(name, "");
            }
        }
        return attrs;
    }

    private static String attr(Map<String, String> attrs, String... names) {
        for (String name : names) {
            String value = attrs.get(name);
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String cleanAttr(String value) {
        if (value == null) {
            return "";
        }
        String decoded = WeChatHtmlParser.decodeEntities(value);
        decoded = decoded.replace('\u00A0', ' ').replace('\u3000', ' ');
        return decoded.replaceAll("\\s+", " ").trim();
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception error) {
            return 0L;
        }
    }

    private static String formatDuration(long millis) {
        if (millis <= 0) {
            return "";
        }
        long seconds = millis / 1000L;
        return String.format(Locale.US, "%02d:%02d", seconds / 60L, seconds % 60L);
    }

    private static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '&') {
                sb.append("&amp;");
            } else if (c == '<') {
                sb.append("&lt;");
            } else if (c == '>') {
                sb.append("&gt;");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeAttr(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void writeFile(File target, String content) throws IOException {
        try (OutputStream output = new FileOutputStream(target)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static int indexOfIgnoreCase(String text, String needle) {
        return indexOfIgnoreCase(text, needle, 0);
    }

    private static int indexOfIgnoreCase(String text, String needle, int from) {
        int max = text.length() - needle.length();
        char first = Character.toLowerCase(needle.charAt(0));
        for (int i = Math.max(0, from); i <= max; i++) {
            if (Character.toLowerCase(text.charAt(i)) != first) {
                continue;
            }
            boolean match = true;
            for (int j = 1; j < needle.length(); j++) {
                if (Character.toLowerCase(text.charAt(i + j))
                        != Character.toLowerCase(needle.charAt(j))) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOfIgnoreCase(String text, String needle, int before) {
        int start = Math.min(before, text.length() - needle.length());
        for (int i = start; i >= 0; i--) {
            boolean match = true;
            for (int j = 0; j < needle.length(); j++) {
                if (Character.toLowerCase(text.charAt(i + j))
                        != Character.toLowerCase(needle.charAt(j))) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static boolean startsWithIgnoreCase(String text, String needle, int index) {
        if (index < 0 || index + needle.length() > text.length()) {
            return false;
        }
        for (int i = 0; i < needle.length(); i++) {
            if (Character.toLowerCase(text.charAt(index + i))
                    != Character.toLowerCase(needle.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
