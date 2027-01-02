package com.dsh.palettecard;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公众号文章富文本解析（纯 Java，无 Android 依赖）：
 * 把 js_content 正文拆成可按顺序渲染的块（标题、段落、图片、代码块、引用、列表、语音、视频、直播卡片、分隔线），
 * 同时从页面脚本里找出语音/视频的离线下载地址。不支持的标签会降级为普通段落，保证正文不丢。
 */
public final class RichArticleParser {

    public static final String TYPE_HEADING = "heading";
    public static final String TYPE_PARAGRAPH = "paragraph";
    public static final String TYPE_IMAGE = "image";
    public static final String TYPE_CODE = "code";
    public static final String TYPE_QUOTE = "quote";
    public static final String TYPE_LIST = "list";
    public static final String TYPE_AUDIO = "audio";
    public static final String TYPE_VIDEO = "video";
    public static final String TYPE_LIVE = "live";
    public static final String TYPE_HR = "hr";
    public static final String TYPE_TABLE = "table";

    private static final String AUDIO_URL_PREFIX =
            "https://res.wx.qq.com/voice/getvoice?mediaid=";
    private static final int MAX_BLOCKS = 2000;

    private RichArticleParser() {
    }

    public static final class Block {
        public String type = "";
        /** 文本块：可交给 Html.fromHtml 的内联 HTML；代码块：原始代码文本 */
        public String text = "";
        public int level = 0;
        public String color = "";
        public String remoteUrl = "";
        public String file = "";
        public String coverUrl = "";
        public String coverFile = "";
        public String title = "";
        public String subtitle = "";
        public String intro = "";
        public long durationMs = 0L;
        public double ratio = 0;
        public String lang = "";
        public int imageIndex = -1;
        /** 图片在原文里的显示宽度（CSS px，来自内联 style 的 width/max-width）；0 表示按正文满宽显示。 */
        public int widthPx = 0;
        /** 表格块的行列数据 */
        public final List<List<TableCell>> table = new ArrayList<>();
    }

    /** 表格单元格：保留内联样式里常用的背景色、文字颜色、字号、对齐与合并信息。 */
    public static final class TableCell {
        public String text = "";
        public int colspan = 1;
        public int rowspan = 1;
        public boolean header = false;
        public boolean bold = false;
        public String background = "";
        public String color = "";
        public int fontSize = 0;
        public String align = "";
    }

    public static final class Parsed {
        public String title = "";
        public String account = "";
        public String avatarUrl = "";
        public String coverUrl = "";
        public String plainText = "";
        public final List<Block> blocks = new ArrayList<>();
        public int imageCount;
        public int audioCount;
        public int videoCount;
    }

    private static final class VideoInfo {
        final String url;
        final long durationMs;

        VideoInfo(String url, long durationMs) {
            this.url = url;
            this.durationMs = durationMs;
        }
    }

    private static final class Node {
        final String tag;
        final String rawText;
        final Map<String, String> attrs = new HashMap<>();
        final List<Node> children = new ArrayList<>();

        Node(String tag, String rawText) {
            this.tag = tag;
            this.rawText = rawText;
        }

        Node(String tag) {
            this(tag, null);
        }

        boolean isText() {
            return "#text".equals(tag);
        }
    }

    private static final Set<String> VOID_TAGS = new HashSet<>(Arrays.asList(
            "br", "img", "hr", "input", "meta", "link", "source", "embed", "area",
            "base", "col", "param", "track", "wbr"));

    private static final Set<String> BLOCK_TAGS = new HashSet<>(Arrays.asList(
            "p", "div", "section", "article", "figure", "figcaption", "header", "footer",
            "center", "h1", "h2", "h3", "h4", "h5", "h6", "pre", "blockquote",
            "ul", "ol", "li", "hr", "img", "iframe", "table", "thead", "tbody", "tfoot",
            "tr", "td", "th", "dl", "dt", "dd", "mp-common-mpaudio", "mp-common-videosnap",
            "mp-style-type"));

    // ---------- 入口 ----------

