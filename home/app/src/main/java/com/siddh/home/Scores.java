package com.siddh.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The score chip in the top-left corner, over Home and every other app (ROADMAP sections 5 and 6),
 * and the polling behind it.
 *
 * It lives in {@link Guard}, the accessibility service that is always bound. Guard's
 * TYPE_ACCESSIBILITY_OVERLAY windows need no "display over other apps" permission, never take
 * remote focus, and Guard's window events say which app is in front, so FanCode is left alone
 * during F1. Nothing on screen is read.
 *
 * What it shows, in order: a followed match ({@link Sports#headline}), else the F1 session
 * ({@link Countdown}, then its first three drivers), else nothing. It opens for a few seconds with
 * both sides, their flags and where the match stands, then shrinks to one faint line. It opens
 * again only when something happened ({@link Sports.Fixture#moment}): a wicket, a break, a set, a
 * result. Runs just change the small line.
 *
 * The remote's menu button (three lines) closes it, on Home and over any app: that match or session
 * stays away until it ends, others still show ({@link #CLOSED}). Guard filters key events for this and passes every other key, and menu while the pill is
 * hidden, through untouched.
 *
 * Network only when there is a reason: fixtures once a day, live scores only inside a window
 * around a followed match ({@link Sports#pollable}). The F1 countdown is worked out on the stick.
 *
 * Settings: the "Live score pill" switch in Home's quick panel, or as Home launch extras
 * {@code --ez scores false} turns it off;
 * {@code --es scores_hide <pkg,pkg>} keeps it off over those apps;
 * {@code --es f1_sessions Race,Qualifying} limits the countdown to those sessions.
 */
final class Scores {
    private static final String FANCODE = "com.fancode.tv";
    private static final long LIVE_TICK_MS = 15_000, IDLE_TICK_MS = 60_000;
    private static final long OPEN_MS = 6000;
    /** The small line's strength: readable when looked at, easy to ignore over a film. */
    private static final float DIM = 0.7f;
    /** Setting: what was closed with the menu button. Turning the chip off and on again empties it. */
    static final String CLOSED = "scores.closed";
    private static final int TEXT = 0xFFF4F5F7, SOFT = 0xFFB4BAC4;

    private final Context c;
    private final float s;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final WindowManager wm;
    private final LinearLayout pill;
    private final Map<String, Long> polled = new HashMap<>();
    private volatile boolean fetching;
    private String front = "", frontClass = "";
    /** The moment last opened for, and what is drawn now, so an unchanged chip is left alone. */
    private String lastMoment = "", drawn = "";
    private boolean open;
    /** What is on the chip, as {@link Sports.Fixture#closeKey} has it. */
    private String showing = "";
    private boolean menuDown;

    private final Runnable tick = this::tick;
    private final Runnable shrink = this::shrink;

    Scores(Context service) {
        c = service;
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        s = Math.max(dm.widthPixels, dm.heightPixels) / 1920f;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);

        pill = new LinearLayout(c);
        pill.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(14));
        bg.setColor(0xF70A0B0D);     // nearly solid: open, it can lie over a title
        bg.setStroke(Math.max(1, px(1)), 0x1AFFFFFF);
        pill.setBackground(bg);
        pill.setVisibility(View.GONE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // Tucked into the corner, clear of titles and subtitles.
        lp.x = px(24);
        lp.y = px(20);
        lp.windowAnimations = 0;
        wm.addView(pill, lp);
    }

    private int px(float v) {
        return Math.round(v * s);
    }

    void start() {
        ui.post(tick);
    }

    void stop() {
        ui.removeCallbacksAndMessages(null);
        net.shutdownNow();
        try {
            wm.removeView(pill);
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** The app in front changed (Guard's window events). */
    void foreground(String pkg, String cls) {
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) return;
        front = pkg;
        frontClass = cls;
        render();
    }

    /** A remote key, from Guard's key filter. Returns true to keep it from the app in front. */
    boolean key(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_MENU) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() > 0) return menuDown;
            menuDown = pill.getVisibility() == View.VISIBLE && !showing.isEmpty();
            if (menuDown) {
                final String key = showing;
                ui.post(() -> close(key));
            }
            return menuDown;
        }
        boolean mine = menuDown;
        menuDown = false;
        return mine;
    }

    private void close(String key) {
        // Only what could still come back is worth remembering.
        Set<String> keep = new HashSet<>();
        Set<String> had = closed();
        for (Sports.Fixture f : Sports.load(c).fixtures) if (had.contains(f.closeKey())) keep.add(f.closeKey());
        keep.add(key);
        Apps.prefs(c).edit().putStringSet(CLOSED, keep).apply();
        render();
    }

    private Set<String> closed() {
        return Apps.prefs(c).getStringSet(CLOSED, java.util.Collections.<String>emptySet());
    }

    /** Anything new: fetch what is due, redraw, and come back when something can change. */
    private void tick() {
        ui.removeCallbacks(tick);
        fetch(System.currentTimeMillis());
        ui.postDelayed(tick, render());
    }

    private void fetch(long now) {
        if (fetching) return;
        Sports.Data d = Sports.load(c);
        final boolean daily = Sports.stale(d, now);
        final List<String> due = new ArrayList<>();
        for (Map.Entry<String, Long> e : Sports.pollable(d, now).entrySet()) {
            String sport = e.getKey();
            // The F1 order is only for the chip, and FanCode shows it anyway.
            if (Sports.F1.equals(sport) && (!wanted() || FANCODE.equals(front))) continue;
            Long at = polled.get(sport);
            if (at == null || now - at >= e.getValue() - 1000) {
                due.add(sport);
                polled.put(sport, now);
            }
        }
        if (!daily && due.isEmpty()) return;
        fetching = true;
        net.execute(() -> {
            try {
                if (daily) Sports.daily(c);
                for (String sport : due) Sports.live(c, sport);
            } finally {
                fetching = false;
                ui.post(this::render);
            }
        });
    }

    /** Shows what matters now; returns how soon to look again. */
    private long render() {
        long now = System.currentTimeMillis();
        Sports.Data d = Sports.load(c);
        long next = Sports.pollable(d, now).isEmpty() ? IDLE_TICK_MS : LIVE_TICK_MS;
        if (!wanted()) {
            hide();
            return next;
        }
        final Sports.Fixture f = Sports.headline(d, now, closed());
        if (f != null) {
            showing = f.closeKey();
            show(f.moment(), f.change(), small -> match(f, small));
            return next;
        }
        Countdown.State cd = Countdown.at(Sports.sessions(c, d), now, FANCODE.equals(front));
        if (cd.kind == Countdown.Kind.HIDDEN) {
            hide();
        } else {
            final Sports.Fixture on = session(d, cd.session.start);
            showing = on != null ? on.closeKey() : Sports.F1 + cd.session.start;
            if (closed().contains(showing)) {
                hide();
                return next;
            }
            boolean order = cd.kind == Countdown.Kind.UNDERWAY && on != null && !on.top.isEmpty();
            // Opened for a new stage, not for every tick of the clock.
            show(cd.kind + cd.session.name + cd.session.start + (order ? on.lap.equals("Finished") : ""),
                    order ? on.top + on.lap : cd.text, small -> {
                        if (order) order(on, small);
                        else countdown(cd.text, cd.kind == Countdown.Kind.UNDERWAY);
                    });
        }
        return Math.max(100, Math.min(next, cd.next));
    }

    private boolean wanted() {
        SharedPreferences p = Apps.prefs(c);
        if (p.getBoolean("scores.off", false)) return false;
        // The Sports view shows it all already.
        if (c.getPackageName().equals(front) && frontClass.endsWith(".Scoreboard")) return false;
        for (String pkg : p.getString("scores.hide", "").split(",")) {
            if (!pkg.trim().isEmpty() && pkg.trim().equals(front)) return false;
        }
        return true;
    }

    private static Sports.Fixture session(Sports.Data d, long start) {
        for (Sports.Fixture f : d.fixtures) if (!f.session.isEmpty() && f.start == start) return f;
        return null;
    }

    private interface Content {
        void draw(boolean small);
    }

    /**
     * Puts {@code content} on the chip. A new {@code moment} opens it; otherwise it is only redrawn,
     * at the size it has, when {@code words} differ from what is there.
     */
    private void show(String moment, String words, Content content) {
        boolean appearing = pill.getVisibility() != View.VISIBLE;
        if (appearing || !moment.equals(lastMoment)) {
            lastMoment = moment;
            open = true;
            ui.removeCallbacks(shrink);
            ui.postDelayed(shrink, OPEN_MS);
        }
        String now = open + words;
        if (!appearing && now.equals(drawn)) return;
        drawn = now;
        pill.removeAllViews();
        pill.setPadding(px(open ? 18 : 12), px(open ? 14 : 7), px(open ? 18 : 12), px(open ? 14 : 7));
        content.draw(!open);
        if (open) level();
        if (appearing) {
            pill.setAlpha(0f);
            pill.setVisibility(View.VISIBLE);
        }
        pill.animate().cancel();
        pill.animate().alpha(open ? 1f : DIM).setDuration(open ? 250 : 500).start();
    }

    /** Makes every line as wide as the widest, so the scores line up on the right and nothing is cut. */
    private void level() {
        int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), widest = 0;
        for (int i = 0; i < pill.getChildCount(); i++) {
            pill.getChildAt(i).measure(any, any);
            widest = Math.max(widest, pill.getChildAt(i).getMeasuredWidth());
        }
        for (int i = 0; i < pill.getChildCount(); i++) pill.getChildAt(i).getLayoutParams().width = widest;
    }

    private void shrink() {
        open = false;
        render();
    }

    private void hide() {
        ui.removeCallbacks(shrink);
        lastMoment = drawn = "";
        if (pill.getVisibility() == View.VISIBLE) {
            pill.animate().cancel();
            pill.setVisibility(View.GONE);
        }
    }

    // ---- what the chip draws ----

    private TextView words(String s, float size, int weight, int colour) {
        TextView t = new TextView(c);
        t.setTextColor(colour);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTypeface(Fonts.outfit(c, weight));
        t.setFontFeatureSettings("tnum");     // digits of one width, so nothing shuffles as they change
        t.setIncludeFontPadding(false);
        t.setSingleLine();
        t.setText(s);
        return t;
    }

    private LinearLayout line() {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private static void add(LinearLayout to, View v, int left) {
        ViewGroup.LayoutParams had = v.getLayoutParams();
        LinearLayout.LayoutParams p = had == null ? new LinearLayout.LayoutParams(-2, -2) : new LinearLayout.LayoutParams(had.width, had.height);
        p.leftMargin = left;
        to.addView(v, p);
    }

    /** A flag or driver number, or {@code letters} where there is neither. */
    private View badge(String key, String letters, float h, int colour) {
        Drawable d = Flags.badge(c, key);
        if (d == null) return words(letters, h * 0.85f, 600, colour);
        View v = new View(c);
        v.setBackground(d);
        v.setLayoutParams(new ViewGroup.LayoutParams(px(h * 4 / 3), px(h)));
        return v;
    }

    /** Open: a row for each side, then where the match stands. Small: both flags and scores on one line. */
    private void match(Sports.Fixture f, boolean small) {
        boolean tennis = Sports.TENNIS.equals(f.sport);
        List<Innings> all = Innings.parse(f.innings);
        Innings bat = f.live() ? Innings.batting(all) : null;
        LinearLayout one = line();
        for (int i = 0; i < 2; i++) {
            boolean a = i == 0;
            String name = a ? f.a : f.b, key = a ? f.flagA : f.flagB;
            String code = tennis ? Sports.surname(name) : Sports.shortCode(a ? f.aShort : f.bShort, name);
            // Bright: who is batting, or who won. Tennis stays level while it is on.
            boolean bright = f.done() ? f.won.isEmpty() || "a".equals(f.won) == a : bat == null || bat.a == a;
            int colour = bright ? TEXT : SOFT;
            String score = tennis ? "" : Innings.side(all, a);
            if (small) {
                if (tennis) {
                    // Flag, name, sets, name, flag. Sets already played step back behind the one being played.
                    TextView who = words(Sports.playerCode(name), 21, 600, colour);
                    if (a) {
                        add(one, badge(key, "", 18, colour), 0);
                        add(one, who, px(9));
                        String[] sets = f.sets().split(" ");
                        for (int k = 0; k < sets.length; k++) {
                            boolean past = f.live() && k < sets.length - 1;
                            add(one, words(sets[k], 21, 600, past ? SOFT : TEXT), px(16));
                        }
                    } else {
                        add(one, who, px(16));
                        add(one, badge(key, "", 18, colour), px(9));
                    }
                } else {
                    if (!a) add(one, words("", 1, 400, 0), px(16));
                    add(one, badge(key, code, 18, colour), 0);
                    if (!score.isEmpty()) add(one, words(score, 21, 600, colour), px(9));
                    if (bat != null && bat.a == a) add(one, words(bat.overs() + " ov", 18, 500, SOFT), px(8));
                }
                continue;
            }
            LinearLayout r = line();
            add(r, badge(key, tennis ? "" : code, 27, colour), 0);
            // A side with no flag already shows its letters there.
            if (tennis || !key.isEmpty()) add(r, words(code, 25, 600, colour), px(12));
            r.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            if (tennis) {
                String[] mine = (a ? f.scoreA : f.scoreB).trim().split(" "), theirs = (a ? f.scoreB : f.scoreA).trim().split(" ");
                for (int k = 0; k < mine.length && !mine[k].isEmpty(); k++) {
                    boolean ahead = k >= theirs.length || mine[k].compareTo(theirs[k]) >= 0;
                    TextView g = words(mine[k], 27, 600, ahead ? TEXT : SOFT);
                    g.setGravity(Gravity.CENTER);
                    g.setLayoutParams(new ViewGroup.LayoutParams(px(26), -2));
                    add(r, g, px(k == 0 ? 28 : 6));
                }
            } else {
                if (bat != null && bat.a == a) add(r, words(bat.overs() + " ov", 20, 500, SOFT), px(28));
                add(r, words(score, 27, 600, colour), px(bat != null && bat.a == a ? 12 : 28));
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
            p.topMargin = a ? 0 : px(9);
            pill.addView(r, p);
        }
        if (small) {
            pill.addView(one);
            return;
        }
        String status = Sports.status(f);
        if (!status.isEmpty()) under(status);
    }

    private void under(String status) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.topMargin = px(11);
        pill.addView(words(status, 20, 500, 0xFFC9CED6), p);
    }

    private void countdown(String text, boolean on) {
        LinearLayout l = line();
        View dot = new View(c);
        GradientDrawable round = new GradientDrawable();
        round.setShape(GradientDrawable.OVAL);
        round.setColor(Sports.colour(Sports.F1));
        // A session that is on gets a solid dot; a countdown a faint one.
        round.setAlpha(on ? 255 : 110);
        dot.setBackground(round);
        dot.setLayoutParams(new ViewGroup.LayoutParams(px(9), px(9)));
        add(l, dot, 0);
        add(l, words(text, 21, 600, TEXT), px(10));
        pill.addView(l);
    }

    /** The first three cars: number and name when open, numbers alone when small. */
    private void order(Sports.Fixture f, boolean small) {
        LinearLayout l = line();
        for (String place : f.top.split(";")) {
            String[] p = place.split("\\|", -1);
            String name = p.length > 1 ? p[1] : "";
            add(l, badge(p[0], small ? name : "", small ? 18 : 27, TEXT), l.getChildCount() == 0 ? 0 : px(small ? 7 : 20));
            if (!small) add(l, words(name, 25, 600, TEXT), px(9));
        }
        if (small && !f.lap.isEmpty()) add(l, words(f.lap, 21, 600, TEXT), px(12));
        pill.addView(l);
        if (!small) under(f.lap.isEmpty() ? f.stage : f.stage + ", " + f.lap.toLowerCase(java.util.Locale.US));
    }
}
