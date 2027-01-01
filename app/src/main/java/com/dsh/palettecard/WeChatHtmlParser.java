package com.dsh.palettecard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 微信文章 HTML 解析（纯 Java，无 Android 依赖）：
 * 1. 图片贴（贴图）消息：解析 `picture_page_info_list: [ { cdn_url: '...', ... }, ... ]`
 *    每个条目的顶层 cdn_url（忽略 live_photo / share_cover 等嵌套字段），
 *    正文文字来自同级的 `content_noencode` 字段（退而求其次取 `desc`）；
 * 2. 普通图文消息：解析 `id="js_content"` 内容区域里的 <img data-src/src="..."> 和正文文字；
 * 3. 兜底：整页里指向 qpic.cn 的 <img> 链接。
 * 只保留 http/https 且域名为 qpic.cn 的图片地址（会自动把 http 升级为 https），按出现顺序去重。
 */
public final class WeChatHtmlParser {

    public static final int MAX_IMAGES = 80;
    public static final int MAX_TEXT_LENGTH = 20000;
    private static final String DEFAULT_TITLE = "微信贴图";

    public enum PageType {
        /** 公众号文章：有富文本正文（js_content） */
        ARTICLE,
        /** 微信图片贴：picture_page_info_list 的图片列表 */
        PICTURE,
        UNKNOWN
    }

    public static final class Parsed {
        public final String title;
        public final List<String> imageUrls;
        /** 贴图 / 文章正文的纯文本（保留换行）；没有文字时为空字符串。 */
        public final String text;
        /** 发布账号名称（公众号 / 作者）；取不到时为空字符串。 */
        public final String account;
        /** 账号头像图片地址（qpic.cn / qlogo.cn）；取不到时为空字符串。 */
        public final String avatarUrl;
        /** 页面类型：文章 / 图片贴 / 未知 */
        public final PageType type;

        Parsed(String title, List<String> imageUrls, String text, String account,
                String avatarUrl, PageType type) {
            this.title = title;
            this.imageUrls = imageUrls;
            this.text = text;
            this.account = account;
            this.avatarUrl = avatarUrl;
            this.type = type;
        }
    }

    private static final Pattern IMG_TAG = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_DATA_SRC = Pattern.compile(
            "\\bdata-src\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_SRC = Pattern.compile(
            "(?:^|\\s)src\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", Pattern.CASE_INSENSITIVE);

    private WeChatHtmlParser() {
    }