    /** 解析整页 HTML 中的公众号文章；不是文章时 blocks 为空。 */
    public static Parsed parse(String html) {
        Parsed out = new Parsed();
        String source = html == null ? "" : html;
        WeChatHtmlParser.Parsed meta = WeChatHtmlParser.parse(source);
        out.title = meta.title == null ? "" : meta.title;
        out.account = meta.account == null ? "" : meta.account;
        out.avatarUrl = meta.avatarUrl == null ? "" : meta.avatarUrl;
        String ogImage = WeChatHtmlParser.extractMetaContent(source, "og:image");
        String cover = WeChatHtmlParser.normalizeImageUrl(WeChatHtmlParser.decodeEntities(ogImage));
        out.coverUrl = cover == null ? "" : cover;

        String region = WeChatHtmlParser.contentRegion(source);
        if (region == null || region.trim().isEmpty()) {
            return out;
        }
        Map<String, VideoInfo> videos = extractVideoMap(source);
        Node root = parseFragment(region);
        walk(root, out.blocks, videos);

        StringBuilder plain = new StringBuilder();
        for (Block block : out.blocks) {
            if (TYPE_IMAGE.equals(block.type)) {
                out.imageCount++;
                continue;
            }
            if (TYPE_AUDIO.equals(block.type)) {
                out.audioCount++;
                appendPlain(plain, block.title);
                continue;
            }
            if (TYPE_VIDEO.equals(block.type)) {
                out.videoCount++;
                appendPlain(plain, "视频");
                continue;
            }
            if (TYPE_LIVE.equals(block.type)) {
                appendPlain(plain, block.title);
                appendPlain(plain, block.subtitle);
                appendPlain(plain, block.intro);
                continue;
            }
            if (TYPE_HR.equals(block.type)) {
                continue;
            }
            if (TYPE_TABLE.equals(block.type)) {
                for (List<TableCell> row : block.table) {
                    for (TableCell cell : row) {
                        appendPlain(plain, stripTags(cell.text));
                    }
                }
                continue;
            }
            if (TYPE_CODE.equals(block.type)) {
                appendPlain(plain, block.text);
                continue;
            }
            appendPlain(plain, stripTags(block.text));
        }
        out.plainText = plain.toString().trim();
        return out;
    }

