package com.dsh.palettecard;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 微信贴图链接的识别与规范化（纯 Java，无 Android 依赖）。
 * 支持 https://mp.weixin.qq.com/s/xxxx 与 https://mp.weixin.qq.com/s?__biz=... 两种形式。
 */
public final class WeChatUrl {

    private static final Pattern URL_IN_TEXT = Pattern.compile(
            "https?://mp\\.weixin\\.qq\\.com/s[^\\s\"'<>，。！？、；：）】》」』]*",
            Pattern.CASE_INSENSITIVE);

    private WeChatUrl() {
    }

    /**
     * 从文本（纯链接，或微信分享出来的“标题 + 链接”文本）里提取第一个有效的微信贴图链接；
     * 没有则返回 null。
     */
    public static String extract(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace("\u200b", "")
                .replace("\uFEFF", "")
                .replace("&amp;", "&");
        Matcher matcher = URL_IN_TEXT.matcher(cleaned);
        while (matcher.find()) {
            String candidate = normalize(matcher.group());
            if (candidate != null) {
                return candidate;
            }
        }
        // 用户可能粘贴了 http://mp.weixin.qq.com/s?... 且带有省略号等，再兜底按行找
        for (String token : cleaned.split("\\s+")) {
            String candidate = normalize(token);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    /** 校验并规范化：去掉首尾空白与尾部标点，http 统一升级为 https。返回 null 表示不是有效的微信贴图链接。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        // 去掉末尾的标点（分享文本里常见的“。”、右括号、逗号等）
        int end = value.length();
        while (end > 0 && isTrailingPunct(value.charAt(end - 1))) {
            end--;
        }
        value = value.substring(0, end);
        if (value.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            String path = uri.getPath();
            if (scheme == null || host == null || path == null) {
                return null;
            }
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                return null;
            }
            if (!"mp.weixin.qq.com".equalsIgnoreCase(host)) {
                return null;
            }
            if (!path.startsWith("/s")) {
                return null;
            }
            String normalizedPath = path.toLowerCase(Locale.US);
            if (!(normalizedPath.equals("/s") || normalizedPath.startsWith("/s/"))) {
                return null;
            }
            if ("http".equalsIgnoreCase(scheme)) {
                value = "https" + value.substring(4);
            }
            // 去掉 hash 片段（微信有时会在链接末尾带 #rd 等标记）
            int hash = value.indexOf('#');
            if (hash > 0) {
                value = value.substring(0, hash);
            }
            return isValid(value) ? value : null;
        } catch (Exception error) {
            return null;
        }
    }

    public static boolean isValid(String url) {
        if (url == null) {
            return false;
        }
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            String path = uri.getPath();
            return scheme != null && host != null && path != null
                    && ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && "mp.weixin.qq.com".equalsIgnoreCase(host)
                    && (path.equals("/s") || path.startsWith("/s/"));
        } catch (Exception error) {
            return false;
        }
    }

    /** 链接对应的缓存目录名：规范化链接的 SHA-256（十六进制）。 */
    public static String cacheKey(String url) {
        String normalized = normalize(url);
        if (normalized == null) {
            normalized = url == null ? "" : url;
        }
        return sha256Hex(normalized);
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                builder.append(Character.forDigit((value >> 4) & 0xF, 16));
                builder.append(Character.forDigit(value & 0xF, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    private static boolean isTrailingPunct(char ch) {
        switch (ch) {
            case '.':
            case ',':
            case ';':
            case ':':
            case '!':
            case '?':
            case ')':
            case ']':
            case '}':
            case '>':
            case '"':
            case '\'':
            case '，':
            case '。':
            case '！':
            case '？':
            case '、':
            case '；':
            case '：':
            case '）':
            case '】':
            case '》':
            case '」':
            case '』':
                return true;
            default:
                return false;
        }
    }
}
