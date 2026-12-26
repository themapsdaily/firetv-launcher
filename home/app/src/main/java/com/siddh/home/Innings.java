package com.siddh.home;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A cricket match's innings and the words the score chip needs from them. Plain Java with no
 * Android in it, so it is unit tested against real scores (InningsTest).
 *
 * Stored in a fixture as one string, in playing order: "a,379,10,112.5,,0;b,480,10,168.2,,0;..."
 * (side, runs, wickets, overs, "d" for declared, 1 while in progress).
 */
final class Innings {
    final boolean a;
    final int runs, wickets;
    final String overs;
    final boolean declared, current;

    Innings(boolean a, int runs, int wickets, String overs, boolean declared, boolean current) {
        this.a = a;
        this.runs = runs;
        this.wickets = wickets;
        this.overs = overs;
        this.declared = declared;
        this.current = current;
    }

    private static final Pattern LIMIT = Pattern.compile("/(\\d+) ov"), TARGET = Pattern.compile("target (\\d+)");

    static List<Innings> parse(String s) {
        List<Innings> out = new ArrayList<>();
        for (String part : s.split(";")) {
            String[] p = part.split(",", -1);
            if (p.length < 6) continue;
            out.add(new Innings("a".equals(p[0]), num(p[1]), num(p[2]), p[3], "d".equals(p[4]), "1".equals(p[5])));
        }
        return out;
    }

    String pack() {
        return (a ? "a" : "b") + "," + runs + "," + wickets + "," + overs + "," + (declared ? "d" : "") + "," + (current ? 1 : 0);
    }

    /** "307/6d", "480", "81/3". */
    String score() {
        return runs + (wickets >= 10 ? "" : "/" + wickets) + (declared ? "d" : "");
    }

    /** "40.2", or "40" for a full over. */
    String overs() {
        return overs.endsWith(".0") ? overs.substring(0, overs.length() - 2) : overs;
    }

    /** Balls bowled: "39.4" is 238. */
    static int balls(String overs) {
        String[] p = overs.split("\\.");
        return num(p[0]) * 6 + (p.length > 1 ? num(p[1]) : 0);
    }

    /** The side batting now: the innings in progress, else the last one played. Null before the start. */
    static Innings batting(List<Innings> all) {
        for (Innings i : all) if (i.current) return i;
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    /** One side's score: "379 & 307/6d", or "" if it has not batted. */
    static String side(List<Innings> all, boolean a) {
        StringBuilder out = new StringBuilder();
        for (Innings i : all) if (i.a == a) out.append(out.length() > 0 ? " & " : "").append(i.score());
        return out.toString();
    }

    private static int total(List<Innings> all, boolean a) {
        int n = 0;
        for (Innings i : all) if (i.a == a) n += i.runs;
        return n;
    }

    /**
     * Where the match stands, in a few words. {@code feed} is the batting side's score line from
     * ESPN, which carries the over limit and target ("301 (39.4/50 ov, target 398)"); {@code
     * phase} is its status ("Stumps", "Tea", "Live"); {@code day} is "Day 3" in a Test.
     */
    static String status(List<Innings> all, boolean test, String feed, String phase, String day, String aName, String bName) {
        Innings now = batting(all);
        String state = "";
        if (now != null) {
            String bat = now.a ? aName : bName;
            Matcher t = TARGET.matcher(feed), l = LIMIT.matcher(feed);
            int target = t.find() ? num(t.group(1)) : 0;
            if (test) {
                int lead = total(all, now.a) - total(all, !now.a);
                if (all.size() >= 4 || target > 0) {
                    int need = target > 0 ? target - now.runs : 1 - lead;
                    state = need > 0 ? bat + " need " + need + ", " + left(now) : "";
                } else if (all.size() > 1) {
                    state = lead == 0 ? "Scores level" : bat + (lead > 0 ? " lead by " + lead : " trail by " + -lead);
                }
            } else if (target > 0) {
                int need = target - now.runs;
                int balls = l.find() ? num(l.group(1)) * 6 - balls(now.overs) : 0;
                if (need > 0) state = bat + " need " + need + (balls > 0 ? " off " + balls : "");
            } else if (balls(now.overs) >= 6) {
                state = "Run rate " + String.format(java.util.Locale.US, "%.1f", now.runs * 6.0 / balls(now.overs));
            }
        }
        String pause = pause(phase);
        String when = day.isEmpty() || !test ? pause : pause.isEmpty() ? day : day + ", " + pause.toLowerCase(java.util.Locale.US);
        if (when.isEmpty()) return state;
        return state.isEmpty() ? when : when + ". " + state;
    }

    private static String left(Innings i) {
        int n = 10 - i.wickets;
        return n + (n == 1 ? " wicket left" : " wickets left");
    }

    /** ESPN's status when play is held up ("Tea", "Rain", "Innings break"), or "" while it is on. */
    static String pause(String phase) {
        return phase.isEmpty() || phase.matches("(?i)live|in progress|scheduled|result|play in progress") ? "" : phase;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