    private static void appendPlain(StringBuilder builder, String value) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        if (builder.length() > 0) {
            builder.append('\n');
        }
        builder.append(trimmed);
    }

    // ---------- 轻量 HTML DOM 解析 ----------

    private static Node parseFragment(String html) {
        Node root = new Node("#root");
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        StringBuilder text = new StringBuilder();
        int i = 0;
        int n = html.length();
        while (i < n) {
            char c = html.charAt(i);
            if (c != '<') {
                text.append(c);
                i++;
                continue;
            }
            if (text.length() > 0) {
                addText(stack.peek(), text.toString());
                text.setLength(0);
            }
            if (html.startsWith("<!--", i)) {
                int end = html.indexOf("-->", i + 4);
                i = end < 0 ? n : end + 3;
                continue;
            }
            if (html.startsWith("<![CDATA[", i)) {
                int end = html.indexOf("]]>", i + 9);
                if (end < 0) {
                    end = n;
                }
                addText(stack.peek(), html.substring(i + 9, end));
                i = Math.min(n, end + 3);
                continue;
            }
            if (html.startsWith("<!", i) || html.startsWith("<?", i)) {
                int end = html.indexOf('>', i + 2);
                i = end < 0 ? n : end + 1;
                continue;
            }
            if (html.startsWith("</", i)) {
                int end = html.indexOf('>', i + 2);
                if (end < 0) {
                    end = n;
                }
                String name = html.substring(i + 2, end).trim().toLowerCase(Locale.US);
                int space = name.indexOf(' ');
                if (space > 0) {
                    name = name.substring(0, space);
                }
                closeTag(stack, name);
                i = end + 1;
                continue;
            }
            int j = i + 1;
            char quote = 0;
            while (j < n) {
                char cj = html.charAt(j);
                if (quote != 0) {
                    if (cj == quote) {
                        quote = 0;
                    }
                } else if (cj == '"' || cj == '\'') {
                    quote = cj;
                } else if (cj == '>') {
                    break;
                }
                j++;
            }
            if (j >= n) {
                text.append(html.substring(i));
                break;
            }
            String inner = html.substring(i + 1, j);
            boolean selfClosing = false;
            int innerEnd = inner.length();
            while (innerEnd > 0 && Character.isWhitespace(inner.charAt(innerEnd - 1))) {
                innerEnd--;
            }
            if (innerEnd > 0 && inner.charAt(innerEnd - 1) == '/') {
                selfClosing = true;
                inner = inner.substring(0, innerEnd - 1);
            }
            int k = 0;
            while (k < inner.length() && !Character.isWhitespace(inner.charAt(k))
                    && inner.charAt(k) != '/') {
                k++;
            }
            String tag = inner.substring(0, k).toLowerCase(Locale.US);
            i = j + 1;
            if (tag.isEmpty()) {
                continue;
            }
            Node el = new Node(tag);
            parseAttrs(inner.substring(k), el.attrs);
            stack.peek().children.add(el);
            if (selfClosing || VOID_TAGS.contains(tag)) {
                continue;
            }
            if ("script".equals(tag) || "style".equals(tag)) {
                int end = indexOfIgnoreCase(html, "</" + tag, i);
                if (end >= 0) {
                    int close = html.indexOf('>', end);
                    i = close < 0 ? n : close + 1;
                } else {
                    i = n;
                }
                continue;
            }
            stack.push(el);
        }
        if (text.length() > 0) {
            addText(stack.peek(), text.toString());
        }
        return root;
    }

    private static void closeTag(Deque<Node> stack, String name) {
        if (name.isEmpty()) {
            return;
        }
        boolean found = false;
        for (Node node : stack) {
            if (name.equals(node.tag)) {
                found = true;
                break;
            }
        }
        if (!found) {
            return;
        }
        while (stack.size() > 1) {
            Node top = stack.pop();
            if (name.equals(top.tag)) {
                return;
            }
        }
    }

    private static void addText(Node parent, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        parent.children.add(new Node("#text", value));
    }

    private static void parseAttrs(String source, Map<String, String> out) {
        int i = 0;
        int n = source.length();
        while (i < n) {
            while (i < n && (Character.isWhitespace(source.charAt(i)) || source.charAt(i) == '/')) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int nameStart = i;
            while (i < n && !Character.isWhitespace(source.charAt(i))
                    && source.charAt(i) != '=' && source.charAt(i) != '/') {
                i++;
            }
            String name = source.substring(nameStart, i).toLowerCase(Locale.US);
            while (i < n && Character.isWhitespace(source.charAt(i))) {
                i++;
            }
            if (i < n && source.charAt(i) == '=') {
                i++;
                while (i < n && Character.isWhitespace(source.charAt(i))) {
                    i++;
                }
                String value;
                if (i < n && (source.charAt(i) == '"' || source.charAt(i) == '\'')) {
                    char q = source.charAt(i++);
                    int start = i;
                    while (i < n && source.charAt(i) != q) {
                        i++;
                    }
                    value = source.substring(start, Math.min(i, n));
                    if (i < n) {
                        i++;
                    }
                } else {
                    int start = i;
                    while (i < n && !Character.isWhitespace(source.charAt(i))) {
                        i++;
                    }
                    value = source.substring(start, i);
                }
                if (!name.isEmpty()) {
                    out.put(name, value);
                }
            } else if (!name.isEmpty()) {
                out.put(name, "");
            }
        }
    }

    private static String attr(Node node, String... names) {
        for (String name : names) {
            String value = node.attrs.get(name);
            if (value != null && !value.trim().isEmpty()) {
                return value;
            }
        }
        return "";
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

    // ---------- 块提取 ----------

    private static void walk(Node parent, List<Block> out, Map<String, VideoInfo> videos) {
        List<Node> inline = new ArrayList<>();
        for (Node child : parent.children) {
            if (out.size() >= MAX_BLOCKS) {
                break;
            }
            if (child.isText()) {
                inline.add(child);
                continue;
            }
            if (isBlockTag(child.tag) || containsBlockDescendant(child)) {
                flushInline(inline, out);
                handleBlock(child, out, videos);
            } else {
                inline.add(child);
            }
        }
        flushInline(inline, out);
    }

    private static boolean isBlockTag(String tag) {
        return BLOCK_TAGS.contains(tag);
    }

    private static boolean containsBlockDescendant(Node node) {
        for (Node child : node.children) {
            if (child.isText()) {
                continue;
            }
            if (isBlockTag(child.tag)) {
                return true;
            }
            if (containsBlockDescendant(child)) {
                return true;
            }
        }
        return false;
    }

    private static void flushInline(List<Node> nodes, List<Block> out) {
        if (nodes.isEmpty() || out.size() >= MAX_BLOCKS) {
            nodes.clear();
            return;
        }
        StringBuilder html = new StringBuilder();
        for (Node node : nodes) {
            serializeInline(node, html);
        }
        nodes.clear();
        String content = trimInlineHtml(html.toString());
        if (stripTags(content).trim().isEmpty() && !content.contains("<img")) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_PARAGRAPH;
        block.text = content;
        out.add(block);
    }

    private static String trimInlineHtml(String html) {
        String value = html == null ? "" : html;
        value = value.replaceAll("^(\\s|<br\\s*/?>)+", "");
        value = value.replaceAll("(\\s|<br\\s*/?>)+$", "");
        return value.trim();
    }

    private static void handleBlock(Node el, List<Block> out, Map<String, VideoInfo> videos) {
        String tag = el.tag;
        if ("h1".equals(tag) || "h2".equals(tag) || "h3".equals(tag)
                || "h4".equals(tag) || "h5".equals(tag) || "h6".equals(tag)) {
            String content = trimInlineHtml(serializeChildren(el));
            if (stripTags(content).trim().isEmpty()) {
                return;
            }
            Block block = new Block();
            block.type = TYPE_HEADING;
            block.level = tag.charAt(1) - '0';
            block.text = content;
            block.color = extractFirstColor(el);
            out.add(block);
            return;
        }
        if ("pre".equals(tag)) {
            String code = extractCodeText(el);
            if (code.trim().isEmpty()) {
                return;
            }
            Block block = new Block();
            block.type = TYPE_CODE;
            block.text = code;
            block.lang = cleanAttr(attr(el, "data-lang", "lang"));
            out.add(block);
            return;
        }
        if ("blockquote".equals(tag)) {
            String content = trimInlineHtml(serializeChildrenWithBreaks(el));
            if (stripTags(content).trim().isEmpty()) {
                return;
            }
            Block block = new Block();
            block.type = TYPE_QUOTE;
            block.text = content;
            out.add(block);
            return;
        }
        if ("ul".equals(tag) || "ol".equals(tag)) {
            String cls = attr(el, "class").toLowerCase(Locale.US);
            if (cls.contains("code-snippet__line-index")) {
                return;
            }
            boolean ordered = "ol".equals(tag);
            int index = 0;
            for (Node child : el.children) {
                if (child.isText()) {
                    continue;
                }
                if (!"li".equals(child.tag)) {
                    if (isBlockTag(child.tag)) {
                        handleBlock(child, out, videos);
                    }
                    continue;
                }
                index++;
                String content = trimInlineHtml(serializeChildrenWithBreaks(child));
                if (stripTags(content).trim().isEmpty()) {
                    continue;
                }
                Block block = new Block();
                block.type = TYPE_LIST;
                block.text = "<b>" + (ordered ? index + ". " : "• ") + "</b>" + content;
                out.add(block);
            }
            return;
        }
        if ("hr".equals(tag)) {
            Block block = new Block();
            block.type = TYPE_HR;
            out.add(block);
            return;
        }
        if ("img".equals(tag)) {
            handleImage(el, out);
            return;
        }
        if ("iframe".equals(tag)) {
            handleIframe(el, out, videos);
            return;
        }
        if ("mp-common-mpaudio".equals(tag)) {
            handleAudio(el, out);
            return;
        }
        if ("mp-common-videosnap".equals(tag)) {
            handleVideoSnap(el, out);
            return;
        }
        if ("table".equals(tag)) {
            handleTable(el, out, videos);
            return;
        }
        if ("mp-style-type".equals(tag)) {
            return;
        }
        // p / section / div / li / td / table 等容器：继续向下拆块
        walk(el, out, videos);
    }

    private static void handleImage(Node el, List<Block> out) {
        String raw = attr(el, "data-src", "src");
        String url = WeChatHtmlParser.normalizeImageUrl(raw);
        if (url == null) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_IMAGE;
        block.remoteUrl = url;
        block.ratio = parseDouble(attr(el, "data-ratio"), 0);
        block.widthPx = extractImageWidthPx(attr(el, "style"));
        block.text = cleanAttr(attr(el, "alt"));
        out.add(block);
    }

    /** 从图片内联样式里读取 CSS px 宽度（width 优先，其次 max-width）；百分比宽度返回 0 表示满宽。 */
    private static int extractImageWidthPx(String styleAttr) {
        Map<String, String> style = parseStyle(styleAttr);
        Integer width = cssPx(style.get("width"));
        if (width != null && width > 0) {
            return width;
        }
        Integer maxWidth = cssPx(style.get("max-width"));
        if (maxWidth != null && maxWidth > 0) {
            return maxWidth;
        }
        return 0;
    }

    private static Integer cssPx(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("^(\\d+(?:\\.\\d+)?)px$")
                .matcher(value.trim().toLowerCase(Locale.US));
        if (!matcher.find()) {
            return null;
        }
        try {
            return (int) Math.round(Double.parseDouble(matcher.group(1)));
        } catch (Exception error) {
            return null;
        }
    }

    private static void handleTable(Node table, List<Block> out, Map<String, VideoInfo> videos) {
        List<Node> rows = new ArrayList<>();
        collectTableRows(table, rows);
        if (rows.isEmpty()) {
            walk(table, out, videos);
            return;
        }
        List<List<TableCell>> grid = new ArrayList<>();
        boolean anyText = false;
        for (Node tr : rows) {
            List<TableCell> cells = new ArrayList<>();
            for (Node child : tr.children) {
                if (child.isText()) {
                    continue;
                }
                if (!"td".equals(child.tag) && !"th".equals(child.tag)) {
                    continue;
                }
                TableCell cell = new TableCell();
                cell.header = "th".equals(child.tag);
                cell.colspan = Math.max(1, parseInt(attr(child, "colspan")));
                cell.rowspan = Math.max(1, parseInt(attr(child, "rowspan")));
                Map<String, String> style = parseStyle(attr(child, "style"));
                String background = cssColor(style.get("background-color"));
                if (background == null) {
                    background = cssColor(style.get("background"));
                }
                cell.background = background == null ? "" : background;
                String color = cssColor(style.get("color"));
                cell.color = color == null ? "" : color;
                Integer fontSize = cssPx(style.get("font-size"));
                cell.fontSize = fontSize == null ? 0 : fontSize;
                String weight = style.get("font-weight");
                cell.bold = cell.header || (weight != null && (weight.contains("bold")
                        || parseDouble(weight.replaceAll("[^0-9]", ""), 0) >= 600));
                String align = style.get("text-align");
                cell.align = align == null ? "" : align;
                String content = trimInlineHtml(serializeChildrenWithBreaks(child));
                cell.text = content;
                if (!stripTags(content).trim().isEmpty()) {
                    anyText = true;
                }
                cells.add(cell);
            }
            if (!cells.isEmpty()) {
                grid.add(cells);
            }
        }
        if (grid.isEmpty() || !anyText) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_TABLE;
        block.table.addAll(grid);
        out.add(block);
    }

    private static void collectTableRows(Node node, List<Node> rows) {
        for (Node child : node.children) {
            if (child.isText()) {
                continue;
            }
            if ("tr".equals(child.tag)) {
                rows.add(child);
            } else if ("table".equals(child.tag)) {
                // 嵌套表格不并入外层表格的行
            } else if ("thead".equals(child.tag) || "tbody".equals(child.tag)
                    || "tfoot".equals(child.tag)) {
                collectTableRows(child, rows);
            }
        }
    }

    private static void handleIframe(Node el, List<Block> out, Map<String, VideoInfo> videos) {
        String cls = attr(el, "class").toLowerCase(Locale.US);
        String vid = attr(el, "data-mpvid");
        if (vid.isEmpty() && cls.contains("video_iframe")) {
            String src = attr(el, "data-src");
            Matcher matcher = Pattern.compile("(?:^|[?&])vid=([A-Za-z0-9_]+)").matcher(src);
            if (matcher.find()) {
                vid = matcher.group(1);
            }
        }
        if (!cls.contains("video_iframe") && vid.isEmpty()) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_VIDEO;
        block.ratio = parseDouble(attr(el, "data-ratio"), 0);
        VideoInfo info = vid.isEmpty() ? null : videos.get(vid);
        if (info != null) {
            block.remoteUrl = info.url;
            block.durationMs = info.durationMs;
        }
        String coverRaw = attr(el, "data-cover");
        if (!coverRaw.isEmpty()) {
            try {
                coverRaw = URLDecoder.decode(coverRaw, "UTF-8");
            } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
                // 保持原值
            }
            String cover = WeChatHtmlParser.normalizeImageUrl(WeChatHtmlParser.decodeEntities(coverRaw));
            if (cover != null) {
                block.coverUrl = cover;
            }
        }
        out.add(block);
    }

    private static void handleAudio(Node el, List<Block> out) {
        String fileId = cleanAttr(attr(el, "voice_encode_fileid", "data-voice_encode_fileid"));
        if (fileId.isEmpty()) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_AUDIO;
        block.remoteUrl = AUDIO_URL_PREFIX + fileId;
        String name = cleanAttr(attr(el, "name"));
        block.title = name.isEmpty() ? "语音" : name;
        block.subtitle = cleanAttr(attr(el, "author"));
        block.durationMs = parseLong(attr(el, "play_length"), 0);
        out.add(block);
    }

    private static void handleVideoSnap(Node el, List<Block> out) {
        String title = cleanAttr(attr(el, "data-nickname"));
        String desc = cleanAttr(attr(el, "data-desc"));
        String intro = cleanAttr(attr(el, "data-intro"));
        if (title.isEmpty() && desc.isEmpty() && intro.isEmpty()) {
            return;
        }
        Block block = new Block();
        block.type = TYPE_LIVE;
        block.title = title;
        block.subtitle = desc;
        block.intro = intro;
        String headimg = attr(el, "data-headimgurl");
        String cover = WeChatHtmlParser.normalizeImageUrl(WeChatHtmlParser.decodeEntities(headimg));
        if (cover == null && headimg.startsWith("https://")) {
            cover = headimg;
        } else if (cover == null && headimg.startsWith("http://")) {
            cover = "https://" + headimg.substring("http://".length());
        }
        block.coverUrl = cover == null ? "" : cover;
        out.add(block);
    }

    private static String serializeChildren(Node el) {
        StringBuilder sb = new StringBuilder();
        for (Node child : el.children) {
            serializeInline(child, sb);
        }
        return sb.toString();
    }

    private static String serializeChildrenWithBreaks(Node el) {
        StringBuilder sb = new StringBuilder();
        for (Node child : el.children) {
            if (child.isText()) {
                serializeInline(child, sb);
                continue;
            }
            if ("br".equals(child.tag)) {
                sb.append("<br>");
                continue;
            }
            if (isBlockTag(child.tag) || containsBlockDescendant(child)) {
                String inner = serializeChildrenWithBreaks(child);
                if (!stripTags(inner).trim().isEmpty()) {
                    if (sb.length() > 0 && !endsWithBreak(sb)) {
                        sb.append("<br>");
                    }
                    sb.append(inner);
                }
            } else {
                serializeInline(child, sb);
            }
        }
        return sb.toString();
    }

    private static boolean endsWithBreak(StringBuilder sb) {
        int len = sb.length();
        return len >= 4 && sb.substring(len - 4).equals("<br>");
    }

    private static void serializeInline(Node node, StringBuilder sb) {
        if (node.isText()) {
            String decoded = WeChatHtmlParser.decodeEntities(node.rawText);
            if (decoded.trim().isEmpty()) {
                return;
            }
            decoded = decoded.replace('\u00A0', ' ');
            decoded = decoded.replaceAll("[ \\t\\r\\n]+", " ");
            sb.append(escapeHtml(decoded));
            return;
        }
        String tag = node.tag;
        if ("br".equals(tag)) {
            sb.append("<br>");
            return;
        }
        if ("img".equals(tag) || "script".equals(tag) || "style".equals(tag)) {
            return;
        }
        StringBuilder inner = new StringBuilder();
        for (Node child : node.children) {
            serializeInline(child, inner);
        }
        if (inner.length() == 0) {
            return;
        }
        if ("b".equals(tag) || "strong".equals(tag)) {
            sb.append("<b>").append(inner).append("</b>");
        } else if ("i".equals(tag) || "em".equals(tag)) {
            sb.append("<i>").append(inner).append("</i>");
        } else if ("u".equals(tag)) {
            sb.append("<u>").append(inner).append("</u>");
        } else if ("s".equals(tag) || "strike".equals(tag) || "del".equals(tag)) {
            sb.append("<s>").append(inner).append("</s>");
        } else if ("code".equals(tag) || "tt".equals(tag)) {
            sb.append("<tt>").append(inner).append("</tt>");
        } else if ("a".equals(tag)) {
            String href = cleanAttr(attr(node, "href"));
            if (href.startsWith("http://") || href.startsWith("https://")) {
                sb.append("<a href=\"").append(escapeAttr(href)).append("\">")
                        .append(inner).append("</a>");
            } else {
                sb.append(inner);
            }
        } else if ("span".equals(tag)) {
            String content = inner.toString();
            Map<String, String> style = parseStyle(attr(node, "style"));
            String color = cssColor(style.get("color"));
            if (color != null) {
                content = "<font color=\"" + color + "\">" + content + "</font>";
            }
            String decoration = style.get("text-decoration");
            if (decoration != null && decoration.contains("underline")) {
                content = "<u>" + content + "</u>";
            }
            if (decoration != null && decoration.contains("line-through")) {
                content = "<s>" + content + "</s>";
            }
            String fontStyle = style.get("font-style");
            if (fontStyle != null && fontStyle.contains("italic")) {
                content = "<i>" + content + "</i>";
            }
            String weight = style.get("font-weight");
            if (weight != null && (weight.contains("bold")
                    || parseDouble(weight.replaceAll("[^0-9]", ""), 0) >= 600)) {
                content = "<b>" + content + "</b>";
            }
            sb.append(content);
        } else {
            sb.append(inner);
        }
    }

    private static String extractFirstColor(Node el) {
        for (Node child : el.children) {
            if (child.isText()) {
                continue;
            }
            Map<String, String> style = parseStyle(attr(child, "style"));
            String color = cssColor(style.get("color"));
            if (color != null) {
                return color;
            }
            String nested = extractFirstColor(child);
            if (!nested.isEmpty()) {
                return nested;
            }
        }
        return "";
    }

    private static Map<String, String> parseStyle(String style) {
        Map<String, String> out = new HashMap<>();
        if (style == null || style.isEmpty()) {
            return out;
        }
        for (String part : style.split(";")) {
            int colon = part.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = part.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = part.substring(colon + 1).trim().toLowerCase(Locale.US);
            if (!name.isEmpty() && !value.isEmpty()) {
                out.put(name, value);
            }
        }
        return out;
    }

    private static String cssColor(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim().toLowerCase(Locale.US);
        if (v.startsWith("#")) {
            String hex = v.substring(1);
            if (hex.length() == 3 && hex.matches("[0-9a-f]{3}")) {
                return "#" + ("" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1)
                        + hex.charAt(1) + hex.charAt(2) + hex.charAt(2)).toUpperCase(Locale.US);
            }
            if ((hex.length() == 6 || hex.length() == 8) && hex.matches("[0-9a-f]+")) {
                return "#" + hex.substring(0, 6).toUpperCase(Locale.US);
            }
            return null;
        }
        Matcher matcher = Pattern.compile("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)")
                .matcher(v);
        if (matcher.find()) {
            int r = Math.min(255, parseInt(matcher.group(1)));
            int g = Math.min(255, parseInt(matcher.group(2)));
            int b = Math.min(255, parseInt(matcher.group(3)));
            return String.format(Locale.US, "#%02X%02X%02X", r, g, b);
        }
        switch (v) {
            case "black":
                return "#000000";
            case "white":
                return "#FFFFFF";
            case "red":
                return "#FF0000";
            case "green":
                return "#008000";
            case "blue":
                return "#0000FF";
            case "gray":
            case "grey":
                return "#808080";
            case "orange":
                return "#FFA500";
            default:
                return null;
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception error) {
            return 0;
        }
    }

    private static double parseDouble(String value, double fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Double.parseDouble(value.trim());
        } catch (Exception error) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (Exception error) {
            return fallback;
        }
    }

    private static String cleanAttr(String value) {
        if (value == null) {
            return "";
        }
        String decoded = WeChatHtmlParser.decodeEntities(value);
        // 兼容 &amp;nbsp; 这类二次转义的实体
        decoded = WeChatHtmlParser.decodeEntities(decoded);
        decoded = decoded.replace('\u00A0', ' ');
        return decoded.replaceAll("\\s+", " ").trim();
    }

    private static String extractCodeText(Node pre) {
        List<Node> codeChildren = new ArrayList<>();
        for (Node child : pre.children) {
            if (!child.isText() && "code".equals(child.tag)) {
                codeChildren.add(child);
            }
        }
        StringBuilder sb = new StringBuilder();
        if (!codeChildren.isEmpty()) {
            for (Node code : codeChildren) {
                appendRawText(code, sb);
                sb.append('\n');
            }
        } else {
            appendRawText(pre, sb);
        }
        String text = sb.toString().replace("\r\n", "\n").replace('\r', '\n');
        text = text.replace('\u00A0', ' ');
        while (text.startsWith("\n")) {
            text = text.substring(1);
        }
        while (text.endsWith("\n") || text.endsWith(" ")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    private static void appendRawText(Node node, StringBuilder sb) {
        if (node.isText()) {
            sb.append(WeChatHtmlParser.decodeEntities(node.rawText));
            return;
        }
        if ("br".equals(node.tag)) {
            sb.append('\n');
            return;
        }
        if ("script".equals(node.tag) || "style".equals(node.tag)) {
            return;
        }
        for (Node child : node.children) {
            appendRawText(child, sb);
        }
    }

    // ---------- 视频地址 ----------

    private static Map<String, VideoInfo> extractVideoMap(String html) {
        Map<String, VideoInfo> map = new HashMap<>();
        int start = html.indexOf("var videoPageInfos");
        if (start < 0) {
            start = html.indexOf("videoPageInfos =");
        }
        if (start < 0) {
            return map;
        }
        int end = html.indexOf("window.__videoPageInfos", start);
        if (end < 0 || end - start > 80000) {
            end = Math.min(html.length(), start + 80000);
        }
        if (end <= start) {
            return map;
        }
        String region = html.substring(start, end);
        Matcher idMatcher = Pattern.compile("video_id\\s*:\\s*'([^']+)'").matcher(region);
        List<int[]> spans = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        while (idMatcher.find()) {
            int[] span = new int[]{idMatcher.start(), idMatcher.end(), 0};
            if (!spans.isEmpty()) {
                spans.get(spans.size() - 1)[2] = idMatcher.start();
            }
            spans.add(span);
            ids.add(idMatcher.group(1));
        }
        if (!spans.isEmpty()) {
            spans.get(spans.size() - 1)[2] = region.length();
        }
        Pattern transPattern = Pattern.compile(
                "duration_ms\\s*:\\s*'(\\d+)'[\\s\\S]{0,200}?"
                        + "filesize\\s*:\\s*'(\\d+)'[\\s\\S]{0,300}?"
                        + "height\\s*:\\s*'(\\d+)'[\\s\\S]{0,200}?"
                        + "url\\s*:\\s*\\(\\s*'([^']+)'\\s*\\)");
        Map<String, VideoInfo> result = new HashMap<>();
        for (int i = 0; i < spans.size(); i++) {
            int[] span = spans.get(i);
            String id = ids.get(i);
            if (result.containsKey(id)) {
                continue;
            }
            String chunk = region.substring(span[1], Math.max(span[1], span[2]));
            Matcher matcher = transPattern.matcher(chunk);
            long bestSize = Long.MAX_VALUE;
            int bestHeight = 0;
            long bestDuration = 0;
            String bestUrl = null;
            while (matcher.find()) {
                long duration = parseLong(matcher.group(1), 0);
                long size = parseLong(matcher.group(2), Long.MAX_VALUE);
                int height = parseInt(matcher.group(3));
                String url = cleanJsUrl(matcher.group(4));
                if (url == null) {
                    continue;
                }
                boolean better;
                if (bestUrl == null) {
                    better = true;
                } else if (height >= 480 && bestHeight < 480) {
                    better = true;
                } else if ((height >= 480) == (bestHeight >= 480)) {
                    better = size < bestSize;
                } else {
                    better = false;
                }
                if (better) {
                    bestUrl = url;
                    bestSize = size;
                    bestHeight = height;
                    bestDuration = duration;
                }
            }
            if (bestUrl != null) {
                result.put(id, new VideoInfo(bestUrl, bestDuration));
            }
        }
        return result;
    }

    private static String cleanJsUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim()
                .replace("\\x26amp;", "&")
                .replace("\\x26", "&")
                .replace("\\/", "/")
                .replace("&amp;", "&");
        if (value.startsWith("http://")) {
            value = "https://" + value.substring("http://".length());
        }
        if (!value.startsWith("https://")) {
            return null;
        }
        return value;
    }

    // ---------- 小工具 ----------

    private static String escapeHtml(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    private static String escapeAttr(String text) {
        return escapeHtml(text).replace("\"", "&quot;");
    }

    /** 把内联 HTML 还原成纯文本（用于全文搜索索引）。 */
    public static String stripTags(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        String text = html.replaceAll("(?i)<br\\s*/?>", " ");
        text = text.replaceAll("<[^>]+>", "");
        text = WeChatHtmlParser.decodeEntities(text);
        text = text.replace('\u00A0', ' ');
        return text.replaceAll("\\s+", " ").trim();
    }
}
