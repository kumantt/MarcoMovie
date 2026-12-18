package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Minimal Android port of the fnOS trim.media client.
 * The endpoint/signing constants mirror electron/authx.ts and electron/fnos.ts.
 */
public final class FnosClient {
    private static final String TRIM_SECRET = "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh";
    private static final String TRIM_API_KEY = "16CCEB3D-AB42-077D-36A1-F355324E4237";
    private static final String TRIM_CLIENT_VERSION = "1.12.2";
    private static final String TRIM_WEB_CLIENT_VERSION = "631";
    private static final String USER_AGENT = "MarcoMovieFNOS/0.1 (Android)";
    private static final String PREFS = "marco_fnos";
    private static final String KEY_SERVER = "server";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_ALLOW_SELF_SIGNED = "allow_self_signed";

    private final SharedPreferences prefs;

    public FnosClient(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        installCookieHandler();
    }

    private static void installCookieHandler() {
        try {
            if (CookieHandler.getDefault() == null) {
                CookieHandler.setDefault(new CookieManager());
            }
        } catch (Exception ignored) {
        }
    }

    public JSONObject session() {
        JSONObject out = new JSONObject();
        try {
            out.put("loggedIn", !prefs.getString(KEY_TOKEN, "").isEmpty());
            out.put("serverUrl", prefs.getString(KEY_SERVER, ""));
            out.put("username", prefs.getString(KEY_USERNAME, ""));
            out.put("allowSelfSigned", prefs.getBoolean(KEY_ALLOW_SELF_SIGNED, true));
        } catch (JSONException ignored) {
        }
        return out;
    }

