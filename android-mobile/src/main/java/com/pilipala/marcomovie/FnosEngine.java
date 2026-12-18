package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native feiniu (fnOS / 飞牛影视) source for Marco Movie.
 *
 * <p>Adapts the fnOS API to the CMS-shaped JSON used by the host. Posters and
 * episode thumbnails always come from the fnOS item/series records.</p>
 */
final class FnosEngine implements SourceEngine {
    static final String PREFIX = "fnos://account/";
    private final FnosClient client;

    FnosEngine(MainActivity activity, Cms.Site site) throws Exception {
        client = new FnosClient(activity);
        if (!client.session().optBoolean("loggedIn", false)) {
            throw new java.io.IOException("请先连接飞牛影视账号");
        }
    }

    @Override
    public String home() throws Exception {
        JSONObject data = client.home();
        if (!data.optBoolean("ok", false)) {
            throw new java.io.IOException(data.optString("message", "读取飞牛首页失败"));
        }
        JSONObject out = new JSONObject();
        JSONArray classes = new JSONArray();
        JSONArray list = new JSONArray();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        JSONArray libraries = data.optJSONArray("libraries");
        if (libraries != null) {
            for (int i = 0; i < libraries.length(); i++) {
                JSONObject lib = libraries.optJSONObject(i);
                if (lib == null) continue;
                String guid = lib.optString("guid", "");
                if (guid.isEmpty()) continue;
                classes.put(new JSONObject()
                        .put("type_id", guid)
                        .put("type_name", lib.optString("title", "媒体库")));
            }
        }
        JSONArray rows = data.optJSONArray("rows");
        if (rows != null) {
            for (int r = 0; r < rows.length(); r++) {
                JSONObject row = rows.optJSONObject(r);
                if (row == null) continue;
                JSONArray items = row.optJSONArray("items");
                if (items == null) continue;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    String id = item == null ? "" : item.optString("id", "");
                    if (item == null || id.isEmpty() || !seen.add(id)) continue;
                    list.put(videoJson(item));
                }
            }
        }
        JSONArray continueWatching = data.optJSONArray("continueWatching");
        if (list.length() == 0 && continueWatching != null) {
            for (int i = 0; i < continueWatching.length(); i++) {
                JSONObject item = continueWatching.optJSONObject(i);
                String id = item == null ? "" : item.optString("id", "");
                if (item == null || id.isEmpty() || !seen.add(id)) continue;
                list.put(videoJson(item));
            }
        }
        out.put("class", classes);
        out.put("list", list);
        return out.toString();
    }

    @Override
    public String category(String categoryId, int page) throws Exception {
        JSONObject data = client.library(categoryId, Math.max(1, page), 40);
        if (!data.optBoolean("ok", false)) {
            throw new java.io.IOException(data.optString("message", "读取飞牛媒体库失败"));
        }
        JSONArray list = new JSONArray();
        JSONArray items = data.optJSONArray("items");
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) list.put(videoJson(item));
            }
        }
        return new JSONObject()
                .put("list", list)
                .put("page", Math.max(1, page))
                .put("pagecount", data.optBoolean("hasMore", false) ? 9999 : Math.max(1, page))
                .toString();
    }

    @Override
    public String detail(String videoId) throws Exception {
        JSONObject data = client.detail(videoId);
        if (!data.optBoolean("ok", false)) {
            throw new java.io.IOException(data.optString("message", "读取飞牛详情失败"));
        }
        JSONObject item = data.optJSONObject("item");
        if (item == null) throw new java.io.IOException("飞牛详情为空");
        JSONObject video = videoJson(item);
        video.put("vod_id", videoId);
        video.put("vod_content", item.optString("overview", ""));

        JSONArray episodes = new JSONArray();
        JSONArray playNames = new JSONArray();
        JSONArray flat = data.optJSONArray("episodes");
        if (flat != null) {
            for (int i = 0; i < flat.length(); i++) {
                JSONObject ep = flat.optJSONObject(i);
                if (ep == null) continue;
                String id = ep.optString("id", "");
                if (id.isEmpty()) continue;
                String name = ep.optString("title", "第 " + (i + 1) + " 集");
                episodes.put(name + "$" + id);
                playNames.put(name);
            }
        }
        if (episodes.length() == 0) {
            episodes.put("正片$" + videoId);
            playNames.put("正片");
        }
        video.put("vod_play_from", "飞牛影视");
        video.put("vod_play_url", join(episodes, "#"));
        video.put("vod_remarks", item.optString("kind", "").isEmpty()
                ? "飞牛影视" : item.optString("kind", ""));
        return new JSONObject().put("list", new JSONArray().put(video)).toString();
    }

    @Override
    public String search(String keyword, int page) throws Exception {
        JSONObject data = client.search(keyword);
        if (!data.optBoolean("ok", false)) {
            throw new java.io.IOException(data.optString("message", "飞牛搜索失败"));
        }
        JSONArray list = new JSONArray();
        JSONArray items = data.optJSONArray("items");
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) list.put(videoJson(item));
            }
        }
        return new JSONObject().put("list", list).toString();
    }

    @Override
    public String player(String flag, String id) throws Exception {
        JSONObject data = client.playback(id);
        if (!data.optBoolean("ok", false)) {
            throw new java.io.IOException(data.optString("message", "飞牛播放地址解析失败"));
        }
        JSONObject out = new JSONObject();
        out.put("parse", 0);
        out.put("url", data.optString("url", ""));
        out.put("title", data.optString("title", ""));
        JSONObject headers = data.optJSONObject("headers");
        if (headers != null) out.put("headers", headers);
        return out.toString();
    }

    @Override
    public boolean requiresExternalRuntime() {
        return false;
    }

    private static JSONObject videoJson(JSONObject item) throws Exception {
        JSONObject v = new JSONObject();
        v.put("vod_id", item.optString("id", ""));
        v.put("vod_name", item.optString("title", "未命名"));
        v.put("vod_pic", item.optString("poster", ""));
        v.put("vod_year", item.optInt("year", 0) > 0
                ? String.valueOf(item.optInt("year", 0)) : "");
        v.put("type_name", HomeLabels.kind(item.optString("kind", "")));
        v.put("vod_remarks", item.optInt("episode", 0) > 0
                ? "第 " + item.optInt("episode") + " 集" : "");
        v.put("vod_douban_score", item.optDouble("rating", 0) > 0
                ? String.format(java.util.Locale.US, "%.1f", item.optDouble("rating", 0)) : "");
        v.put("vod_content", item.optString("overview", ""));
        return v;
    }

    private static String join(JSONArray values, String delimiter) throws Exception {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < values.length(); i++) {
            if (i > 0) builder.append(delimiter);
            builder.append(values.optString(i, ""));
        }
        return builder.toString();
    }

    /** Small label helper kept local to avoid coupling to the TV client. */
    private static final class HomeLabels {
        static String kind(String raw) {
            switch (raw == null ? "" : raw) {
                case "movie": return "电影";
                case "series": return "电视剧";
                case "anime": return "动漫";
                case "variety": return "综艺";
                case "documentary": return "纪录片";
                default: return "影视";
            }
        }
    }
}
