package com.dsh.palettecard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 贴图浏览的聊天记录持久化：把用户发送/从微信分享过来的链接保存在 SharedPreferences 里。
 * 同一链接只保留一条（再次分享会把它移到最新并更新时间）。
 */
public final class WeChatLinkStore {

    public static final class Link {
        public final String url;
        public final long time;

        public Link(String url, long time) {
            this.url = url;
            this.time = time;
        }
    }

    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_LINKS = "wechat_links";
    private static final int MAX_LINKS = 100;

    private WeChatLinkStore() {
    }

    public static List<Link> load(Context context) {
        List<Link> links = new ArrayList<>();
        String raw = prefs(context).getString(KEY_LINKS, null);
        if (raw == null || raw.isEmpty()) {
            return links;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String url = WeChatUrl.normalize(item.optString("url", ""));
                if (url == null) {
                    continue;
                }
                links.add(new Link(url, item.optLong("time", 0L)));
            }
        } catch (Exception ignored) {
            // 损坏的记录文件直接忽略，下次写入时会覆盖
        }
        return links;
    }

    /** 追加一条链接（null 表示不是有效的微信贴图链接，原样返回）；返回更新后的完整列表。 */
    public static List<Link> add(Context context, String rawUrl) {
        List<Link> links = load(context);
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return links;
        }
        for (int i = links.size() - 1; i >= 0; i--) {
            if (links.get(i).url.equals(url)) {
                links.remove(i);
            }
        }
        long time = System.currentTimeMillis();
        if (!links.isEmpty() && time <= links.get(links.size() - 1).time) {
            time = links.get(links.size() - 1).time + 1;
        }
        links.add(new Link(url, time));
        while (links.size() > MAX_LINKS) {
            links.remove(0);
        }
        save(context, links);
        return links;
    }

    public static boolean contains(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return false;
        }
        for (Link link : load(context)) {
            if (link.url.equals(url)) {
                return true;
            }
        }
        return false;
    }

    public static List<Link> remove(Context context, long time) {
        List<Link> links = load(context);
        for (int i = links.size() - 1; i >= 0; i--) {
            if (links.get(i).time == time) {
                links.remove(i);
                break;
            }
        }
        save(context, links);
        return links;
    }

    private static void save(Context context, List<Link> links) {
        JSONArray array = new JSONArray();
        try {
            for (Link link : links) {
                JSONObject item = new JSONObject();
                item.put("url", link.url);
                item.put("time", link.time);
                array.put(item);
            }
        } catch (Exception ignored) {
            // JSONObject 写入基本类型不会抛异常
        }
        prefs(context).edit().putString(KEY_LINKS, array.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