    public void logout() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_USERNAME).apply();
        try {
            CookieManager manager = (CookieManager) CookieHandler.getDefault();
            if (manager != null) manager.getCookieStore().removeAll();
        } catch (Exception ignored) {
        }
    }

    public JSONObject login(String serverInput, String username, String password, boolean allowSelfSigned) {
        JSONObject out = new JSONObject();
        try {
            if (serverInput == null || serverInput.trim().isEmpty()) {
                return fail(out, "请填写服务器地址");
            }
            if (username == null || username.trim().isEmpty() || password == null || password.isEmpty()) {
                return fail(out, "请填写账号和密码");
            }
            ResolveResult resolved = resolveServer(serverInput, allowSelfSigned);
            if (resolved.base == null) {
                return fail(out, resolved.error);
            }

            String passwordHash = sha256(password);
            String[][] variants = new String[][]{
                    {"/v/api/v2/user/loginByPassword", "web"},
                    {"/v/api/v1/user/loginByPassword", "web"},
                    {"/v/api/v1/user/loginByPassword", "web"},
            };
            String lastMessage = "登录失败";
            String token = "";
            String base = resolved.base;
            for (int i = 0; i < variants.length; i++) {
                JSONObject body = new JSONObject();
                body.put(i == 2 ? "account" : "username", username);
                body.put("password", passwordHash);
                body.put("app_name", "trimemedia-web");
                HttpResult res = requestJson("POST", base + variants[i][0], body, null,
                        webHeaders(), allowSelfSigned, false);
                JSONObject json = parseObject(res.text);
                int code = json != null && json.has("code") ? json.optInt("code", 0) : Integer.MIN_VALUE;
                if (res.status >= 200 && res.status < 300 && (code == 0 || code == Integer.MIN_VALUE)) {
                    token = extractToken(json == null ? null : (json.has("data") ? json.optJSONObject("data") : json));
                    if (token.isEmpty() && json != null && json.has("data")) {
                        token = extractToken(json.optJSONObject("data"));
                    }
                    if (!token.isEmpty()) break;
                    lastMessage = "登录接口返回成功，但未取得令牌";
                    continue;
                }
                lastMessage = loginError(res.status, code, json, res.text);
                if (code == -15 || lastMessage.contains("用户名或密码错误")) break;
            }
            if (token.isEmpty()) {
                return fail(out, lastMessage);
            }
            prefs.edit()
                    .putString(KEY_SERVER, base)
                    .putString(KEY_USERNAME, username)
                    .putString(KEY_TOKEN, token)
                    .putBoolean(KEY_ALLOW_SELF_SIGNED, allowSelfSigned)
                    .apply();
            out.put("ok", true);
            out.put("message", "登录成功");
            out.put("baseUrl", base);
            out.put("username", username);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "登录失败" : error.getMessage());
        }
    }

    public JSONObject testConnection(String serverInput, boolean allowSelfSigned) {
        JSONObject out = new JSONObject();
        try {
            ResolveResult resolved = resolveServer(serverInput, allowSelfSigned);
            if (resolved.base == null) return fail(out, resolved.error);
            prefs.edit().putString(KEY_SERVER, resolved.base)
                    .putBoolean(KEY_ALLOW_SELF_SIGNED, allowSelfSigned).apply();
            out.put("ok", true);
            out.put("reachable", true);
            out.put("requiresAuth", resolved.requiresAuth);
            out.put("baseUrl", resolved.base);
            out.put("message", resolved.requiresAuth ? "服务器可达，需要登录" : "连接成功");
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "无法连接" : error.getMessage());
        }
    }





    public ImageData fetchImage(String raw) {
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (raw == null || raw.trim().isEmpty() || base.isEmpty()) return null;
        try {
            String path = raw.trim();
            String url;
            if (path.matches("(?i)^https?://.*")) {
                url = path;
            } else if (path.contains("/v/api/v1/sys/img/")) {
                url = base + path;
            } else {
                String normalized = path.startsWith("/") ? path : "/" + path;
                url = base + "/v/api/v1/sys/img" + normalized + (normalized.contains("?") ? "&" : "?") + "w=520";
            }
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            trustAll(connection);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Referer", base + "/");
            if (!token.isEmpty()) connection.setRequestProperty("Authorization", token);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) return null;
            String mime = connection.getContentType();
            InputStream input = connection.getInputStream();
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = input.read(chunk)) > 0) buffer.write(chunk, 0, read);
            input.close();
            connection.disconnect();
            if (mime == null || mime.isEmpty()) mime = "image/jpeg";
            return new ImageData(buffer.toByteArray(), mime);
        } catch (Exception error) {
            return null;
        }
    }

    public static final class ImageData {
        public final byte[] bytes;
        public final String mime;

        ImageData(byte[] bytes, String mime) {
            this.bytes = bytes;
            this.mime = mime;
        }
    }







    /** Native favorites list. */
    public JSONObject favorites() {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        try {
            JSONObject body = new JSONObject();
            body.put("page", 1);
            body.put("page_size", 60);
            JSONObject root = authorized("POST", "/v/api/v1/favorite/list", body, token, base);
            JSONArray items = mapListing(dataArray(root), 60);
            out.put("ok", true);
            out.put("items", items);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取收藏失败" : error.getMessage());
        }
    }

    /** Native play history list. */
    public JSONObject history() {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        try {
            JSONObject root = authorized("GET", "/v/api/v1/play/list", null, token, base);
            JSONArray items = mapListing(dataArray(root), 60);
            out.put("ok", true);
            out.put("items", items);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取播放记录失败" : error.getMessage());
        }
    }

    /** External subtitle tracks registered for an item. */
    public JSONObject subtitles(String itemGuid) {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty() || itemGuid == null || itemGuid.isEmpty()) return fail(out, "缺少字幕参数");
        try {
            JSONObject raw = authorized("GET", "/v/api/v1/stream/list/" + java.net.URLEncoder.encode(itemGuid, "UTF-8"), null, token, base);
            JSONArray streams = raw.optJSONArray("subtitle_streams");
            JSONArray tracks = new JSONArray();
            if (streams != null) {
                for (int i = 0; i < streams.length(); i++) {
                    JSONObject stream = streams.optJSONObject(i);
                    if (stream == null) continue;
                    if (!stream.optBoolean("is_external", false) && !stream.optBoolean("extra_file", false)) continue;
                    String guid = stream.optString("guid", "");
                    if (guid.isEmpty()) continue;
                    JSONObject track = new JSONObject();
                    track.put("guid", guid);
                    track.put("title", stream.optString("title", stream.optString("language", "外挂字幕")));
                    track.put("format", stream.optString("format", "").toLowerCase(Locale.ROOT));
                    tracks.put(track);
                }
            }
            out.put("ok", true);
            out.put("items", tracks);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取字幕失败" : error.getMessage());
        }
    }

    /** Raw text for an external SRT/ASS/VTT subtitle. */
    public String subtitleText(String subtitleGuid) {
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty() || subtitleGuid == null || subtitleGuid.isEmpty()) return "";
        try {
            String encoded = java.net.URLEncoder.encode(subtitleGuid, "UTF-8");
            HttpResult result = requestJson("GET", base + "/v/api/v1/subtitle/dl/" + encoded, null,
                    token, null, true, false);
            if (result.status >= 200 && result.status < 300) return result.text;
            return "";
        } catch (Exception error) {
            return "";
        }
    }

    /** Best-effort playback progress update, matching fnOS native player fields. */
    public void saveProgress(String itemGuid, int positionSeconds) {
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty() || itemGuid == null || itemGuid.isEmpty()) return;
        try {
            JSONObject body = new JSONObject();
            body.put("item_guid", itemGuid);
            body.put("media_guid", "");
            body.put("video_guid", "");
            body.put("audio_guid", "");
            body.put("subtitle_guid", "");
            body.put("resolution", "");
            body.put("bitrate", 0);
            body.put("ts", Math.max(0, positionSeconds));
            body.put("duration", 0);
            authorized("POST", "/v/api/v1/play/record", body, token, base);
        } catch (Exception ignored) {
            // Progress reporting is best-effort.
        }
    }

    /** Fetch an external TVBox subscription URL (no fnOS token attached). */
    public JSONObject fetchExternal(String url) {
        JSONObject out = new JSONObject();
        if (url == null || !url.matches("(?i)^https?://.*")) return fail(out, "订阅地址必须是 http/https");
        HttpURLConnection connection = null;
        try {
            String safeUrl = asciiExternalUrl(url);
            connection = (HttpURLConnection) new URL(safeUrl).openConnection();
            trustAll(connection);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "application/json,text/plain,*/*");
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] bytes = readBytes(input);
            if (status < 200 || status >= 300) return fail(out, "订阅请求失败（HTTP " + status + "）");
            String text = decodeConfigResponse(bytes);
            out.put("ok", true);
            out.put("text", text);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "订阅请求失败" : error.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Converts a Chinese host name (e.g. 饭太硬.cc) to its Punycode form. */
    static String asciiExternalUrl(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        int schemeEnd = value.indexOf("://");
        if (schemeEnd <= 0) return value;
        String scheme = value.substring(0, schemeEnd + 3);
        String rest = value.substring(schemeEnd + 3);
        int slash = rest.indexOf('/');
        int query = rest.indexOf('?');
        int fragment = rest.indexOf('#');
        int cutoff = rest.length();
        if (slash >= 0) cutoff = Math.min(cutoff, slash);
        if (query >= 0) cutoff = Math.min(cutoff, query);
        if (fragment >= 0) cutoff = Math.min(cutoff, fragment);
        String authority = rest.substring(0, cutoff);
        String suffix = rest.substring(cutoff);
        String userInfo = "";
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            userInfo = authority.substring(0, at + 1);
            authority = authority.substring(at + 1);
        }
        String port = "";
        int colon = authority.lastIndexOf(':');
        if (colon > 0 && authority.indexOf(']') < 0) {
            port = authority.substring(colon);
            authority = authority.substring(0, colon);
        }
        try {
            String ascii = java.net.IDN.toASCII(authority);
            return scheme + userInfo + ascii + port + suffix;
        } catch (Exception ignored) {
            return value;
        }
    }

    private static byte[] readBytes(InputStream input) throws java.io.IOException {        if (input == null) return new byte[0];
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    /**
     * TVBox image configuration: a small JPEG/PNG followed by a prefix and a
     * base64 JSON payload. Plain JSON with {@code //} comments is accepted too.
     */
    private static String decodeConfigResponse(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        if (bytes.length > 4 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            int end = -1;
            for (int i = bytes.length - 2; i >= 0; i--) {
                if ((bytes[i] & 0xFF) == 0xFF && (bytes[i + 1] & 0xFF) == 0xD9) {
                    end = i + 2;
                    break;
                }
            }
            if (end > 0 && end < bytes.length) {
                String decoded = decodeAppendedBase64(new String(bytes, end, bytes.length - end,
                        java.nio.charset.StandardCharsets.US_ASCII));
                if (!decoded.isEmpty()) return stripJsonComments(decoded);
            }
        }
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return stripJsonComments(text.trim());
    }

    private static String decodeAppendedBase64(String tail) {
        if (tail == null) return "";
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("[A-Za-z0-9+/]{200,}={0,2}").matcher(tail);
        StringBuilder joined = new StringBuilder();
        while (matcher.find()) joined.append(matcher.group());
        if (joined.length() == 0) return "";
        try {
            byte[] decoded = android.util.Base64.decode(joined.toString(),
                    android.util.Base64.DEFAULT);
            return new String(decoded, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception error) {
            return "";
        }
    }

    /** Removes // and block comments outside strings, then trailing commas. */
    static String stripJsonComments(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder out = new StringBuilder(input.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < input.length() && input.charAt(i + 1) == '/') {
                while (i < input.length() && input.charAt(i) != '\n') i++;
                if (i < input.length()) out.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < input.length() && input.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < input.length()
                        && !(input.charAt(i) == '*' && input.charAt(i + 1) == '/')) i++;
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString().replaceAll(",(\\s*[}\\]])", "$1");
    }

    /**
     * Imports a TVBox configuration. Supports both a normal config
     * ({@code {"sites":[...]}}) and the common multi-repository format
     * ({@code {"urls":["https://...","https://..."]}}), recursively collecting
     * all {@code sites} arrays.
     */
    public JSONObject importTvboxConfig(String url) {
        JSONObject out = new JSONObject();
        JSONArray merged = new JSONArray();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        JSONObject first = fetchExternal(url);
        if (!first.optBoolean("ok", false)) return first;
        String spider = "";
        try {
            Object root = new org.json.JSONTokener(first.optString("text", "{}")).nextValue();
            if (root instanceof JSONObject) {
                spider = ((JSONObject) root).optString("spider", "");
            }
        } catch (Exception ignored) {
        }
        collectTvboxSites(first.optString("text", ""), merged, seen, 0, 30);
        if (merged.length() == 0) {
            return fail(out, "配置中没有找到 sites 片源；请确认是 TVBox JSON 或含 urls 的多仓地址");
        }
        try {
            out.put("ok", true);
            out.put("sites", merged);
            out.put("spider", spider);
            out.put("count", merged.length());
            out.put("message", "已导入 " + merged.length() + " 个片源");
            return out;
        } catch (Exception error) {
            return fail(out, "配置保存失败");
        }
    }

    /** Downloads an arbitrary external binary (TVBox spider JAR) to target. */
    public JSONObject downloadExternal(String url, File target) {
        JSONObject out = new JSONObject();
        if (url == null || !url.matches("(?i)^https?://.*")) return fail(out, "内核地址必须是 http/https");
        if (target == null) return fail(out, "保存路径无效");
        HttpURLConnection connection = null;
        try {
            String safeUrl = asciiExternalUrl(url);
            connection = (HttpURLConnection) new URL(safeUrl).openConnection();
            trustAll(connection);
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "*/*");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                return fail(out, "内核下载失败（HTTP " + status + "）");
            }
            InputStream input = connection.getInputStream();
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream output = new FileOutputStream(target);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) > 0) output.write(buffer, 0, read);
            output.close();
            input.close();
            out.put("ok", true);
            out.put("path", target.getAbsolutePath());
            out.put("bytes", target.length());
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "内核下载失败" : error.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void collectTvboxSites(String text, JSONArray merged,
                                   java.util.HashSet<String> seen, int depth, int maxUrls) {
        if (depth > 3 || merged.length() >= 300) return;
        String raw = text == null ? "" : text.trim();
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        try {
            Object root = new org.json.JSONTokener(raw).nextValue();
            JSONObject config = root instanceof JSONObject ? (JSONObject) root : null;
            JSONArray rootArray = root instanceof JSONArray ? (JSONArray) root : null;
            JSONArray sites = config == null ? null : config.optJSONArray("sites");
            if (sites == null && config != null && config.optJSONObject("data") != null) {
                sites = config.optJSONObject("data").optJSONArray("sites");
            }
            if (sites == null && rootArray != null) sites = rootArray;
            if (sites != null) {
                for (int i = 0; i < sites.length() && merged.length() < 300; i++) {
                    JSONObject site = sites.optJSONObject(i);
                    if (site == null) continue;
                    String api = site.optString("api", "");
                    String key = site.optString("name", "") + "|" + api;
                    if (api.isEmpty() || seen.contains(key)) continue;
                    seen.add(key);
                    merged.put(site);
                }
            }
            JSONArray urls = config == null ? null : config.optJSONArray("urls");
            if (urls != null) {
                int fetched = 0;
                for (int i = 0; i < urls.length() && fetched < maxUrls; i++) {
                    String child = urls.optString(i, "");
                    if (child.isEmpty()) {
                        JSONObject childObj = urls.optJSONObject(i);
                        if (childObj != null) child = childObj.optString("url", "");
                    }
                    if (!child.matches("(?i)^https?://.*")) continue;
                    fetched++;
                    JSONObject response = fetchExternal(child);
                    if (response.optBoolean("ok", false)) {
                        collectTvboxSites(response.optString("text", ""), merged, seen,
                                depth + 1, maxUrls);
                    }
                }
            }
        } catch (Exception ignored) {
            // Invalid child config is skipped; another repo may still be valid.
        }
    }

    /** Resolve the actual playback URL and the auth headers needed by MediaPlayer. */
    public JSONObject playback(String itemGuid) {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        if (itemGuid == null || itemGuid.trim().isEmpty()) return fail(out, "缺少条目编号");
        try {
            JSONObject info = new JSONObject();
            try {
                info = authorized("POST", "/v/api/v1/play/info", new JSONObject().put("item_guid", itemGuid), token, base);
            } catch (Exception ignored) {
            }
            String mediaGuid = info.optString("media_guid", info.optString("mediaGuid", itemGuid));
            String videoGuid = info.optString("video_guid", info.optString("videoGuid", ""));
            JSONObject playData = new JSONObject();
            try {
                JSONObject body = new JSONObject();
                body.put("media_guid", mediaGuid);
                body.put("video_guid", videoGuid);
                body.put("audio_guid", "");
                body.put("subtitle_guid", "");
                body.put("bitrate", 0);
                playData = authorized("POST", "/v/api/v1/play/play", body, token, base);
            } catch (Exception ignored) {
            }
            String link = playData.optString("play_link", playData.optString("playLink", playData.optString("url", "")));
            String absolute;
            if (!link.isEmpty()) {
                absolute = link.matches("(?i)^https?://.*") ? link
                        : new URL(new URL(base + "/"), link).toString();
            } else {
                absolute = base + "/v/api/v1/media/range/" + java.net.URLEncoder.encode(mediaGuid, "UTF-8");
            }
            JSONObject headers = new JSONObject();
            headers.put("User-Agent", USER_AGENT);
            boolean sameHost = absolute.startsWith(base);
            if (sameHost) {
                headers.put("Authorization", token);
                headers.put("Referer", base + "/");
                Uri uri = Uri.parse(absolute);
                String path = uri.getPath() == null ? "/" : uri.getPath();
                String query = uri.getQuery() == null ? "" : uri.getQuery();
                headers.put("authx", makeAuthx("GET", path, query, null));
            }
            out.put("ok", true);
            out.put("url", absolute);
            out.put("headers", headers);
            out.put("title", info.optString("title", ""));
            out.put("startTime", normalizeDuration(info.optDouble("ts", 0)));
            out.put("mediaGuid", mediaGuid);
            JSONArray tracks = new JSONArray();
            try {
                JSONObject subtitleResult = subtitles(itemGuid);
                if (subtitleResult.optBoolean("ok", false) && subtitleResult.optJSONArray("items") != null) {
                    tracks = subtitleResult.optJSONArray("items");
                }
            } catch (Exception ignored) {
            }
            out.put("subtitles", tracks);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "无法获取播放地址" : error.getMessage());
        }
    }

    private final java.util.Map<String, String> posterCache = new java.util.HashMap<>();

    /** Detail + episode list for a tapped item. */
    public JSONObject detail(String id) {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        if (id == null || id.trim().isEmpty()) return fail(out, "缺少条目编号");
        try {
            String encoded = java.net.URLEncoder.encode(id.trim(), "UTF-8");
            JSONObject raw = authorized("GET", "/v/api/v1/item/" + encoded, null, token, base);
            JSONObject payload = raw.optJSONObject("item") != null ? raw.optJSONObject("item") : raw;
            JSONArray single = new JSONArray();
            single.put(payload);
            JSONArray mapped = mapListing(single, 1);
            JSONObject item = mapped.length() > 0 ? mapped.optJSONObject(0) : new JSONObject();
            out.put("ok", true);
            out.put("item", item);
            String seriesPoster = posterField(payload);
            if (seriesPoster.isEmpty()) {
                String payloadGuid = payload.optString("guid", payload.optString("id", ""));
                seriesPoster = itemPoster(payloadGuid);
            }
            JSONArray seasons = loadSeasons(payload, token, base, seriesPoster);
            JSONArray episodes = new JSONArray();
            for (int i = 0; i < seasons.length(); i++) {
                JSONObject season = seasons.optJSONObject(i);
                JSONArray seasonEpisodes = season == null ? null : season.optJSONArray("episodes");
                if (seasonEpisodes == null) continue;
                for (int j = 0; j < seasonEpisodes.length(); j++) episodes.put(seasonEpisodes.optJSONObject(j));
            }
            out.put("seasons", seasons);
            out.put("episodes", episodes);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取详情失败" : error.getMessage());
        }
    }

    private JSONArray loadSeasons(JSONObject payload, String token, String base,
                                  String seriesPoster) {
        JSONArray result = new JSONArray();
        try {
            String type = payload.optString("type", "").toLowerCase(Locale.ROOT);
            String seriesGuid = "";
            String seasonGuid = "";
            if (type.equals("episode")) {
                seasonGuid = payload.optString("parent_guid", "");
                if (!seasonGuid.isEmpty()) {
                    JSONObject season = authorized("GET", "/v/api/v1/item/" + java.net.URLEncoder.encode(seasonGuid, "UTF-8"), null, token, base);
                    seriesGuid = season.optString("parent_guid", "");
                }
            } else if (type.equals("season")) {
                seasonGuid = payload.optString("guid", payload.optString("id", ""));
                seriesGuid = payload.optString("parent_guid", "");
            } else if (payload.optInt("number_of_seasons", 0) > 0) {
                seriesGuid = payload.optString("guid", payload.optString("id", ""));
            }
            if (seriesGuid.isEmpty()) return result;
            JSONObject seasonsRoot = authorized("GET", "/v/api/v1/season/list/" + java.net.URLEncoder.encode(seriesGuid, "UTF-8"), null, token, base);
            JSONArray seasons = dataArray(seasonsRoot);
            if (seasons.length() == 0) seasons = dataArray(seasonsRoot.optJSONObject("data"));
            for (int i = 0; i < seasons.length() && i < 12; i++) {
                JSONObject season = seasons.optJSONObject(i);
                if (season == null) continue;
                String sg = season.optString("guid", season.optString("season_guid", season.optString("id", "")));
                if (sg.isEmpty()) continue;
                JSONObject seasonOut = new JSONObject();
                seasonOut.put("guid", sg);
                seasonOut.put("number", season.optInt("season_number", season.optInt("number", i + 1)));
                seasonOut.put("title", season.optString("title", season.optString("name", "第 " + (i + 1) + " 季")));
                JSONArray episodesOut = new JSONArray();
                JSONObject epsRoot = authorized("GET", "/v/api/v1/episode/list/" + java.net.URLEncoder.encode(sg, "UTF-8"), null, token, base);
                JSONArray eps = dataArray(epsRoot);
                if (eps.length() == 0) eps = dataArray(epsRoot.optJSONObject("data"));
                for (int j = 0; j < eps.length() && j < 200; j++) {
                    JSONObject ep = eps.optJSONObject(j);
                    if (ep == null) continue;
                    JSONObject row = new JSONObject();
                    row.put("id", ep.optString("guid", ep.optString("episode_guid", ep.optString("id", ""))));
                    row.put("title", ep.optString("title", ep.optString("name", "第 " + (j + 1) + " 集")));
                    row.put("index", ep.optInt("episode_number", j + 1));
                    row.put("duration", normalizeDuration(ep.optDouble("duration", ep.optDouble("runtime", 0))));
                    String still = posterField(ep);
                    if (still.isEmpty()) still = seriesPoster;
                    row.put("poster", still);
                    row.put("overview", ep.optString("overview", ep.optString("desc", "")));
                    episodesOut.put(row);
                }
                seasonOut.put("episodes", episodesOut);
                result.put(seasonOut);
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private HttpResult requestWithQuery(String method, String url, String query, String token,
                                        boolean allowSelfSigned, boolean noAuth) {
        HttpURLConnection connection = null;
        try {
            String path = Uri.parse(url).getPath();
            if (path == null) path = "/";
            String authx = makeAuthx(method, path, query, null);
            URL target = new URL(query.isEmpty() ? url : url + "?" + query);
            connection = (HttpURLConnection) target.openConnection();
            if (allowSelfSigned) trustAll(connection);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("X-API-Key", TRIM_API_KEY);
            connection.setRequestProperty("X-Trim-Client-Version", TRIM_CLIENT_VERSION);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("authx", authx);
            if (!noAuth && token != null && !token.isEmpty()) {
                connection.setRequestProperty("Authorization", token);
            }
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new HttpResult(status, readAll(input));
        } catch (Exception error) {
            return new HttpResult(0, error.getMessage() == null ? error.toString() : error.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String canonicalQuery(java.util.TreeMap<String, String> params) {
        StringBuilder builder = new StringBuilder();
        for (java.util.Map.Entry<String, String> entry : params.entrySet()) {
            if (builder.length() > 0) builder.append('&');
            builder.append(entry.getKey()).append('=').append(encodeQueryValue(entry.getValue()));
        }
        return builder.toString();
    }

    private static String encodeQueryValue(String value) {
        try {
            return java.net.URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
        } catch (Exception error) {
            return "";
        }
    }

    private static String makeAuthx(String method, String path, String query, JSONObject body) {
        String nonce = String.valueOf(100000 + new SecureRandom().nextInt(900000));
        String timestamp = String.valueOf(System.currentTimeMillis());
        String data = "";
        String digestInput = "";
        if (method.equals("GET")) {
            data = query == null ? "" : query;
            try {
                digestInput = java.net.URLDecoder.decode(data, "UTF-8");
            } catch (Exception error) {
                digestInput = data;
            }
        } else if (body != null) {
            data = body.toString();
            digestInput = data;
        }
        String raw = TRIM_SECRET + "_" + path + "_" + nonce + "_" + timestamp + "_" + md5(digestInput) + "_" + TRIM_API_KEY;
        String sign = md5(raw);
        return "nonce=" + nonce + "&timestamp=" + timestamp + "&sign=" + sign;
    }

    /** Items for one media library (first page is enough for the phone grid). */
    public JSONObject search(String query) {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        String keyword = query == null ? "" : query.trim();
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        if (keyword.isEmpty()) return fail(out, "请输入搜索关键词");
        try {
            java.util.TreeMap<String, String> params = new java.util.TreeMap<>();
            params.put("q", keyword);
            params.put("page", "1");
            params.put("page_size", "36");
            String canonical = canonicalQuery(params);
            HttpResult result = requestWithQuery("GET", base + "/v/api/v1/search/list", canonical,
                    token, true, false);
            if (result.status == 401 || result.status == 403) return fail(out, "登录状态已失效，请重新登录");
            JSONObject root = parseObject(result.text);
            if (root == null) return fail(out, "服务器返回的不是有效 JSON");
            int code = root.optInt("code", 0);
            if (code != 0) return fail(out, root.optString("msg", "搜索失败"));
            JSONObject payload = root.optJSONObject("data") != null ? root.optJSONObject("data") : root;
            JSONArray items = mapListing(dataArray(payload), 36);
            out.put("ok", true);
            out.put("items", items);
            out.put("count", items.length());
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "搜索失败" : error.getMessage());
        }
    }

    /**
     * One page of items for a media library. The server returns raw item records
     * (often episode/season level), so a page may collapse to fewer series after
     * title aggregation; callers paginate with hasMore until the library is complete.
     */
    public JSONObject library(String guid, int page, int pageSize) {
        return library(guid, page, pageSize, "");
    }

    /** Paginated library fetch; {@code typeFilter} is forwarded to the server (no fake filtering). */
    public JSONObject library(String guid, int page, int pageSize, String typeFilter) {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) return fail(out, "请先连接飞牛影视");
        if (guid == null || guid.trim().isEmpty()) return fail(out, "缺少媒体库参数");
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(pageSize, 200));
        try {
            JSONObject body = new JSONObject();
            body.put("ancestor_guid", guid);
            body.put("page", safePage);
            body.put("page_size", safeSize);
            if (typeFilter != null && !typeFilter.trim().isEmpty()) {
                body.put("type", typeFilter.trim());
            }
            JSONObject itemsRoot = authorized("POST", "/v/api/v1/item/list", body, token, base);
            JSONArray raw = dataArray(itemsRoot);
            JSONArray items = mapListing(raw, safeSize);
            int total = itemsRoot.optInt("total", itemsRoot.optInt("count", 0));
            boolean hasMore = raw.length() >= safeSize;
            if (total > 0 && safePage * safeSize >= total) hasMore = false;
            out.put("ok", true);
            out.put("items", items);
            out.put("count", items.length());
            out.put("rawCount", raw.length());
            out.put("page", safePage);
            out.put("pageSize", safeSize);
            out.put("hasMore", hasMore);
            out.put("total", total > 0 ? total : items.length());
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取媒体库失败" : error.getMessage());
        }
    }

    /** Backwards-compatible single-page fetch. */
    public JSONObject library(String guid) {
        return library(guid, 1, 100);
    }

    /** Compact home payload for the Android UI: libraries, per-library rows and continue-watching. */
    public JSONObject home() {
        JSONObject out = new JSONObject();
        String token = prefs.getString(KEY_TOKEN, "");
        String base = prefs.getString(KEY_SERVER, "");
        if (token.isEmpty() || base.isEmpty()) {
            return fail(out, "请先连接飞牛影视");
        }
        try {
            JSONObject librariesRoot = authorized("GET", "/v/api/v1/mediadb/list", null, token, base);
            JSONArray librariesRaw = dataArray(librariesRoot);
            JSONArray libraries = new JSONArray();
            JSONArray rows = new JSONArray();
            int limit = Math.min(librariesRaw.length(), 8);
            for (int i = 0; i < limit; i++) {
                JSONObject raw = librariesRaw.optJSONObject(i);
                if (raw == null) continue;
                String guid = raw.optString("guid", raw.optString("id", raw.optString("mdb_guid")));
                String title = raw.optString("title", raw.optString("name", "媒体库"));
                int libraryCount = raw.optInt("count", raw.optInt("total", 0));
                JSONObject lib = new JSONObject();
                lib.put("guid", guid);
                lib.put("title", title);
                lib.put("category", raw.optString("category", raw.optString("mdb_category", "")));
                lib.put("count", libraryCount);
                libraries.put(lib);
                if (guid.isEmpty()) continue;
                JSONObject row = new JSONObject();
                row.put("guid", guid);
                row.put("title", title);
                JSONArray items;
                try {
                    items = fetchLibraryRowItems(guid, token, base);
                } catch (Exception libraryError) {
                    // Row-level isolation: one broken library must not hide the others.
                    row.put("items", new JSONArray());
                    row.put("error", libraryError.getMessage() == null
                            ? "媒体库加载失败" : libraryError.getMessage());
                    rows.put(row);
                    continue;
                }
                if (items.length() == 0) continue;
                row.put("items", items);
                row.put("total", libraryCount > 0 ? libraryCount : items.length());
                rows.put(row);
            }

            JSONArray continueWatching = new JSONArray();
            try {
                JSONObject playRoot = authorized("GET", "/v/api/v1/play/list", null, token, base);
                JSONArray candidates = mapListing(dataArray(playRoot), 10);
                java.util.LinkedHashMap<String, JSONObject> unique = new java.util.LinkedHashMap<>();
                for (int i = 0; i < candidates.length() && unique.size() < 8; i++) {
                    JSONObject item = candidates.optJSONObject(i);
                    if (item == null) continue;
                    double itemProgress = item.optDouble("progress", 0);
                    // Spec #5.1.7: only 0 < progress < 1 records are "continue watching".
                    if (item.optDouble("duration", 0) <= 0) continue;
                    if (itemProgress <= 0.0001d || itemProgress >= 0.99d) continue;
                    String key = item.optString("title", "").trim();
                    if (key.isEmpty()) continue;
                    JSONObject previous = unique.get(key);
                    if (previous == null || itemProgress > previous.optDouble("progress", 0)) {
                        unique.put(key, item);
                    }
                }
                for (JSONObject item : unique.values()) continueWatching.put(item);
            } catch (Exception ignored) {
                // A play-history failure should not hide the libraries.
            }

            out.put("ok", true);
            out.put("libraries", libraries);
            out.put("rows", rows);
            out.put("continueWatching", continueWatching);
            out.put("serverUrl", base);
            return out;
        } catch (Exception error) {
            return fail(out, error.getMessage() == null ? "读取媒体库失败" : error.getMessage());
        }
    }

    /** Page through item/list until one home row has enough distinct titles (#5.1). */
    private JSONArray fetchLibraryRowItems(String guid, String token, String base) throws Exception {
        final int rowTarget = 12;
        final int pageSize = 60;
        final int maxPages = 3;
        JSONArray out = new JSONArray();
        java.util.LinkedHashMap<String, JSONObject> bySeries = new java.util.LinkedHashMap<>();
        for (int page = 1; page <= maxPages && out.length() < rowTarget; page++) {
            JSONObject body = new JSONObject();
            body.put("ancestor_guid", guid);
            body.put("page", page);
            body.put("page_size", pageSize);
            JSONArray raw = dataArray(authorized("POST", "/v/api/v1/item/list", body, token, base));
            mapInto(raw, rowTarget, bySeries, out);
            if (raw.length() < pageSize) break;
        }
        return out;
    }

    private JSONObject authorized(String method, String path, JSONObject body, String token, String base) throws Exception {
        HttpResult result = requestJson(method, base + path, body, token, null, true, false);
        if (result.status == 401 || result.status == 403) {
            throw new Exception("登录状态已失效，请重新登录");
        }
        JSONObject root = parseObject(result.text);
        if (root == null) {
            throw new Exception("服务器返回的不是有效 JSON");
        }
        int code = root.optInt("code", 0);
        if (code != 0) {
            throw new Exception(root.optString("msg", root.optString("message", "接口错误 " + code)));
        }
        Object data = root.opt("data");
        if (data instanceof JSONObject) return (JSONObject) data;
        if (data instanceof JSONArray) {
            JSONObject wrapped = new JSONObject();
            wrapped.put("list", data);
            return wrapped;
        }
        return root;
    }

    private static JSONArray dataArray(JSONObject root) {
        if (root == null) return new JSONArray();
        String[] keys = {"list", "items", "rows", "data"};
        for (String key : keys) {
            Object value = root.opt(key);
            if (value instanceof JSONArray) return (JSONArray) value;
        }
        return new JSONArray();
    }

    private static boolean isOnlineRecord(JSONObject raw) {
        if (raw == null) return false;
        String title = raw.optString("title", raw.optString("name", ""));
        String ancestor = raw.optString("ancestor_name", raw.optString("library_name", ""));
        return title.startsWith("【在线】") || ancestor.contains("在线资源") || ancestor.contains("在线");
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value;
        }
        return "";
    }

    private JSONArray mapListing(JSONArray rawList, int limit) {
        JSONArray out = new JSONArray();
        mapInto(rawList, limit, new java.util.LinkedHashMap<>(), out);
        return out;
    }

    /**
     * Maps raw records into deduplicated series items. Posters are resolved from
     * the fnOS series record, never from an episode still, so home/library cards
     * always show the real fnOS poster.
     */
    private void mapInto(JSONArray rawList, int limit,
                         java.util.LinkedHashMap<String, JSONObject> bySeries, JSONArray out) {
        for (int i = 0; i < rawList.length() && out.length() < limit; i++) {
            JSONObject raw = rawList.optJSONObject(i);
            if (raw == null) continue;
            if (isOnlineRecord(raw)) continue;
            String type = raw.optString("type", "").toLowerCase(Locale.ROOT);
            boolean episodeRow = type.equals("episode") || type.equals("season");
            String rawTitle = raw.optString("title", raw.optString("name", ""));
            String seriesTitle = episodeRow
                    ? firstNonEmpty(raw.optString("tv_title", ""), raw.optString("series_name", ""),
                    raw.optString("parent_title", ""))
                    : firstNonEmpty(raw.optString("tv_title", ""), rawTitle);
            String title = cleanTitle(seriesTitle);
            if (title.isEmpty()) {
                if (episodeRow) continue;
                title = cleanTitle(rawTitle);
            }
            if (title.isEmpty() || title.matches("^第\\s*\\d+\\s*季$")) continue;
            // Dedupe key: series guid first (spec #5.1.3), title as fallback.
            String seriesGuid = raw.optString("tv_guid",
                    raw.optString("series_guid", raw.optString("parent_guid", "")));
            String key = (episodeRow || !seriesGuid.isEmpty()) && !seriesGuid.isEmpty()
                    ? "guid:" + seriesGuid : title;
            JSONObject existing = bySeries.get(key);
            if (existing != null) {
                int episodes = existing.optInt("episodes", 0);
                if (episodes > 0 && episodeRow) {
                    try {
                        existing.put("episodes", episodes + 1);
                    } catch (JSONException ignored) {
                    }
                }
                continue;
            }
            try {
                JSONObject item = new JSONObject();
                item.put("id", raw.optString("guid", raw.optString("id", "")));
                item.put("title", title);
                item.put("year", parseYear(raw.optString("release_date", raw.optString("air_date", raw.optString("year", "")))));
                item.put("rating", raw.optDouble("vote_average", raw.optDouble("rating", 0)));
                item.put("overview", raw.optString("overview", raw.optString("desc", "")));
                double duration = normalizeDuration(raw.optDouble("duration", raw.optDouble("runtime", 0)));
                item.put("duration", duration);
                int episodeCount = raw.optInt("number_of_episodes", 0);
                if (episodeCount <= 1 && episodeRow) episodeCount = 1;
                item.put("episodes", episodeCount);
                int episodeNumber = raw.optInt("episode_number", raw.optInt("episode", 0));
                if (episodeNumber <= 0) episodeNumber = parseEpisodeNumber(rawTitle);
                item.put("episode", episodeNumber);
                String kind = normalizeKind(type, raw.optString("ancestor_category", ""),
                        raw.optInt("number_of_episodes", 0));
                if (episodeRow || episodeNumber > 0 || episodeCount > 1) kind = "series";
                item.put("kind", kind);
                String poster = resolvePoster(raw, type, seriesGuid);
                item.put("poster", poster);
                // Progress is always normalized to 0..1 (spec #6.1): ts/duration,
                // or a direct percentage field that may be > 1.
                double progress = 0;
                if (raw.has("progress")) {
                    progress = raw.optDouble("progress", 0);
                } else if (duration > 0) {
                    progress = raw.optDouble("ts", 0) / duration;
                }
                if (progress > 1d) progress = progress / 100d;
                item.put("progress", Math.max(0d, Math.min(1d, progress)));
                bySeries.put(key, item);
                out.put(item);
            } catch (JSONException ignored) {
            }
        }
    }

    private String resolvePoster(JSONObject raw, String type, String seriesGuid) {
        String poster = posterField(raw);
        boolean episodeLevel = "episode".equals(type) || "season".equals(type);
        if (episodeLevel && !seriesGuid.isEmpty()) {
            String parentPoster = itemPoster(seriesGuid);
            if (!parentPoster.isEmpty()) return parentPoster;
        }
        if (!poster.isEmpty()) return poster;
        String guid = raw.optString("guid", raw.optString("id", ""));
        if (!guid.isEmpty()) return itemPoster(guid);
        return "";
    }

    private String itemPoster(String guid) {
        if (guid == null || guid.isEmpty()) return "";
        if (posterCache.containsKey(guid)) return posterCache.get(guid);
        String poster = "";
        try {
            String token = prefs.getString(KEY_TOKEN, "");
            String base = prefs.getString(KEY_SERVER, "");
            if (!token.isEmpty() && !base.isEmpty()) {
                JSONObject item = authorized("GET", "/v/api/v1/item/"
                        + java.net.URLEncoder.encode(guid, "UTF-8"), null, token, base);
                JSONObject payload = item.optJSONObject("item") != null
                        ? item.optJSONObject("item") : item;
                poster = posterField(payload);
            }
        } catch (Exception ignored) {
        }
        posterCache.put(guid, poster);
        return poster;
    }

    private static String posterField(JSONObject raw) {
        if (raw == null) return "";
        String poster = raw.optString("poster", raw.optString("cover", raw.optString("image", "")));
        if (poster.isEmpty() && raw.optJSONArray("posters") != null
                && raw.optJSONArray("posters").length() > 0) {
            poster = raw.optJSONArray("posters").optString(0, "");
        }
        return poster;
    }

    /** Extract "第 N 集" episode number from a raw title. */
    private static int parseEpisodeNumber(String rawTitle) {
        if (rawTitle == null) return 0;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("第\\s*(\\d{1,4})\\s*[集话期]").matcher(rawTitle);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static String cleanTitle(String value) {
        if (value == null) return "";
        String cleaned = value.replaceFirst("^【在线】\\s*", "").trim();
        return cleaned.replaceAll("\\s*·\\s*$", "").trim();
    }

    private static int parseYear(String value) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(19|20)\\d{2}").matcher(value == null ? "" : value);
        return matcher.find() ? Integer.parseInt(matcher.group()) : 0;
    }

    private static double normalizeDuration(double value) {
        return value > 100000 ? Math.round(value / 1000.0) : value;
    }

    private static String normalizeKind(String type, String category, int episodes) {
        String words = (type + " " + category).toLowerCase(Locale.ROOT);
        if (words.contains("动画") || words.contains("动漫") || words.contains("anime")) return "anime";
        if (words.contains("综艺") || words.contains("variety")) return "variety";
        if (words.contains("纪录") || words.contains("documentary")) return "documentary";
        if (words.contains("tv") || words.contains("series") || episodes > 1) return "series";
        return "movie";
    }

    private ResolveResult resolveServer(String input, boolean allowSelfSigned) {
        List<String> candidates = new ArrayList<>();
        String raw = input == null ? "" : input.trim().replaceAll("/+$", "");
        if (raw.isEmpty()) return new ResolveResult(null, "请填写服务器地址", false);
        if (raw.matches("(?i)^https?://.*")) {
            candidates.add(raw);
            // The fnOS web port may only speak HTTPS. If the user typed http://,
            // retry the same host over HTTPS instead of failing on the nginx 400.
            if (raw.toLowerCase(Locale.ROOT).startsWith("http://")) {
                candidates.add("https://" + raw.substring("http://".length()));
            } else if (raw.toLowerCase(Locale.ROOT).startsWith("https://")) {
                candidates.add("http://" + raw.substring("https://".length()));
            }
        } else {
            candidates.add("https://" + raw);
            candidates.add("http://" + raw);
        }
        String lastError = "无法连接服务器";
        for (String base : candidates) {
            try {
                HttpResult result = requestJson("GET", base + "/v/api/v1/server/info", null, null,
                        webHeaders(), allowSelfSigned, true);
                JSONObject json = parseObject(result.text);
                int code = json == null ? Integer.MIN_VALUE : json.optInt("code", Integer.MIN_VALUE);
                if (result.status == 401 || result.status == 403 || code == -2) {
                    return new ResolveResult(base, "", true);
                }
                if (result.status >= 200 && result.status < 300 && code != Integer.MIN_VALUE) {
                    return new ResolveResult(base, "", false);
                }
                lastError = "服务器返回 HTTP " + result.status;
            } catch (Exception error) {
                lastError = error.getMessage() == null ? error.toString() : error.getMessage();
            }
        }
        return new ResolveResult(null, lastError, false);
    }

    private HttpResult requestJson(String method, String url, JSONObject body, String token,
                                   JSONObject extraHeaders, boolean allowSelfSigned, boolean noAuth) {
        HttpURLConnection connection = null;
        try {
            String path = Uri.parse(url).getPath();
            if (path == null) path = "/";
            String authx = makeAuthx(method, path, method.equals("GET") ? null : body);
            URL target = new URL(url);
            connection = (HttpURLConnection) target.openConnection();
            if (allowSelfSigned) trustAll(connection);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("X-API-Key", TRIM_API_KEY);
            connection.setRequestProperty("X-Trim-Client-Version", TRIM_CLIENT_VERSION);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("authx", authx);
            if (!noAuth && token != null && !token.isEmpty()) {
                connection.setRequestProperty("Authorization", token);
            }
            if (extraHeaders != null) {
                Iterator<String> keys = extraHeaders.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    connection.setRequestProperty(key, extraHeaders.optString(key));
                }
            }
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                OutputStream stream = connection.getOutputStream();
                stream.write(bytes);
                stream.close();
            }
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = readAll(input);
            return new HttpResult(status, text);
        } catch (Exception error) {
            return new HttpResult(0, error.getMessage() == null ? error.toString() : error.getMessage());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private JSONObject webHeaders() {
        JSONObject headers = new JSONObject();
        try {
            headers.put("X-Trim-Client-Version", TRIM_WEB_CLIENT_VERSION);
            headers.put("X-Trim-Client", "web");
        } catch (JSONException ignored) {
        }
        return headers;
    }

    private static String makeAuthx(String method, String path, JSONObject body) {
        String nonce = String.valueOf(100000 + new SecureRandom().nextInt(900000));
        String timestamp = String.valueOf(System.currentTimeMillis());
        String data = "";
        String digestInput = "";
        if (method.equals("GET")) {
            // Current calls have no query parameters.
            data = "";
        } else if (body != null) {
            data = body.toString();
            digestInput = data;
        }
        String raw = TRIM_SECRET + "_" + path + "_" + nonce + "_" + timestamp + "_" + md5(digestInput) + "_" + TRIM_API_KEY;
        String sign = md5(raw);
        return "nonce=" + nonce + "&timestamp=" + timestamp + "&sign=" + sign;
    }

    private static String extractToken(JSONObject data) {
        if (data == null) return "";
        String[] keys = {"token", "access_token", "accessToken", "mediaLoginToken", "login_token", "loginToken", "fnos_token"};
        for (String key : keys) {
            String value = data.optString(key, "");
            if (value.length() > 8) return value;
        }
        Iterator<String> iterator = data.keys();
        while (iterator.hasNext()) {
            String key = iterator.next();
            Object value = data.opt(key);
            if (value instanceof JSONObject) {
                String found = extractToken((JSONObject) value);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private static String loginError(int status, int code, JSONObject json, String text) {
        String message = json == null ? "" : json.optString("msg", json.optString("message", ""));
        String lower = message.toLowerCase(Locale.ROOT);
        if (code == -15 || lower.contains("password incorrect")) return "用户名或密码错误";
        if (status == 404) return "登录接口不存在，服务器版本可能不兼容";
        if (status == 0) return text == null || text.isEmpty() ? "无法连接服务器" : text;
        return message.isEmpty() ? "登录失败（HTTP " + status + "）" : message;
    }

    private static JSONObject parseObject(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        try {
            return new JSONObject(text);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static String readAll(InputStream input) throws Exception {
        if (input == null) return "";
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        StringBuilder builder = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) builder.append(line).append('\n');
        reader.close();
        return builder.toString();
    }

    private static void trustAll(HttpURLConnection connection) {
        if (!(connection instanceof HttpsURLConnection)) return;
        try {
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                public void checkServerTrusted(X509Certificate[] chain, String authType) { }
            }};
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustAll, new SecureRandom());
            HttpsURLConnection https = (HttpsURLConnection) connection;
            https.setSSLSocketFactory(context.getSocketFactory());
            https.setHostnameVerifier(new HostnameVerifier() {
                public boolean verify(String hostname, SSLSession session) { return true; }
            });
        } catch (Exception ignored) {
        }
    }

    private static JSONObject fail(JSONObject out, String message) {
        try {
            out.put("ok", false);
            out.put("message", message);
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static String md5(String input) {
        return digest("MD5", input);
    }

    private static String sha256(String input) {
        return digest("SHA-256", input);
    }

    private static String digest(String algorithm, String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (byte b : bytes) builder.append(String.format("%02x", b));
            return builder.toString();
        } catch (Exception error) {
            return "";
        }
    }

    private static final class ResolveResult {
        final String base;
        final String error;
        final boolean requiresAuth;

        ResolveResult(String base, String error, boolean requiresAuth) {
            this.base = base;
            this.error = error;
            this.requiresAuth = requiresAuth;
        }
    }

    private static final class HttpResult {
        final int status;
        final String text;

        HttpResult(int status, String text) {
            this.status = status;
            this.text = text;
        }
    }
}
