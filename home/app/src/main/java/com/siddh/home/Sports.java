package com.siddh.home;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The sports the owner follows ({@link Taste#CRICKET}, {@link Taste#TENNIS}, and F1):
 * fixtures, live scores and results, for the score pill ({@link Scores}) and the Sports
 * view ({@link Scoreboard}). One fetcher per sport, all returning the same {@link Fixture}, so a
 * source can be swapped without touching the screens. No keys needed:
 *
 * - Cricket: ESPN's cricket scorepanel. Unofficial and community-documented, no published limits.
 * - WTA tennis: ESPN's WTA scoreboard. Same caveats.
 * - F1: Jolpica (calendar, recent results). Past rounds never change, so it is asked once a day.
 *   While a session runs, ESPN's F1 scoreboard gives the running order.
 *
 * Fixtures and results are fetched once a day; live scores only while a followed match is on
 * ({@link #pollable}). Everything is cached in files/sports.json, so screens only read local data,
 * and finished matches stay for {@link #KEEP_RESULTS_MS} at no extra cost.
 */
final class Sports {
    private static final String TAG = "HomeSports";
    static final String CRICKET = "cricket", F1 = "f1", TENNIS = "tennis";
    private static final String ESPN = "https://site.api.espn.com/apis/site/v2/sports/";
    private static final String JOLPICA = "https://api.jolpi.ca/ergast/f1/";
    private static final long HOUR = 3600_000L, DAY = 24 * HOUR;
    private static final long KEEP_RESULTS_MS = 14 * DAY;
    /** Past F1 races listed under Results. */
    private static final int F1_RESULTS = 4;
    /** F1 weekends closer than this list every session; later ones list the race alone. */
    private static final long F1_SESSIONS_MS = 10 * DAY;
    /**
     * Cricket fixtures are looked for this many days ahead, one day at a time: ESPN's scorepanel
     * for a date holds about 25 matches from that day backwards, so on a busy day a followed match
     * can fall off a panel asked for the day after.
     */
    private static final int CRICKET_AHEAD_DAYS = 21, CRICKET_STEP_DAYS = 1;
    /** A failed daily fetch is tried again after this long, not every minute. */
    private static final long RETRY_MS = HOUR / 2;
    /** Live polling starts this long before a followed match... */
    private static final long LEAD_MS = 10 * Countdown.MINUTE;
    /** ...and ends this long after its start, unless the feed still says it is on. */
    private static final long CRICKET_DAY_MS = 10 * HOUR, TENNIS_MATCH_MS = 5 * HOUR;
    /** How often each live feed is asked. */
    private static final long CRICKET_EVERY_MS = 45_000, TENNIS_EVERY_MS = 60_000, F1_EVERY_MS = 60_000,
            STUMPS_EVERY_MS = 15 * Countdown.MINUTE;
    /** The longest match: a Test. */
    private static final long MATCH_MS = 6 * DAY;
    /** A result, or the score at stumps, stays on the chip this long. */
    private static final long LINGER_MS = 20 * Countdown.MINUTE;
    /** Jolpica's session keys, in weekend order; the race is the race itself. */
    private static final String[] SESSIONS = {"FirstPractice", "SecondPractice", "ThirdPractice",
            "SprintQualifying", "Sprint", "Qualifying", "Race"};

    /** One match or F1 session, the record every fetcher returns. Side a is always the followed one. */
    static final class Fixture {
        String id = "", sport = "", event = "", stage = "", a = "", b = "", aShort = "", bShort = "";
        /** Ground, court or circuit, with its city where the feed gives one. */
        String venue = "";
        /** F1: the round number. */
        String round = "";
        /** F1 race results: the rest of the podium, "Leclerc|+7.335;Antonelli|+24.573". */
        String podium = "";
        /** Cricket: the innings line ("168/4 (17.2/20 ov)"). Tennis: games per set ("6 3"). F1 result: "P2". */
        String scoreA = "", scoreB = "";
        /** The feed's status line ("India need 66 runs", "Final"), or F1's result line. */
        String note = "";
        /** "pre", "in" or "post", as ESPN has them. F1 sessions get theirs from the clock. */
        String state = "pre";
        /** For F1 sessions, Jolpica's key (Qualifying, Race...); empty for everything else. */
        String session = "";
        /** "a", "b" or empty: who won, where the feed says. */
        String won = "";
        /** Cricket: every innings so far ({@link Innings#pack}), and "Test", "ODI", "T20" as ESPN types it. */
        String innings = "", format = "";
        /** Cricket: ESPN's status ("Live", "Stumps", "Tea", "Rain"), and "Day 3" in a Test. */
        String phase = "", day = "";
        /** Each side's badge ({@link Flags#badge}): a flag, or an F1 winner's number. Empty for none. */
        String flagA = "", flagB = "";
        /** F1: a running session's first three ("f1:3:red_bull|VER;..."), and "Lap 31". */
        String top = "", lap = "";
        /** F1's latest result: every driver, "Verstappen|VER|3|red_bull;...", for naming a live order. */
        String drivers = "";
        long start;
        /** When a live match was seen to finish or stop for the day; 0 if it never was. */
        long rested;

        boolean test() {
            return "Test".equals(format);
        }

        /** Over for the day: nothing changes until play resumes. */
        boolean stumps() {
            return live() && "Stumps".equalsIgnoreCase(phase);
        }

        boolean live() {
            return "in".equals(state);
        }

        boolean done() {
            return "post".equals(state);
        }

        /** Everything a poll can change; the cache is saved when it differs. */
        String change() {
            return scoreA + "|" + scoreB + "|" + state + "|" + note + "|" + innings + "|" + phase + "|" + day + "|" + top + "|" + lap;
        }

        /**
         * What is worth opening the score chip for: a wicket, a new innings, a break in play, a set,
         * the result. Runs alone change the small line without a fuss.
         */
        String moment() {
            StringBuilder out = new StringBuilder(id).append(state).append(phase);
            if (TENNIS.equals(sport)) return out.append(scoreA.split(" ").length).toString();
            for (Innings i : Innings.parse(innings)) out.append('|').append(i.wickets);
            return out.toString();
        }

        /** What closing the chip hides: this match until it ends; its result is a new thing. */
        String closeKey() {
            return sport + id + (done() ? "/done" : "");
        }

        /** Tennis set scores from a's side, "6-4 3-2". */
        String sets() {
            String[] x = scoreA.trim().split(" "), y = scoreB.trim().split(" ");
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < x.length && !x[i].isEmpty(); i++) {
                if (out.length() > 0) out.append(' ');
                out.append(x[i]).append('-').append(i < y.length ? y[i] : "0");
            }
            return out.toString();
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("id", id).put("sport", sport).put("event", event).put("stage", stage).put("venue", venue).put("round", round).put("podium", podium)
                    .put("a", a).put("b", b).put("aShort", aShort).put("bShort", bShort)
                    .put("scoreA", scoreA).put("scoreB", scoreB).put("note", note).put("state", state)
                    .put("session", session).put("won", won).put("start", start)
                    .put("innings", innings).put("format", format).put("phase", phase).put("day", day)
                    .put("flagA", flagA).put("flagB", flagB).put("top", top).put("lap", lap).put("drivers", drivers)
                    .put("rested", rested);
        }

        static Fixture of(JSONObject j) {
            Fixture f = new Fixture();
            f.id = j.optString("id");
            f.sport = j.optString("sport");
            f.event = j.optString("event");
            f.stage = j.optString("stage");
            f.venue = j.optString("venue");
            f.round = j.optString("round");
            f.podium = j.optString("podium");
            f.a = j.optString("a");
            f.b = j.optString("b");
            f.aShort = j.optString("aShort");
            f.bShort = j.optString("bShort");
            f.scoreA = j.optString("scoreA");
            f.scoreB = j.optString("scoreB");
            f.note = j.optString("note");
            f.state = j.optString("state", "pre");
            f.session = j.optString("session");
            f.won = j.optString("won");
            f.start = j.optLong("start");
            f.innings = j.optString("innings");
            f.format = j.optString("format");
            f.phase = j.optString("phase");
            f.day = j.optString("day");
            f.flagA = j.optString("flagA");
            f.flagB = j.optString("flagB");
            f.top = j.optString("top");
            f.lap = j.optString("lap");
            f.drivers = j.optString("drivers");
            f.rested = j.optLong("rested");
            return f;
        }
    }

    static final class Data {
        /** In start order. */
        final List<Fixture> fixtures;
        /** When the daily fetch last succeeded, or is next due minus a day after a failure. */
        final long at;

        Data(List<Fixture> fixtures, long at) {
            this.fixtures = fixtures;
            this.at = at;
        }
    }

    /** Runs on a background thread after any change; the Sports view sets it while open. */
    static volatile Runnable onChange;

    private static Data cached;
    private static volatile boolean dailyBusy;

    private Sports() {}

    // ---- reading ----

    static synchronized Data load(Context c) {
        if (cached == null) cached = read(file(c));
        // F1 sessions have no live feed: their state follows the clock.
        long now = System.currentTimeMillis();
        for (Fixture f : cached.fixtures) {
            if (!f.session.isEmpty()) {
                f.state = now < f.start ? "pre" : now < f.start + Countdown.length(f.session) ? "in" : "post";
            }
        }
        return cached;
    }

    /** Makes the next tick fetch everything again (Home's {@code --ez refresh true}). */
    static synchronized void invalidate(Context c) {
        Data d = load(c);
        save(c, new Data(d.fixtures, 0));
    }

    static boolean stale(Data d, long now) {
        return now - d.at > DAY;
    }

    /**
     * Sports that need live polling now, and how often: a followed match is on, or starts within
     * {@link #LEAD_MS}. At stumps only now and then, to notice when play resumes.
     */
    static Map<String, Long> pollable(Data d, long now) {
        Map<String, Long> out = new HashMap<>();
        for (Fixture f : d.fixtures) {
            if (f.done()) continue;
            long every;
            if (F1.equals(f.sport)) {
                if (f.session.isEmpty() || !f.live()) continue;
                every = F1_EVERY_MS;
            } else {
                boolean cricket = CRICKET.equals(f.sport);
                boolean window = now >= f.start - LEAD_MS && now < f.start + (cricket ? CRICKET_DAY_MS : TENNIS_MATCH_MS);
                // A Test runs five days: keep polling while the feed says it is on, but not for ever.
                if (!window && !(f.live() && now < f.start + MATCH_MS)) continue;
                every = f.stumps() ? STUMPS_EVERY_MS : cricket ? CRICKET_EVERY_MS : TENNIS_EVERY_MS;
            }
            Long other = out.get(f.sport);
            if (other == null || every < other) out.put(f.sport, every);
        }
        return out;
    }

    /**
     * The followed match for the chip: one in play (cricket first, the main follow, then tennis),
     * else one that finished or stopped for the day within {@link #LINGER_MS}. Those whose
     * {@link Fixture#closeKey} is in {@code closed} are passed over.
     */
    static Fixture headline(Data d, long now, java.util.Set<String> closed) {
        for (boolean resting : new boolean[] {false, true}) {
            for (String sport : new String[] {CRICKET, TENNIS}) {
                for (Fixture f : d.fixtures) {
                    if (!sport.equals(f.sport) || now >= f.start + MATCH_MS || closed.contains(f.closeKey())) continue;
                    boolean rest = f.done() || f.stumps();
                    if (resting ? rest && now - f.rested < LINGER_MS : f.live() && !rest) return f;
                }
            }
        }
        return null;
    }

    /** The line under the scores: "SA need 116 off 86", "Day 3, tea. SA lead by 408", "Quarterfinal", "India won by 4 wickets". */
    static String status(Fixture f) {
        if (TENNIS.equals(f.sport)) {
            if (f.done()) return f.won.isEmpty() ? f.note : surname("a".equals(f.won) ? f.a : f.b) + " won";
            String pause = Innings.pause(f.note);
            return pause.isEmpty() ? f.stage : f.stage.isEmpty() ? pause : f.stage + ", " + pause.toLowerCase(Locale.US);
        }
        if (f.done()) return spell(f.note);
        List<Innings> all = Innings.parse(f.innings);
        Innings now = Innings.batting(all);
        String feed = now == null ? "" : now.a ? f.scoreA : f.scoreB;
        return Innings.status(all, f.test(), feed, f.phase, f.day, shortCode(f.aShort, f.a), shortCode(f.bShort, f.b));
    }

    /** ESPN's abbreviation ("IND-W" as "IND"), or the name's first letters. */
    static String shortCode(String abbr, String name) {
        if (abbr.isEmpty()) return (name.length() > 3 ? name.substring(0, 3) : name).toUpperCase(Locale.US);
        return abbr.replace("-W", "");
    }

    private static final Pattern BALLS = Pattern.compile("\\s*\\((\\d+)b rem\\)");

    /** ESPN's "India won by 4 wkts (2b rem)" in words: "India won by 4 wickets, 2 balls left". */
    static String spell(String note) {
        String s = BALLS.matcher(note).replaceAll(", $1 balls left").replace(", 1 balls", ", 1 ball");
        return s.replace(" wkts", " wickets").replace(" wkt", " wicket").trim();
    }

    static String surname(String name) {
        int i = name.lastIndexOf(' ');
        return i < 0 ? name : name.substring(i + 1);
    }

    /** "Swiatek" as "SWI", for the small chip. */
    static String playerCode(String name) {
        String s = surname(name);
        return (s.length() > 3 ? s.substring(0, 3) : s).toUpperCase(Locale.US);
    }

    /** The F1 sessions the countdown covers, in start order: all, or those named in the "f1.sessions" setting. */
    static List<Countdown.Session> sessions(Context c, Data d) {
        String only = Apps.prefs(c).getString("f1.sessions", "").toLowerCase(Locale.US);
        List<Countdown.Session> out = new ArrayList<>();
        for (Fixture f : d.fixtures) {
            if (f.session.isEmpty()) continue;
            if (!only.isEmpty() && !only.contains(f.session.toLowerCase(Locale.US))) continue;
            out.add(new Countdown.Session(Countdown.label(f.session), f.start, Countdown.length(f.session)));
        }
        return out;
    }

    static int colour(String sport) {
        switch (sport) {
            case CRICKET: return 0xFF4C9BFF;
            case F1: return 0xFFFF4D3D;
            case TENNIS: return 0xFFC8F24A;
            default: return 0xFFE0A030;     // multi-sport Games
        }
    }

    // ---- fetching (blocking; background threads only) ----

    /** The daily fetch: fixtures for the next weeks, and recent results. Returns whether it ran. */
    static boolean daily(Context c) {
        if (dailyBusy) return false;
        dailyBusy = true;
        try {
            long now = System.currentTimeMillis();
            Map<String, List<Fixture>> fresh = new HashMap<>();
            fresh.put(CRICKET, cricket(cricketDays()));
            // A player's matches are known only once the draw is out, a day or two ahead.
            fresh.put(TENNIS, tennis(new int[] {-1, 0, 1, 2}));
            fresh.put(F1, f1(now));
            boolean ok = !fresh.containsValue(null);
            synchronized (Sports.class) {
                Data old = load(c);
                for (List<Fixture> l : fresh.values()) if (l != null) carry(old.fixtures, l, now);
                save(c, new Data(merge(old.fixtures, fresh, now), ok ? now : now - DAY + RETRY_MS));
            }
            changed();
            return true;
        } finally {
            dailyBusy = false;
        }
    }

    /** One sport's live scores. Returns whether anything changed. */
    static boolean live(Context c, String sport) {
        if (F1.equals(sport)) return f1Live(c);
        List<Fixture> got = CRICKET.equals(sport) ? cricket(null) : tennis(null);
        if (got == null) return false;
        boolean changed = false;
        synchronized (Sports.class) {
            Data d = load(c);
            carry(d.fixtures, got, System.currentTimeMillis());
            Map<String, Fixture> byId = new LinkedHashMap<>();
            for (Fixture f : d.fixtures) byId.put(f.id, f);
            for (Fixture f : got) {
                Fixture old = byId.get(f.id);
                if (old == null || !old.change().equals(f.change())) changed = true;
                byId.put(f.id, f);
            }
            if (changed) save(c, new Data(sorted(byId.values()), d.at));
        }
        if (changed) changed();
        return changed;
    }

    /** Hands on what a feed does not know: when each match stopped, and the F1 order a daily fetch would wipe. */
    private static void carry(List<Fixture> old, List<Fixture> fresh, long now) {
        Map<String, Fixture> byId = new HashMap<>();
        for (Fixture f : old) byId.put(f.id, f);
        for (Fixture f : fresh) {
            Fixture was = byId.get(f.id);
            if (was == null) continue;
            f.top = was.top;
            f.lap = was.lap;
            if (!f.done() && !f.stumps()) continue;
            boolean stopped = f.done() ? was.live() : was.live() && !was.stumps();
            f.rested = stopped ? now : was.rested;
        }
    }

    /** Today's fetch for each sport, plus finished matches from before that are still recent. A failed sport keeps its old list. */
    private static List<Fixture> merge(List<Fixture> old, Map<String, List<Fixture>> fresh, long now) {
        Map<String, Fixture> byId = new LinkedHashMap<>();
        for (Map.Entry<String, List<Fixture>> e : fresh.entrySet()) {
            if (e.getValue() == null) {
                for (Fixture f : old) if (f.sport.equals(e.getKey())) byId.put(f.id, f);
            } else {
                for (Fixture f : e.getValue()) byId.put(f.id, f);
            }
        }
        for (Fixture f : old) {
            if (f.done() && now - f.start < KEEP_RESULTS_MS && !byId.containsKey(f.id)) byId.put(f.id, f);
        }
        return sorted(byId.values());
    }

    private static List<Fixture> sorted(java.util.Collection<Fixture> all) {
        List<Fixture> out = new ArrayList<>(all);
        Collections.sort(out, (x, y) -> Long.compare(x.start, y.start));
        return out;
    }

    /** From last week out to {@link #CRICKET_AHEAD_DAYS}, every {@link #CRICKET_STEP_DAYS} days. */
    private static int[] cricketDays() {
        int[] days = new int[(CRICKET_AHEAD_DAYS + 7) / CRICKET_STEP_DAYS + 1];
        for (int i = 0; i < days.length; i++) days[i] = -6 + i * CRICKET_STEP_DAYS;
        return days;
    }

    /**
     * Followed cricket from ESPN's scorepanel. {@code days} are offsets from today, each of which
     * returns a few days around it; null asks for the live panel only. Null on failure.
     */
    private static List<Fixture> cricket(int[] days) {
        Map<String, Fixture> out = new LinkedHashMap<>();
        try {
            for (int d : days == null ? new int[] {0} : days) {
                String url = ESPN + "cricket/scorepanel" + (days == null ? "" : "?dates=" + ymd(d));
                JSONArray scores = new JSONObject(Net.get(url, null)).getJSONArray("scores");
                for (int i = 0; i < scores.length(); i++) {
                    JSONObject sc = scores.getJSONObject(i);
                    JSONArray leagues = sc.optJSONArray("leagues");
                    String league = leagues != null && leagues.length() > 0 ? leagues.getJSONObject(0).optString("name") : "";
                    JSONArray events = sc.optJSONArray("events");
                    for (int k = 0; events != null && k < events.length(); k++) {
                        // Some events carry no match at all; they must not fail the rest.
                        if (!events.getJSONObject(k).has("competitions")) continue;
                        Fixture f = cricketMatch(events.getJSONObject(k), league);
                        if (f != null) out.put(f.id, f);
                    }
                }
            }
            return new ArrayList<>(out.values());
        } catch (IOException | JSONException e) {
            Log.w(TAG, "cricket: " + e.getMessage());
            return null;
        }
    }

    private static Fixture cricketMatch(JSONObject e, String league) throws JSONException {
        JSONObject comp = e.getJSONArray("competitions").getJSONObject(0);
        JSONArray cs = comp.getJSONArray("competitors");
        if (cs.length() != 2) return null;
        int mine = -1;
        for (int i = 0; i < 2; i++) {
            if (follows(Taste.CRICKET, cs.getJSONObject(i).getJSONObject("team").optString("displayName"))) mine = i;
        }
        if (mine < 0) return null;
        JSONObject a = cs.getJSONObject(mine), b = cs.getJSONObject(1 - mine);
        JSONObject status = e.getJSONObject("status");
        Fixture f = new Fixture();
        f.id = "c" + e.getString("id");
        f.sport = CRICKET;
        f.event = league;
        f.stage = comp.optString("description");
        f.venue = venue(comp.optJSONObject("venue"));
        f.a = a.getJSONObject("team").optString("displayName");
        f.aShort = a.getJSONObject("team").optString("abbreviation");
        f.b = b.getJSONObject("team").optString("displayName");
        f.bShort = b.getJSONObject("team").optString("abbreviation");
        f.scoreA = a.optString("score");
        f.scoreB = b.optString("score");
        f.innings = innings(a, b);
        JSONObject kind = comp.optJSONObject("class");
        f.format = kind == null ? "" : kind.optString("eventType");
        f.phase = status.getJSONObject("type").optString("description");
        f.day = status.optString("session");
        f.flagA = Flags.country(f.a);
        f.flagB = Flags.country(f.b);
        f.state = status.getJSONObject("type").optString("state", "pre");
        f.note = status.optString("summary", status.getJSONObject("type").optString("detail"));
        f.won = "true".equals(a.optString("winner")) ? "a" : "true".equals(b.optString("winner")) ? "b" : "";
        f.start = utc(e.optString("date"));
        return f;
    }

    /**
     * Both sides' innings in playing order. ESPN lists every innings under both sides, marked
     * isBatting under the one that batted; the score text alone does not say who bats now.
     */
    private static String innings(JSONObject a, JSONObject b) {
        java.util.TreeMap<Integer, String> out = new java.util.TreeMap<>();
        for (JSONObject side : new JSONObject[] {a, b}) {
            JSONArray lines = side.optJSONArray("linescores");
            for (int i = 0; lines != null && i < lines.length(); i++) {
                JSONObject l = lines.optJSONObject(i);
                if (l == null || !l.optBoolean("isBatting")) continue;
                out.put(l.optInt("period"), new Innings(side == a, l.optInt("runs"), l.optInt("wickets"), l.optString("overs", "0"),
                        "declared".equals(l.optString("description")), l.optInt("isCurrent") == 1).pack());
            }
        }
        return android.text.TextUtils.join(";", out.values());
    }

    /** Followed WTA singles from ESPN's scoreboard, for days offset from today (null: today's live board). */
    private static List<Fixture> tennis(int[] days) {
        Map<String, Fixture> out = new LinkedHashMap<>();
        try {
            for (int d : days == null ? new int[] {0} : days) {
                String url = ESPN + "tennis/wta/scoreboard" + (days == null ? "" : "?dates=" + ymd(d));
                JSONArray events = new JSONObject(Net.get(url, null)).optJSONArray("events");
                for (int i = 0; events != null && i < events.length(); i++) {
                    JSONObject e = events.getJSONObject(i);
                    JSONArray groups = e.optJSONArray("groupings");
                    for (int g = 0; groups != null && g < groups.length(); g++) {
                        JSONObject group = groups.getJSONObject(g);
                        if (!group.optJSONObject("grouping").optString("displayName").contains("Singles")) continue;
                        JSONArray comps = group.getJSONArray("competitions");
                        for (int k = 0; k < comps.length(); k++) {
                            Fixture f = tennisMatch(comps.getJSONObject(k), e.optString("name"));
                            if (f != null && f.venue.isEmpty()) f.venue = venue(e.optJSONObject("venue"));
                            if (f != null) out.put(f.id, f);
                        }
                    }
                }
            }
            return new ArrayList<>(out.values());
        } catch (IOException | JSONException | NullPointerException e) {
            Log.w(TAG, "tennis: " + e.getMessage());
            return null;
        }
    }

    private static Fixture tennisMatch(JSONObject c, String tournament) throws JSONException {
        JSONArray cs = c.getJSONArray("competitors");
        if (cs.length() != 2) return null;
        int mine = -1;
        for (int i = 0; i < 2; i++) {
            JSONObject who = cs.getJSONObject(i).optJSONObject("athlete");
            if (who != null && follows(Taste.TENNIS, who.optString("displayName"))) mine = i;
        }
        if (mine < 0) return null;
        JSONObject a = cs.getJSONObject(mine), b = cs.getJSONObject(1 - mine);
        JSONObject type = c.getJSONObject("status").getJSONObject("type");
        Fixture f = new Fixture();
        f.id = "t" + c.getString("id");
        f.sport = TENNIS;
        f.event = tournament;
        JSONObject round = c.optJSONObject("round");
        f.stage = round == null ? "" : round.optString("displayName");
        f.venue = venue(c.optJSONObject("venue"));
        f.a = a.getJSONObject("athlete").optString("displayName");
        f.b = b.optJSONObject("athlete") == null ? "TBD" : b.getJSONObject("athlete").optString("displayName");
        f.aShort = surname(f.a);
        f.bShort = surname(f.b);
        f.flagA = nation(a);
        f.flagB = nation(b);
        f.scoreA = games(a);
        f.scoreB = games(b);
        f.state = type.optString("state", "pre");
        f.note = type.optString("description");
        f.won = a.optBoolean("winner") ? "a" : b.optBoolean("winner") ? "b" : "";
        f.start = utc(c.optString("date"));
        return f;
    }

    private static final Pattern NATION = Pattern.compile("/([a-z]{3})\\.png");

    /** A player's country, from the name of ESPN's flag picture. */
    private static String nation(JSONObject competitor) {
        JSONObject who = competitor.optJSONObject("athlete");
        JSONObject flag = who == null ? null : who.optJSONObject("flag");
        Matcher m = NATION.matcher(flag == null ? "" : flag.optString("href"));
        return m.find() ? m.group(1) : "";
    }

    /** Games per set, "6 3". */
    private static String games(JSONObject competitor) {
        JSONArray sets = competitor.optJSONArray("linescores");
        StringBuilder out = new StringBuilder();
        for (int i = 0; sets != null && i < sets.length(); i++) {
            if (out.length() > 0) out.append(' ');
            out.append(Math.round(sets.optJSONObject(i).optDouble("value")));
        }
        return out.toString();
    }

    /**
     * The rest of this season's calendar, and next season's once Jolpica publishes it: every
     * session for weekends within {@link #F1_SESSIONS_MS}, the race alone after that. Then Max's
     * last race result. Null on failure.
     */
    private static List<Fixture> f1(long now) {
        List<Fixture> out = new ArrayList<>();
        try {
            JSONArray races = f1Season("current");
            if (races.length() > 0) {
                JSONArray next = f1Season(String.valueOf(Integer.parseInt(races.getJSONObject(0).optString("season")) + 1));
                for (int i = 0; i < next.length(); i++) races.put(next.getJSONObject(i));
            }
            for (int i = 0; i < races.length(); i++) {
                JSONObject r = races.getJSONObject(i);
                long race = utc(r.optString("date") + "T" + r.optString("time", "12:00:00Z"));
                if (race + Countdown.length("Race") < now) continue;
                JSONObject circuit = r.getJSONObject("Circuit");
                JSONObject where = circuit.getJSONObject("Location");
                String place = where.optString("locality");
                boolean near = race - now < F1_SESSIONS_MS;
                for (String key : SESSIONS) {
                    if (!near && !"Race".equals(key)) continue;
                    JSONObject s = "Race".equals(key) ? r : r.optJSONObject(key);
                    if (s == null || !s.has("date")) continue;
                    Fixture f = new Fixture();
                    f.id = "f" + r.optString("season") + "-" + r.optString("round") + "-" + key;
                    f.sport = F1;
                    f.event = r.optString("raceName");
                    f.stage = Countdown.label(key);
                    f.a = Countdown.label(key);
                    f.b = place;
                    f.venue = circuit.optString("circuitName") + ", " + place + ", " + where.optString("country");
                    f.session = key;
                    f.round = r.optString("round");
                    f.start = utc(s.optString("date") + "T" + s.optString("time", "12:00:00Z"));
                    out.add(f);
                }
            }
            out.addAll(f1Results());
            return out;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "f1: " + e.getMessage());
            return null;
        }
    }

    /** One season's races; empty if Jolpica has none yet. */
    private static JSONArray f1Season(String season) throws IOException, JSONException {
        return new JSONObject(Net.get(JOLPICA + season + ".json?limit=40", null))
                .getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races");
    }

    /** The winners of this season's last {@link #F1_RESULTS} races, the latest with its podium. */
    private static List<Fixture> f1Results() throws IOException, JSONException {
        List<Fixture> out = new ArrayList<>();
        JSONArray races = new JSONObject(Net.get(JOLPICA + "current/results/1.json?limit=40", null))
                .getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races");
        for (int i = Math.max(0, races.length() - F1_RESULTS); i < races.length(); i++) {
            JSONObject r = races.getJSONObject(i);
            JSONObject win = r.getJSONArray("Results").getJSONObject(0), driver = win.getJSONObject("Driver");
            Fixture f = new Fixture();
            f.id = "f" + r.optString("season") + "-" + r.optString("round") + "-result";
            f.sport = F1;
            f.event = r.optString("raceName");
            f.stage = "Race result";
            f.round = r.optString("round");
            f.a = driver.optString("givenName") + " " + driver.optString("familyName");
            f.aShort = driver.optString("code");
            f.flagA = badge(win);
            f.venue = r.getJSONObject("Circuit").optString("circuitName");
            f.won = "a";
            f.state = "post";
            f.start = utc(r.optString("date") + "T" + r.optString("time", "12:00:00Z"));
            out.add(f);
        }
        if (out.isEmpty()) return out;
        JSONArray last = new JSONObject(Net.get(JOLPICA + "current/last/results.json?limit=30", null))
                .getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races");
        if (last.length() > 0) {
            JSONArray top = last.getJSONObject(0).getJSONArray("Results");
            StringBuilder podium = new StringBuilder(), drivers = new StringBuilder();
            for (int i = 0; i < top.length(); i++) {
                JSONObject x = top.getJSONObject(i), who = x.getJSONObject("Driver");
                if (i > 0) drivers.append(';');
                drivers.append(who.optString("familyName")).append('|').append(who.optString("code")).append('|').append(badge(x));
                if (i == 0 || i > 2) continue;
                JSONObject time = x.optJSONObject("Time");
                if (podium.length() > 0) podium.append(';');
                podium.append(x.getJSONObject("Driver").optString("familyName")).append('|')
                        .append(time != null ? time.optString("time") : x.optString("status"))
                        .append('|').append(badge(x));
            }
            out.get(out.size() - 1).podium = podium.toString();
            out.get(out.size() - 1).drivers = drivers.toString();
        }
        return out;
    }

    /** A result's number badge. */
    private static String badge(JSONObject result) {
        JSONObject team = result.optJSONObject("Constructor");
        return Flags.driver(result.optString("number"), team == null ? "" : team.optString("constructorId"));
    }

    /** The running order of the F1 session that is on, from ESPN. Returns whether it changed. */
    private static boolean f1Live(Context c) {
        Data d = load(c);
        Fixture on = null;
        String drivers = "";
        for (Fixture f : d.fixtures) {
            if (!f.session.isEmpty() && f.live()) on = f;
            if (!f.drivers.isEmpty()) drivers = f.drivers;
        }
        if (on == null) return false;
        String top = "", lap = "";
        try {
            JSONArray events = new JSONObject(Net.get(ESPN + "racing/f1/scoreboard", null)).optJSONArray("events");
            for (int i = 0; events != null && i < events.length(); i++) {
                JSONArray comps = events.getJSONObject(i).optJSONArray("competitions");
                for (int k = 0; comps != null && k < comps.length(); k++) {
                    JSONObject x = comps.getJSONObject(k);
                    JSONObject status = x.optJSONObject("status");
                    if (status == null || Math.abs(utc(x.optString("date")) - on.start) > HOUR) continue;
                    JSONObject type = status.optJSONObject("type");
                    String state = type == null ? "" : type.optString("state");
                    if ("pre".equals(state)) continue;
                    top = order(x.optJSONArray("competitors"), drivers);
                    boolean race = "Race".equals(on.session) || "Sprint".equals(on.session);
                    lap = "post".equals(state) ? "Finished" : race && status.optInt("period") > 0 ? "Lap " + status.optInt("period") : "";
                }
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "f1 live: " + e.getMessage());
            return false;
        }
        synchronized (Sports.class) {
            d = load(c);
            for (Fixture f : d.fixtures) {
                if (!f.id.equals(on.id) || (f.top.equals(top) && f.lap.equals(lap))) continue;
                f.top = top;
                f.lap = lap;
                save(c, d);
                changed();
                return true;
            }
        }
        return false;
    }

    /** The first three of a running order, "f1:3:red_bull|VER;...". ESPN gives names, so {@code drivers} supplies the rest. */
    private static String order(JSONArray all, String drivers) {
        String[] out = new String[3];
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject x = all.optJSONObject(i);
            JSONObject who = x == null ? null : x.optJSONObject("athlete");
            int place = x == null ? 0 : x.optInt("order");
            if (who == null || place < 1 || place > 3) continue;
            String name = who.optString("displayName");
            out[place - 1] = "|" + surname(name).toUpperCase(Locale.US);
            for (String driver : drivers.split(";")) {
                String[] p = driver.split("\\|");
                if (p.length == 3 && plain(name).contains(plain(p[0]))) out[place - 1] = p[2] + "|" + p[1];
            }
        }
        return out[0] == null || out[1] == null || out[2] == null ? "" : out[0] + ";" + out[1] + ";" + out[2];
    }

    /** Lower case without accents: "Pérez" and "Perez" are the same driver. */
    private static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.US);
    }

    /** "Bay Oval, Mount Maunganui": ESPN's venue name, with its city when the name lacks it. */
    private static String venue(JSONObject v) {
        if (v == null) return "";
        String name = v.optString("fullName");
        JSONObject address = v.optJSONObject("address");
        String city = address == null ? "" : address.optString("city");
        return city.isEmpty() || name.contains(city) ? name : name + ", " + city;
    }

    private static boolean follows(String[] names, String name) {
        for (String n : names) if (n.equalsIgnoreCase(name)) return true;
        return false;
    }

    // ---- files ----

    private static File file(Context c) {
        return new File(c.getFilesDir(), "sports.json");
    }

    private static Data read(File f) {
        List<Fixture> fixtures = new ArrayList<>();
        long at = 0;
        if (f.isFile()) {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                int n = 0;
                for (int k; n < buf.length && (k = in.read(buf, n, buf.length - n)) > 0; ) n += k;
                JSONObject j = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
                at = j.optLong("at");
                JSONArray fx = j.optJSONArray("fixtures");
                for (int i = 0; fx != null && i < fx.length(); i++) fixtures.add(Fixture.of(fx.getJSONObject(i)));
            } catch (IOException | JSONException e) {
                Log.w(TAG, "read: " + e.getMessage());
            }
        }
        return new Data(fixtures, at);
    }

    /** Writes to a temp file, then renames, so a crash never leaves half a file. */
    private static synchronized void save(Context c, Data d) {
        cached = d;
        try {
            JSONArray fx = new JSONArray();
            for (Fixture f : d.fixtures) fx.put(f.json());
            String json = new JSONObject().put("at", d.at).put("fixtures", fx).toString();
            File f = file(c), tmp = new File(f.getPath() + ".part");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) Log.w(TAG, "could not save " + f);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "save: " + e.getMessage());
        }
    }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    /** Today plus {@code days}, as ESPN's yyyyMMdd. */
    private static String ymd(int days) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, days);
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.getTime());
    }

    /** ESPN's "2026-10-23T08:30Z" or Jolpica's "2026-10-23T08:30:00Z"; 0 if neither. */
    private static long utc(String s) {
        for (String p : new String[] {"yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm'Z'"}) {
            SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            try {
                return f.parse(s).getTime();
            } catch (ParseException ignored) {
            }
        }
        return 0;
    }
}
