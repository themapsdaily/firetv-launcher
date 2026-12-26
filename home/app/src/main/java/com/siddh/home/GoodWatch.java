package com.siddh.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The owner's GoodWatch account (goodwatch.app), read-only, over its MCP endpoint: unseen titles for
 * a streaming service ranked for the owner's taste, the watchlist, and each title's scores.
 *
 * taste/goodwatch_auth.py signs in once on the PC and install.sh hands the refresh token over. It
 * changes on every use and lasts 90 days, so a TV that refreshes daily stays signed in, and only
 * the TV may hold it.
 */
final class GoodWatch {
    private static final String TOKEN = "https://goodwatch.app/api/auth/oauth2/token", MCP = "https://goodwatch.app/mcp";
    private static final String CLIENT = "goodwatch.client", REFRESH = "goodwatch.refresh";

    private static String access = "";
    private static long until;

    private GoodWatch() {}

    static boolean connected(Context c) {
        return Apps.prefs(c).contains(REFRESH);
    }

    static synchronized void connect(Context c, String client, String refresh) {
        Apps.prefs(c).edit().putString(CLIENT, client).putString(REFRESH, refresh).commit();
        access = "";
    }

    /** Up to 20 titles on any of the services, in India, best for the owner first. {@code more} adds filters. */
    static JSONArray discover(Context c, int[] services, JSONObject more) throws IOException, JSONException {
        JSONArray ids = new JSONArray();
        for (int id : services) ids.put(id);
        return call(c, "discover_titles", more.put("streaming_country", "IN").put("providers", ids)
                .put("seen", "exclude").put("anime", "none").put("order", "for_you").put("limit", 20)).getJSONArray("items");
    }

    /** What the owner rated 8 or more, best first: id, name and score. */
    static List<JSONObject> loved(Context c) throws IOException, JSONException {
        List<JSONObject> out = new ArrayList<>();
        for (int page = 0; page < 12; page++) {
            JSONObject ask = new JSONObject().put("filter", "rated").put("sort", "score").put("limit", 20);
            if (page > 0) ask.put("cursor", "offset:" + page * 20);
            JSONArray items = call(c, "get_library", ask).getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject m = items.getJSONObject(i);
                if (m.optDouble("score", 0) < 8) return out;
                out.add(m);
            }
            if (items.length() < 20) break;
        }
        return out;
    }

    /** How often a loved title leads to suggestions, by its score: 10s most, then 9s, then 8s. */
    static double weight(double score) {
        return score >= 10 ? 4 : score >= 9 ? 2 : 1;
    }

    /** Unseen titles closest to {@code id}, closest first. */
    static JSONArray similar(Context c, String id, int limit) throws IOException, JSONException {
        return call(c, "get_similar_titles", new JSONObject().put("title_id", id).put("for_you", false)
                .put("exclude_seen", true).put("limit", limit)).getJSONArray("items");
    }

    /** One title ("movie:438631", "show:1399") with its scores. */
    static JSONObject title(Context c, String id) throws IOException, JSONException {
        return call(c, "get_title", new JSONObject().put("title_id", id)
                .put("include", new JSONArray().put("scores"))).getJSONObject("title");
    }

    /** "IMDb 8.0    Rotten Tomatoes 83%", from {@link #title}; critics' score, else the audience's; empty if none. */
    static String scores(JSONObject title) {
        JSONObject s = title.optJSONObject("scores");
        if (s == null) return "";
        return scores(score(s, "imdb"), score(s, "rotten_tomatoes_critics"), score(s, "rotten_tomatoes_audience"));
    }

    static String scores(double imdb, double critics, double audience) {
        String a = imdb > 0 ? String.format(Locale.US, "IMDb %.1f", imdb) : "";
        String b = critics > 0 ? "Rotten Tomatoes " + Math.round(critics) + "%"
                : audience > 0 ? "Rotten Tomatoes audience " + Math.round(audience) + "%" : "";
        return a.isEmpty() || b.isEmpty() ? a + b : a + "    " + b;
    }

    private static double score(JSONObject all, String source) {
        JSONObject s = all.optJSONObject(source);
        return s == null ? 0 : s.optDouble("score", 0);
    }

    private static synchronized JSONObject call(Context c, String tool, JSONObject arguments) throws IOException, JSONException {
        JSONObject ask = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", new JSONObject().put("name", tool).put("arguments", arguments));
        String reply;
        try {
            reply = Net.post(MCP, ask.toString(), "application/json", token(c));
        } catch (IOException e) {
            // 60 calls a minute are allowed, and a refresh makes about that many.
            if (e.getMessage() == null || !e.getMessage().startsWith("HTTP 429")) throw e;
            android.os.SystemClock.sleep(61_000);
            reply = Net.post(MCP, ask.toString(), "application/json", token(c));
        }
        JSONObject result = new JSONObject(json(reply)).optJSONObject("result");
        if (result == null || result.optBoolean("isError")) throw new IOException(tool + " refused: " + clip(reply));
        return result.getJSONObject("structuredContent");
    }

    /** The reply itself, or the last data line if it came as an event stream. */
    static String json(String reply) {
        if (reply.trim().startsWith("{")) return reply;
        String last = "";
        for (String line : reply.split("\n")) if (line.startsWith("data:")) last = line.substring(5).trim();
        return last;
    }

    /** A live access token. The new refresh token is on disk before the old one is forgotten. */
    private static String token(Context c) throws IOException, JSONException {
        long now = System.currentTimeMillis();
        if (!access.isEmpty() && now < until) return access;
        SharedPreferences p = Apps.prefs(c);
        JSONObject r = new JSONObject(Net.post(TOKEN, "grant_type=refresh_token&client_id=" + enc(p.getString(CLIENT, ""))
                + "&refresh_token=" + enc(p.getString(REFRESH, "")) + "&resource=" + enc(MCP),
                "application/x-www-form-urlencoded", null));
        p.edit().putString(REFRESH, r.getString("refresh_token")).commit();
        access = r.getString("access_token");
        until = now + (r.optLong("expires_in", 300) - 45) * 1000;
        return access;
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String clip(String s) {
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