    public static Parsed parse(String html) {
        String source = html == null ? "" : html;
        String title = extractTitle(source);
        List<String> rawUrls = new ArrayList<>();
        String text = "";
        PageType type = PageType.UNKNOWN;

        // 1) 公众号文章：有富文本正文区域（js_content / rich_media_content）时优先按文章解析；
        //    新版文章页面里也可能同时带有 picture_page_info_list（图片预览数据），不能当成图片贴。
        String region = contentRegion(source);
        if (region != null && isRichArticleRegion(region)) {
            type = PageType.ARTICLE;
            collectImgUrls(region, rawUrls);
            text = htmlToText(region);
        } else {
            // 2) 图片贴（picture_page_info_list）：优先取正文 content_noencode
            extractPicturePostImages(source, rawUrls);
            if (!rawUrls.isEmpty()) {
                type = PageType.PICTURE;
                text = extractPictureText(source);
            }
            if (rawUrls.isEmpty() && region != null) {
                collectImgUrls(region, rawUrls);
                text = htmlToText(region);
            }
            // 3) 兜底：整页里 qpic.cn 的 <img>，文字退回到 og:description
            if (rawUrls.isEmpty()) {
                extractFallbackImages(source, rawUrls);
                if (text.isEmpty()) {
                    text = htmlToText(decodeJsEscapes(extractMetaContent(source, "og:description")));
                }
            }
            if (type == PageType.UNKNOWN && !rawUrls.isEmpty()) {
                type = PageType.PICTURE;
            }
        }

        List<String> cleaned = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : rawUrls) {
            String url = normalizeImageUrl(raw);
            if (url != null && seen.add(url)) {
                cleaned.add(url);
                if (cleaned.size() >= MAX_IMAGES) {
                    break;
                }
            }
        }
        return new Parsed(title, cleaned, truncateText(text, MAX_TEXT_LENGTH),
                extractAccountName(source), extractAvatarUrl(source), type);
    }

    /** 正文区域里是否有实际的富文本内容（而不是空壳/占位 div）。 */
    private static boolean isRichArticleRegion(String region) {
        if (region == null || region.trim().isEmpty()) {
            return false;
        }
        String lower = region.toLowerCase(Locale.US);
        if (lower.contains("<pre") || lower.contains("<h2") || lower.contains("<h3")
                || lower.contains("<blockquote") || lower.contains("<mp-common-mpaudio")
                || lower.contains("<mp-common-videosnap") || lower.contains("video_iframe")) {
            return true;
        }
        if (htmlToText(region).length() >= 10) {
            return true;
        }
        return lower.contains("<img") && lower.contains("data-src");
    }

    // ---------- 来源账号与头像 ----------

    /** 账号名称：优先页面脚本里的公众号昵称，其次 meta 的 og:article:author / author。 */
    private static String extractAccountName(String source) {
        for (String key : new String[]{"nick_name", "profile_nickname", "nickname"}) {
            String value = extractJsStringField(source, key);
            if (value == null) {
                continue;
            }
            String account = cleanText(decodeEntities(decodeJsEscapes(value)));
            if (!account.isEmpty() && !account.contains("action isn")) {
                return account;
            }
        }
        for (String meta : new String[]{"og:article:author", "author"}) {
            String value = extractMetaContent(source, meta);
            String account = cleanText(decodeEntities(decodeJsEscapes(value)));
            if (!account.isEmpty()) {
                return account;
            }
        }
        return "";
    }

    /** 账号头像地址：优先 round_head_img（qpic），其次 hd_head_img / ori_head_img_url（qlogo）。 */
    private static String extractAvatarUrl(String source) {
        for (String key : new String[]{"round_head_img", "hd_head_img", "ori_head_img_url"}) {
            String value = extractJsStringField(source, key);
            String url = normalizeAvatarUrl(value);
            if (url != null) {
                return url;
            }
        }
        return "";
    }

    private static String normalizeAvatarUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        value = value.replace("\\x26amp;", "&")
                .replace("\\x26", "&")
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("&#38;", "&")
                .replace("&#x26;", "&")
                .replace("\\u0026", "&");
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        int cut = value.length();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\'' || c == '<' || c == '>' || c == ')' || Character.isWhitespace(c)) {
                cut = i;
                break;
            }
        }
        value = value.substring(0, cut);
        if (value.startsWith("http://")) {
            value = "https://" + value.substring("http://".length());
        }
        if (!value.startsWith("https://")) {
            return null;
        }
        String host = hostOf(value);
        if (host == null) {
            return null;
        }
        String hostLower = host.toLowerCase(Locale.US);
        boolean allowed = hostLower.equals("qpic.cn") || hostLower.endsWith(".qpic.cn")
                || hostLower.equals("qlogo.cn") || hostLower.endsWith(".qlogo.cn");
        return allowed ? value : null;
    }

    private static String truncateText(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength).trim() + "…";
    }

    // ---------- 标题 ----------

    private static String extractTitle(String html) {
        // og:title（属性顺序不固定，先找包含 og:title 的 meta 标签再取 content）
        Matcher meta = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        while (meta.find()) {
            String tag = meta.group();
            if (!tag.toLowerCase(Locale.US).contains("og:title")) {
                continue;
            }
            String content = attributeValue(tag, "content");
            if (content != null && !content.trim().isEmpty()) {
                return cleanText(htmlToInlineText(decodeEntities(content)));
            }
        }
        Matcher h1 = Pattern.compile(
                "<h1\\b[^>]*id\\s*=\\s*[\"']activity-name[\"'][^>]*>(.*?)</h1>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(html);
        if (h1.find()) {
            String text = cleanText(decodeEntities(stripTags(h1.group(1))));
            if (!text.isEmpty()) {
                return text;
            }
        }
        Matcher title = Pattern.compile("<title[^>]*>(.*?)</title>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(html);
        if (title.find()) {
            String text = cleanText(decodeEntities(stripTags(title.group(1))));
            if (!text.isEmpty()) {
                return text;
            }
        }
        return DEFAULT_TITLE;
    }

    public static String extractMetaContent(String html, String property) {
        Matcher meta = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        String lowerProperty = property.toLowerCase(Locale.US);
        while (meta.find()) {
            String tag = meta.group();
            String lowerTag = tag.toLowerCase(Locale.US);
            if (!lowerTag.contains(lowerProperty)) {
                continue;
            }
            String content = attributeValue(tag, "content");
            if (content != null) {
                return content;
            }
        }
        return "";
    }

    private static String attributeValue(String tag, String name) {
        Matcher matcher = Pattern.compile(
                "\\b" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
                Pattern.CASE_INSENSITIVE).matcher(tag);
        if (!matcher.find()) {
            return null;
        }
        return firstGroup(matcher);
    }

    // ---------- 图片贴（picture_page_info_list） ----------

    private static void extractPicturePostImages(String html, List<String> out) {
        Matcher matcher = Pattern.compile("picture_page_info_list\\s*[:=]\\s*\\[").matcher(html);
        if (!matcher.find()) {
            return;
        }
        int openBracket = matcher.end() - 1;
        int closeBracket = findMatching(html, openBracket, '[', ']');
        if (closeBracket < 0) {
            return;
        }
        String array = html.substring(openBracket + 1, closeBracket);
        int cursor = 0;
        while (cursor < array.length() && out.size() < MAX_IMAGES * 2) {
            int openObject = array.indexOf('{', cursor);
            if (openObject < 0) {
                break;
            }
            int closeObject = findMatching(array, openObject, '{', '}');
            if (closeObject < 0) {
                break;
            }
            String item = array.substring(openObject, closeObject + 1);
            String url = findTopLevelCdnUrl(item);
            if (url == null) {
                url = firstCdnUrl(item);
            }
            if (url != null) {
                out.add(url);
            }
            cursor = closeObject + 1;
        }
    }

    /** 在单个条目对象里只取最外层（depth==1）的 cdn_url 字段，跳过 live_photo / share_cover 等嵌套值。 */
    private static String findTopLevelCdnUrl(String item) {
        int length = item.length();
        int depth = 0;
        int i = 0;
        while (i < length) {
            char ch = item.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = skipString(item, i, ch);
                if (end < 0) {
                    return null;
                }
                i = end + 1;
                continue;
            }
            if (ch == '{') {
                depth++;
                i++;
                continue;
            }
            if (ch == '}') {
                depth--;
                i++;
                continue;
            }
            if (depth == 1 && ch == 'c' && item.startsWith("cdn_url", i) && isKeyBoundary(item, i)) {
                int j = i + "cdn_url".length();
                j = skipSpaces(item, j);
                if (j < length && item.charAt(j) == ':') {
                    j = skipSpaces(item, j + 1);
                    String value = readJsQuoted(item, j);
                    if (value != null) {
                        return value;
                    }
                }
            }
            i++;
        }
        return null;
    }

    /** 读取图片贴的正文文字：优先 content_noencode，没有时在同一段 JS 数据里找 desc。 */
    private static String extractPictureText(String source) {
        String content = extractJsStringField(source, "content_noencode");
        String text = content == null ? "" : htmlToText(content);
        if (!text.isEmpty()) {
            return text;
        }
        int anchor = source.indexOf("content_noencode");
        if (anchor < 0) {
            anchor = source.indexOf("picture_page_info_list");
        }
        if (anchor <= 0) {
            return "";
        }
        int from = Math.max(0, anchor - 4000);
        int to = Math.min(source.length(), anchor + 2000);
        String window = source.substring(from, to);
        Matcher matcher = Pattern.compile("\\bdesc\\s*:\\s*('|\"|`)").matcher(window);
        String found = null;
        while (matcher.find()) {
            char quote = window.charAt(matcher.end() - 1);
            String value = readJsString(window, matcher.end(), quote);
            if (value != null && !value.trim().isEmpty() && !value.contains("action isn")) {
                found = value;
            }
        }
        if (found == null) {
            return "";
        }
        return htmlToText(decodeJsEscapes(found));
    }

    private static boolean isKeyBoundary(String text, int index) {
        if (index > 0) {
            char before = text.charAt(index - 1);
            if (Character.isLetterOrDigit(before) || before == '_' || before == '$') {
                return false;
            }
        }
        int after = index + "cdn_url".length();
        if (after < text.length()) {
            char c = text.charAt(after);
            return !(Character.isLetterOrDigit(c) || c == '_' || c == '$');
        }
        return true;
    }

    /** 读取形如 key: '...' 的 JS 字符串字段并解码转义（\xNN / \n / \' 等）。 */
    private static String extractJsStringField(String source, String fieldName) {
        Matcher matcher = Pattern.compile("\\b" + Pattern.quote(fieldName) + "\\s*:\\s*('|\"|`)")
                .matcher(source);
        if (!matcher.find()) {
            return null;
        }
        char quote = source.charAt(matcher.end() - 1);
        return readJsString(source, matcher.end(), quote);
    }

    /** 从 start（开引号之后）读取 JS 字符串，支持十六进制/八进制转义、换行转义及转义引号。 */
    private static String readJsString(String text, int start, char quote) {
        StringBuilder builder = new StringBuilder();
        int i = start;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == quote) {
                return builder.toString();
            }
            if (ch == '\\' && i + 1 < length) {
                char next = text.charAt(i + 1);
                if (next == 'x' && i + 3 < length) {
                    try {
                        builder.append((char) Integer.parseInt(text.substring(i + 2, i + 4), 16));
                        i += 4;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // 不是合法的 \xNN，按普通字符处理
                    }
                } else if (next == 'u' && i + 5 < length) {
                    try {
                        builder.append((char) Integer.parseInt(text.substring(i + 2, i + 6), 16));
                        i += 6;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // 不是合法的 Unicode 转义
                    }
                } else if (next == 'n') {
                    builder.append('\n');
                    i += 2;
                    continue;
                } else if (next == 'r') {
                    builder.append('\r');
                    i += 2;
                    continue;
                } else if (next == 't') {
                    builder.append('\t');
                    i += 2;
                    continue;
                } else if (next == 'b') {
                    builder.append('\b');
                    i += 2;
                    continue;
                } else if (next == 'f') {
                    builder.append('\f');
                    i += 2;
                    continue;
                }
                builder.append(next);
                i += 2;
                continue;
            }
            builder.append(ch);
            i++;
        }
        return null;
    }

    /** 不区分引号上下文的 JS 转义解码（用于已经取出的字符串片段）。 */
    private static String decodeJsEscapes(String text) {
        if (text == null || text.indexOf('\\') < 0) {
            return text == null ? "" : text;
        }
        StringBuilder builder = new StringBuilder();
        int i = 0;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '\\' && i + 1 < length) {
                char next = text.charAt(i + 1);
                if (next == 'x' && i + 3 < length) {
                    try {
                        builder.append((char) Integer.parseInt(text.substring(i + 2, i + 4), 16));
                        i += 4;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // 按普通字符处理
                    }
                } else if (next == 'n') {
                    builder.append('\n');
                    i += 2;
                    continue;
                } else if (next == 'r') {
                    builder.append('\r');
                    i += 2;
                    continue;
                } else if (next == 't') {
                    builder.append('\t');
                    i += 2;
                    continue;
                } else if (next == 'u' && i + 5 < length) {
                    try {
                        builder.append((char) Integer.parseInt(text.substring(i + 2, i + 6), 16));
                        i += 6;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // 按普通字符处理
                    }
                }
                builder.append(next);
                i += 2;
                continue;
            }
            builder.append(ch);
            i++;
        }
        return builder.toString();
    }

    private static String readJsQuoted(String text, int start) {
        if (start >= text.length()) {
            return null;
        }
        char quote = text.charAt(start);
        if (quote != '\'' && quote != '"' && quote != '`') {
            return null;
        }
        return readJsString(text, start + 1, quote);
    }

    private static String firstCdnUrl(String item) {
        Matcher matcher = Pattern.compile("\\bcdn_url\\s*:\\s*'([^']+)'").matcher(item);
        if (matcher.find()) {
            return matcher.group(1);
        }
        matcher = Pattern.compile("\\bcdn_url\\s*:\\s*\"([^\"]+)\"").matcher(item);
        return matcher.find() ? matcher.group(1) : null;
    }

    // ---------- 普通图文（js_content） ----------

    /** 返回 js_content / rich_media_content 正文区域的 HTML 片段；找不到返回 null。 */
    public static String contentRegion(String html) {
        int start = indexOfIgnoreCase(html, "id=\"js_content\"");
        int markerLength = "id=\"js_content\"".length();
        if (start < 0) {
            start = indexOfIgnoreCase(html, "id='js_content'");
            markerLength = "id='js_content'".length();
        }
        if (start < 0) {
            start = indexOfIgnoreCase(html, "id=js_content");
            markerLength = "id=js_content".length();
        }
        if (start < 0) {
            start = indexOfIgnoreCase(html, "rich_media_content");
            markerLength = "rich_media_content".length();
        }
        if (start < 0) {
            return null;
        }
        int from = start + markerLength;
        // 定位到 js_content / rich_media_content 所在开始标签的 '>' 之后，避免把标签剩余属性当正文
        int tagEnd = html.indexOf('>', from);
        if (tagEnd > from && tagEnd - from < 800) {
            from = tagEnd + 1;
        }
        int stop = Math.min(html.length(), from + 1_500_000);
        for (String stopMarker : new String[]{"id=\"js_tags\"", "id='js_tags'", "class=\"rich_media_tool",
                "class='rich_media_tool", "id=\"js_pc_qr_code\"", "id='js_pc_qr_code'"}) {
            int idx = indexOfIgnoreCase(html, stopMarker, from);
            if (idx > 0 && idx < stop) {
                stop = idx;
            }
        }
        int scriptIdx = indexOfIgnoreCase(html, "<script", from);
        if (scriptIdx > 0 && scriptIdx < stop) {
            stop = scriptIdx;
        }
        return html.substring(from, stop);
    }

    private static void extractFallbackImages(String html, List<String> out) {
        collectImgUrls(html, out);
    }

    private static void collectImgUrls(String html, List<String> out) {
        Matcher tags = IMG_TAG.matcher(html);
        while (tags.find()) {
            String tag = tags.group();
            String value = attrFromTag(tag, ATTR_DATA_SRC);
            if (value == null || value.trim().isEmpty()) {
                value = attrFromTag(tag, ATTR_SRC);
            }
            if (value == null) {
                continue;
            }
            value = decodeEntities(value.trim());
            if (!value.toLowerCase(Locale.US).startsWith("http")) {
                continue;
            }
            if (normalizeImageUrl(value) == null) {
                continue;
            }
            out.add(value);
        }
    }

    private static String attrFromTag(String tag, Pattern pattern) {
        Matcher matcher = pattern.matcher(tag);
        if (!matcher.find()) {
            return null;
        }
        return firstGroup(matcher);
    }

    // ---------- 正文纯文本 ----------

    /** HTML 片段转纯文本：实体解码、<br>/块级关闭标签转换行、去标签、整理空白。 */
    private static String htmlToText(String source) {
        if (source == null || source.isEmpty()) {
            return "";
        }
        String text = decodeEntities(source);
        text = text.replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</p\\s*>", "\n")
                .replaceAll("(?i)</div\\s*>", "\n")
                .replaceAll("(?i)</section\\s*>", "\n")
                .replaceAll("(?i)</li\\s*>", "\n")
                .replaceAll("(?i)</h[1-6]\\s*>", "\n");
        text = text.replaceAll("<[^>]+>", "");
        text = decodeEntities(text);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replace('\u00A0', ' ').replace('\u3000', ' ');
        text = text.replaceAll("[ \\t\\f\\x0B]+", " ");
        text = text.replaceAll(" *\\n *", "\n");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private static String htmlToInlineText(String source) {
        return source == null ? "" : source.replaceAll("<[^>]+>", "");
    }

    // ---------- 图片地址 ----------

    /** 规范化图片地址：解析转义、解码 HTML 实体、http→https，只接受 qpic.cn 域名的图片。 */
    public static String normalizeImageUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        // JS 字符串 / HTML 里的转义
        value = value.replace("\\x26amp;", "&")
                .replace("\\x26", "&")
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("&#38;", "&")
                .replace("&#x26;", "&")
                .replace("\\u0026", "&");
        if (value.startsWith("//")) {
            value = "https:" + value;
        }
        String lower = value.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null;
        }
        // 去掉首尾异常空白；截断地址里可能混入的引号/尖括号
        int cut = value.length();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\'' || c == '<' || c == '>' || c == ')' || Character.isWhitespace(c)) {
                cut = i;
                break;
            }
        }
        value = value.substring(0, cut);
        if (value.startsWith("http://")) {
            value = "https://" + value.substring("http://".length());
        }
        String host = hostOf(value);
        if (host == null) {
            return null;
        }
        String hostLower = host.toLowerCase(Locale.US);
        if (!(hostLower.equals("qpic.cn") || hostLower.endsWith(".qpic.cn"))) {
            return null;
        }
        return value;
    }

    private static String hostOf(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return null;
        }
        int start = scheme + 3;
        int end = start;
        while (end < url.length()) {
            char c = url.charAt(end);
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                break;
            }
            end++;
        }
        if (end <= start) {
            return null;
        }
        return url.substring(start, end);
    }

    // ---------- 扫描与文本工具 ----------

    private static int findMatching(String text, int openIndex, char open, char close) {
        int depth = 0;
        int i = openIndex;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = skipString(text, i, ch);
                if (end < 0) {
                    return -1;
                }
                i = end + 1;
                continue;
            }
            if (ch == open) {
                depth++;
            } else if (ch == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int skipString(String text, int quoteIndex, char quote) {
        int i = quoteIndex + 1;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '\\') {
                i += 2;
                continue;
            }
            if (ch == quote) {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static int skipSpaces(String text, int index) {
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private static String firstGroup(Matcher matcher) {
        for (int i = 2; i <= matcher.groupCount(); i++) {
            if (matcher.group(i) != null) {
                return matcher.group(i);
            }
        }
        return matcher.group(1);
    }

    private static int indexOfIgnoreCase(String text, String needle) {
        return indexOfIgnoreCase(text, needle, 0);
    }

    private static int indexOfIgnoreCase(String text, String needle, int fromIndex) {
        int max = text.length() - needle.length();
        char first = Character.toLowerCase(needle.charAt(0));
        for (int i = Math.max(0, fromIndex); i <= max; i++) {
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

    private static String stripTags(String text) {
        return text.replaceAll("<[^>]+>", " ");
    }

    private static String cleanText(String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    public static String decodeEntities(String text) {
        if (text == null || text.indexOf('&') < 0) {
            return text == null ? "" : text;
        }
        StringBuilder builder = new StringBuilder(text.length());
        int i = 0;
        int length = text.length();
        while (i < length) {
            char ch = text.charAt(i);
            if (ch == '&') {
                int semi = text.indexOf(';', i + 1);
                if (semi > i + 1 && semi - i <= 10) {
                    String entity = text.substring(i + 1, semi);
                    String decoded = decodeEntity(entity);
                    if (decoded != null) {
                        builder.append(decoded);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            builder.append(ch);
            i++;
        }
        return builder.toString();
    }

    private static String decodeEntity(String entity) {
        String lower = entity.toLowerCase(Locale.US);
        switch (lower) {
            case "amp":
                return "&";
            case "quot":
                return "\"";
            case "apos":
                return "'";
            case "lt":
                return "<";
            case "gt":
                return ">";
            case "nbsp":
                return " ";
            default:
                break;
        }
        try {
            if (lower.startsWith("#x")) {
                return new String(Character.toChars(Integer.parseInt(lower.substring(2), 16)));
            }
            if (lower.startsWith("#")) {
                return new String(Character.toChars(Integer.parseInt(lower.substring(1))));
            }
        } catch (Exception ignored) {
            // 非法实体按原文保留
        }
        return null;
    }
}
