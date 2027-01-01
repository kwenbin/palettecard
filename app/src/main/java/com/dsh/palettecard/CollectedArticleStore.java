package com.dsh.palettecard;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 文章收藏的聊天记录持久化：保存收藏的公众号文章链接、标题、账号与时间。
 * 同一链接只保留一条（再次收藏会更新标题/账号并保留原有时间）。
 */
public final class CollectedArticleStore {

    public static final class Entry {
        public final String url;
        public final String title;
        public final String account;
        public final long time;

        public Entry(String url, String title, String account, long time) {
            this.url = url;
            this.title = title == null ? "" : title;
            this.account = account == null ? "" : account;
            this.time = time;
        }
    }

    private static final String PREFS_NAME = "palette_card";
    private static final String KEY_ARTICLES = "collected_articles";
    private static final int MAX_ARTICLES = 100;

    private CollectedArticleStore() {
    }

    public static List<Entry> load(Context context) {
        List<Entry> list = new ArrayList<>();
        String raw = prefs(context).getString(KEY_ARTICLES, null);
        if (raw == null || raw.isEmpty()) {
            return list;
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
                list.add(new Entry(url, item.optString("title", ""),
                        item.optString("account", ""), item.optLong("time", 0L)));
            }
        } catch (Exception ignored) {
            // 损坏的记录直接忽略，下次写入时覆盖
        }
        return list;
    }

    public static Entry find(Context context, String rawUrl) {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return null;
        }
        for (Entry entry : load(context)) {
            if (entry.url.equals(url)) {
                return entry;
            }
        }
        return null;
    }

    public static boolean contains(Context context, String rawUrl) {
        return find(context, rawUrl) != null;
    }

    /** 新增或更新一条文章记录（保留原时间，标题/账号为空时沿用旧值）；返回更新后的完整列表。 */
    public static List<Entry> addOrUpdate(Context context, String rawUrl, String title,
            String account) {
        List<Entry> list = load(context);
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            return list;
        }
        String cleanTitle = title == null ? "" : title.trim();
        String cleanAccount = account == null ? "" : account.trim();
        Entry existing = null;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) {
                existing = list.remove(i);
                break;
            }
        }
        long time;
        if (existing != null) {
            time = existing.time;
            if (cleanTitle.isEmpty()) {
                cleanTitle = existing.title;
            }
            if (cleanAccount.isEmpty()) {
                cleanAccount = existing.account;
            }
        } else {
            time = System.currentTimeMillis();
            if (!list.isEmpty() && time <= list.get(list.size() - 1).time) {
                time = list.get(list.size() - 1).time + 1;
            }
        }
        list.add(new Entry(url, cleanTitle, cleanAccount, time));
        while (list.size() > MAX_ARTICLES) {
            Entry dropped = list.remove(0);
            WeChatArticleLoader.deleteCache(context, dropped.url);
        }
        save(context, list);
        return list;
    }

    public static List<Entry> remove(Context context, long time) {
        List<Entry> list = load(context);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).time == time) {
                list.remove(i);
                break;
            }
        }
        save(context, list);
        return list;
    }

    private static void save(Context context, List<Entry> list) {
        JSONArray array = new JSONArray();
        try {
            for (Entry entry : list) {
                JSONObject item = new JSONObject();
                item.put("url", entry.url);
                item.put("title", entry.title);
                item.put("account", entry.account);
                item.put("time", entry.time);
                array.put(item);
            }
        } catch (Exception ignored) {
            // JSONObject 写入基本类型不会抛异常
        }
        prefs(context).edit().putString(KEY_ARTICLES, array.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
