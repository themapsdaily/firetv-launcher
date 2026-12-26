package com.siddh.home;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.media.MediaPlayer;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home screen: a full-screen shelf for the focused app, a greeting, the clock, and a dock of
 * app tiles. Down opens all apps, Up a quick panel, and holding OK an app's options ({@link Panel}).
 *
 * Focus is tracked here rather than through Android's focus system, so every move is one index
 * change and one animation, which keeps the remote responsive on a slow Fire TV Stick.
 */
public final class Home extends Activity {
    /** The current background tint, for Guard's cover window. */
    static volatile int lastTint = 0xFF0E0F13;

    private static final String NAME = "Siddharth";
    static final int COLS = 5;
    private static final long SHELF_DELAY_MS = 140;
    private static final long PACKAGES_SETTLE_MS = 700;
    private static final long LINE_EVERY_MS = 6000;
    private static final long AWAY_GREETING_MS = 15 * 60_000;
    /** YouTube has no artwork to show, so its shelf is the greeting. */
    private static final String YOUTUBE = "com.amazon.firetv.youtube";
    /** macOS-style dock magnification by distance from the focused tile. */
    private static final float[] MAGNIFY = {1.5f, 1.2f, 1.06f};
    private static final long MAGNIFY_MS = 260;
    /** The title block and the greeting end here, above the dock, in design pixels. */
    private static final int TITLE_BOTTOM = 616;
    /** All apps: tiles this much larger than in the dock, from this corner, this many rows before it scrolls. */
    private static final float ALL_SCALE = 1.156f;
    private static final int ALL_LEFT = 100, ALL_TOP = 190, ALL_ROWS = 3;
    /** The sleep timer's choices, in minutes. */
    private static final int[] SLEEP = {0, 15, 30, 45, 60, 90};
    /** Status-bar tile size, in design pixels. */
    private static final int TILE = 64;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Greeting words = new Greeting();
    private float s;
    private int W, H;
    private Gallery gallery;
    private SurfaceView video;
    private boolean surfaceReady;
    private MediaPlayer player;
    private File playing;
    private Grid grid;
    private Panel panel;
    private LinearLayout titles, hello, top, dots;
    private TextView overline, title, detail, helloLine, helloHead, weatherPill, allTitle, hint;
    private ImageView logo;

    private List<Apps.App> apps = new ArrayList<>();
    private int focus;
    /** An app is being moved: left and right carry it along. */
    private boolean moving;
    private boolean greeting;
    private boolean selectHeld, selectLong;
    private float dockPad, glassLeft, glassRight;
    private float[] dockScale = new float[0], dockShift = new float[0];
    private ValueAnimator magnifier;
    private long pausedAt;
    private int tint = lastTint;
    private ValueAnimator tintAnim;
    private String shelfKey;

    private final Runnable updateShelf = this::updateShelf;
    private final Runnable nextLine = this::nextLine;
    private final Runnable packagesChanged = this::packagesChanged;
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // An update is a removal and an addition; an install can send several changes. Wait for
            // the last, so an updating app doesn't drop off the dock and take the focus with it.
            boolean updating = Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction())
                    && i.getBooleanExtra(Intent.EXTRA_REPLACING, false);
            if (updating) return;
            ui.removeCallbacks(packagesChanged);
            ui.postDelayed(packagesChanged, PACKAGES_SETTLE_MS);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        W = Math.max(dm.widthPixels, dm.heightPixels);
        H = Math.min(dm.widthPixels, dm.heightPixels);
        s = W / 1920f;
        rememberConfig(getIntent());
        setContentView(build());
        reload();
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packages, f);
        updateGreeting();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        ui.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        gallery.release();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Guard.arrived(this);
        Watcher.onChange = () -> {
            shelfKey = null;
            updateShelf();
        };
        gallery.start();
        updateShelf();      // its pictures were dropped in onStop
        showWeather();
        final List<Apps.App> dock = new ArrayList<>(apps);
        worker.execute(() -> Tidy.maybe(this, dock));
        Feed.refresh(this, () -> ui.post(() -> {
            shelfKey = null;
            updateShelf();
            showWeather();
        }));
        // Back after a while: a fresh greeting.
        if (greeting && pausedAt > 0 && SystemClock.uptimeMillis() - pausedAt > AWAY_GREETING_MS) showGreeting();
    }

    @Override
    public void onEnterAnimationComplete() {
        Guard.shown();
    }

    @Override
    protected void onPause() {
        super.onPause();
        panel.close(false);
        stopMoving();
        Watcher.onChange = null;
        gallery.stop();
        stopVideo();
        shelfKey = null;    // so onResume restarts the clip
        pausedAt = SystemClock.uptimeMillis();
        ui.removeCallbacks(nextLine);
    }

    @Override
    protected void onStop() {
        super.onStop();
        gallery.clear();
        // After the last frame has gone, so nothing refills the caches straight away.
        getWindow().getDecorView().postDelayed(Tidy::gpu, 1000);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) gallery.clear();
    }

    /** HOME pressed while already home: back to the dock. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        rememberConfig(intent);
        closePanel();
        stopMoving();
        if (row() > 0) move(focus % COLS, 0, -1);
    }

    @Override
    public void onBackPressed() {
        if (panel.isOpen()) {
            if (!panel.back()) closePanel();
        } else if (moving) stopMoving();
        else if (row() > 0) move(focus % COLS, 0, -1);
        // On the dock BACK does nothing: this is home.
    }

    /**
     * Settings arrive as launch extras, e.g. from install.sh:
     * {@code am start -n com.siddh.home/.Home --es name Sid --es city Pune --es tmdb <key>}.
     * The score pill's settings are described in {@link Scores}, the volume control's in {@link Volume}.
     */
    private void rememberConfig(Intent i) {
        if (i == null) return;
        android.content.SharedPreferences.Editor sp = Apps.prefs(this).edit();
        if (i.hasExtra("scores")) sp.putBoolean("scores.off", !i.getBooleanExtra("scores", true));
        if (i.hasExtra("scores_hide")) sp.putString("scores.hide", i.getStringExtra("scores_hide"));
        if (i.hasExtra("f1_sessions")) sp.putString("f1.sessions", i.getStringExtra("f1_sessions"));
        if (i.hasExtra("volume")) sp.putBoolean("volume.off", !i.getBooleanExtra("volume", true));
        if (i.hasExtra("volume_half_db")) {
            try {
                sp.putFloat("volume.half_db", Math.abs(Float.parseFloat(i.getStringExtra("volume_half_db"))));
            } catch (NumberFormatException | NullPointerException ignored) {
            }
        }
        sp.apply();
        String n = i.getStringExtra("name"), key = i.getStringExtra("tmdb"), city = i.getStringExtra("city");
        if (!TextUtils.isEmpty(n)) Apps.prefs(this).edit().putString("name", n.trim()).apply();
        String client = i.getStringExtra("gw_client"), refresh = i.getStringExtra("gw_refresh");
        if (!TextUtils.isEmpty(client) && !TextUtils.isEmpty(refresh)) {
            GoodWatch.connect(this, client, refresh);
            Feed.invalidate(this);
        }
        if (i.getBooleanExtra("refresh", false)) {
            Feed.invalidate(this);
            worker.execute(() -> Sports.invalidate(this));
        }
        if (!TextUtils.isEmpty(key) && !key.trim().equals(Apps.prefs(this).getString("tmdb", ""))) {
            Apps.prefs(this).edit().putString("tmdb", key.trim()).apply();
            Feed.invalidate(this);
        }
        if (!TextUtils.isEmpty(city) && !city.trim().equalsIgnoreCase(Feed.city(this))) {
            worker.execute(() -> {
                if (Feed.setCity(this, city.trim())) Feed.refresh(this, () -> ui.post(this::showWeather));
            });
        }
    }

    private String name() {
        return Apps.prefs(this).getString("name", NAME);
    }

    // ---- layout ----

    private int px(float v) {
        return Math.round(v * s);
    }

    private TextView text(float size, int weight) {
        TextView t = new TextView(this);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTypeface(Fonts.outfit(this, weight));
        t.setShadowLayer(px(12), 0, px(2), 0x80000000);
        t.setIncludeFontPadding(false);
        return t;
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);

        // A clip plays here, under the gallery, for apps that have one (FanCode's F1 video). A
        // SurfaceView goes straight to the display's video plane; the gallery stays transparent
        // over it while it plays.
        video = new SurfaceView(this);
        video.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (playing != null && player == null) startPlayer(playing, holder);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {}

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                releasePlayer();
            }
        });
        root.addView(video, new FrameLayout.LayoutParams(-1, -1));
        gallery = new Gallery(this);
        gallery.setListener(this::onSlide);
        // A soft shade where the title logo sits, so a red logo on dark art (Inception) still reads.
        gallery.setSpot(px(100) + W * 0.17f, H * 0.45f, W * 0.36f, 0.65f);
        root.addView(gallery, new FrameLayout.LayoutParams(-1, -1));

        // Title block: why it is here ("On your watchlist"), the title or its logo, a line of facts,
        // and which slide this is. It grows upwards from just above the dock.
        titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        overline = text(28, 600);
        overline.setTextColor(0xFFF0D9BF);
        title = text(104, 700);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLetterSpacing(-0.02f);
        title.setLineSpacing(0, 0.95f);
        detail = text(30, 500);
        detail.setTextColor(0xFFE6E8EC);
        detail.setMaxLines(3);
        detail.setLineSpacing(px(8), 1f);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        logo = new ImageView(this);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setMaxWidth(Math.round(W * 0.34f));
        logo.setMaxHeight(Math.round(H * 0.2f));
        logo.setVisibility(View.GONE);
        dots = new LinearLayout(this);
        titles.addView(overline);
        titles.addView(logo, margins(-2, -2, 0, px(20), 0, 0));
        titles.addView(title, margins(-2, -2, 0, px(16), 0, 0));
        titles.addView(detail, margins(-2, -2, 0, px(18), 0, 0));
        titles.addView(dots, margins(-2, px(10), 0, px(26), 0, 0));
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(px(900), -2, Gravity.BOTTOM);
        tl.leftMargin = px(100);
        tl.bottomMargin = H - px(TITLE_BOTTOM);
        root.addView(titles, tl);

        // Greeting, same place; replaces the title block while it shows.
        hello = new LinearLayout(this);
        hello.setOrientation(LinearLayout.VERTICAL);
        helloHead = text(96, 700);
        helloHead.setLetterSpacing(-0.02f);
        helloLine = text(42, 400);
        helloLine.setAlpha(0.9f);
        hello.addView(helloHead);
        hello.addView(helloLine, margins(-2, -2, 0, px(22), 0, 0));
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(Math.round(W * 0.6f), -2, Gravity.BOTTOM);
        hl.leftMargin = px(100);
        hl.bottomMargin = H - px(TITLE_BOTTOM);
        hello.setAlpha(0f);
        root.addView(hello, hl);

        allTitle = text(60, 600);
        allTitle.setText("All apps");
        allTitle.setAlpha(0f);
        FrameLayout.LayoutParams al = new FrameLayout.LayoutParams(-2, -2);
        al.leftMargin = px(ALL_LEFT);
        al.topMargin = px(60);
        root.addView(allTitle, al);

        root.addView(buildTop(), topParams());

        // Dock: a semi-transparent panel behind row 0. Solid, not blurred: cheap on the Stick's GPU.
        int gap = px(32);
        int tileW = px(272);
        int tileH = tileW * 9 / 16;
        int rowW = tileW * COLS + gap * (COLS - 1);
        int gridLeft = (W - rowW) / 2;
        int gridTop = Math.round(H * 0.735f);
        int pad = px(22);
        dockPad = pad;
        // The dock is liquid glass drawn by the gallery itself, so it frosts the moving picture.
        gallery.setGlass(new RectF(gridLeft - pad, gridTop - pad, gridLeft + rowW + pad, gridTop + tileH + pad), px(40));

        grid = new Grid(this, COLS, tileW, tileH, gap, px(84), gridLeft, gridTop);
        root.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        hint = text(27, 500);
        hint.setTextColor(0xFFC9CED6);
        hint.setAlpha(0f);
        hint.setPadding(px(24), px(12), px(24), px(12));
        hint.setBackground(tile());
        FrameLayout.LayoutParams il = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM);
        il.leftMargin = px(ALL_LEFT);
        il.bottomMargin = px(40);
        root.addView(hint, il);

        panel = new Panel(this, s);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private LinearLayout.LayoutParams margins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private FrameLayout.LayoutParams topParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lp.topMargin = px(56);
        lp.rightMargin = px(80);
        return lp;
    }

    /** Top-right: weather, clock and avatar, each on its own dark rounded tile. */
    private View buildTop() {
        top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);

        weatherPill = new TextView(this);
        weatherPill.setTextColor(0xFFF4F5F7);
        weatherPill.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(28));
        weatherPill.setTypeface(Fonts.outfit(this, 600));
        weatherPill.setIncludeFontPadding(false);
        weatherPill.setGravity(Gravity.CENTER_VERTICAL);
        weatherPill.setCompoundDrawablePadding(px(8));
        weatherPill.setPadding(px(18), 0, px(20), 0);
        weatherPill.setBackground(tile());
        top.addView(weatherPill, margins(-2, px(TILE), 0, 0, px(10), 0));

        LinearLayout clock = new LinearLayout(this);
        clock.setGravity(Gravity.CENTER_VERTICAL);
        clock.setPadding(px(20), 0, px(20), 0);
        clock.setBackground(tile());
        TextClock time = new TextClock(this);
        time.setFormat12Hour("h:mm");
        time.setFormat24Hour("H:mm");
        time.setTextColor(0xFFF4F5F7);
        time.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(32));
        time.setTypeface(Fonts.outfit(this, 600));
        time.setIncludeFontPadding(false);
        clock.addView(time);
        TextClock half = new TextClock(this);
        half.setFormat12Hour("a");
        half.setFormat24Hour("");
        half.setTextColor(0xFFC9CED6);
        half.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20));
        half.setTransformationMethod(new android.text.method.SingleLineTransformationMethod() {
            @Override
            public CharSequence getTransformation(CharSequence source, View v) {
                return super.getTransformation(source, v).toString().toLowerCase(java.util.Locale.US);
            }
        });
        half.setTypeface(Fonts.outfit(this, 600));
        half.setIncludeFontPadding(false);
        clock.addView(half, margins(-2, -2, px(6), px(7), 0, 0));
        top.addView(clock, margins(-2, px(TILE), 0, 0, px(10), 0));

        top.addView(avatar(px(TILE)), new LinearLayout.LayoutParams(px(TILE), px(TILE)));
        return top;
    }

    /** A floating tile's face: near-black at 78%, a hairline edge. */
    private GradientDrawable tile() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(px(18));
        d.setColor(0xC70A0B0D);
        d.setStroke(Math.max(1, px(1)), 0x1AFFFFFF);
        return d;
    }

    /** The owner's picture (assets/avatar.jpg) filling a status-bar tile, or their initial if it's missing. */
    private View avatar(int size) {
        Bitmap face = null;
        try (java.io.InputStream in = getAssets().open("avatar.jpg")) {
            Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
            if (b != null) {
                face = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(face);
                android.graphics.Paint p = new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
                android.graphics.BitmapShader shader = new android.graphics.BitmapShader(b,
                        android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(size / (float) b.getWidth(), size / (float) b.getHeight());
                shader.setLocalMatrix(m);
                p.setShader(shader);
                float r = px(18);
                c.drawRoundRect(0, 0, size, size, r, r, p);
                // A hairline edge, like the other tiles.
                p.setShader(null);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                float w = Math.max(1, px(1));
                p.setStrokeWidth(w);
                p.setColor(0x1AFFFFFF);
                c.drawRoundRect(w / 2, w / 2, size - w / 2, size - w / 2, r - w / 2, r - w / 2, p);
                b.recycle();
            }
        } catch (IOException e) {
            // fall through to the initial
        }
        if (face != null) {
            ImageView v = new ImageView(this);
            v.setImageBitmap(face);
            return v;
        }
        TextView initial = text(28, 700);
        initial.setShadowLayer(0, 0, 0, 0);
        initial.setGravity(Gravity.CENTER);
        initial.setText(name().substring(0, 1).toUpperCase());
        GradientDrawable dot = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFFFF8A65, 0xFFD81B60});
        dot.setCornerRadius(px(18));
        initial.setBackground(dot);
        return initial;
    }

    // ---- apps ----

    /** After an install, update or removal: rebuild only when it changed something on Home. */
    private void packagesChanged() {
        List<Apps.App> now = Apps.load(this);
        boolean same = now.size() == apps.size();
        for (int i = 0; same && i < now.size(); i++) {
            Apps.App a = now.get(i), b = apps.get(i);
            same = a.pkg.equals(b.pkg) && a.updated == b.updated && a.info.name.equals(b.info.name);
        }
        if (!same) show(now);
    }

    private void reload() {
        show(Apps.load(this));
    }

    private void show(List<Apps.App> next) {
        String keep = current();
        stopMoving();
        java.util.Map<String, Apps.App> old = new java.util.HashMap<>();
        for (Apps.App a : apps) old.put(a.pkg, a);
        for (Apps.App a : next) a.artFrom(old.get(a.pkg));
        apps = next;
        grid.clearTiles();
        for (int i = 0; i < apps.size(); i++) {
            Tile t = new Tile(this, apps.get(i), s);
            t.docked = i < COLS;
            grid.addTile(t);
        }
        dockScale = new float[Math.min(COLS, apps.size())];
        dockShift = new float[dockScale.length];
        java.util.Arrays.fill(dockScale, 1f);
        focus = 0;
        for (int i = 0; i < apps.size(); i++) if (apps.get(i).pkg.equals(keep)) focus = i;
        if (!apps.isEmpty()) grid.tile(focus).setFocus(true, 0, 0);
        placeGrid(false);
        magnify(false);
        final List<Apps.App> load = new ArrayList<>(apps);
        worker.execute(() -> {
            for (Apps.App a : load) {
                if (a.art != null) continue;
                Apps.art(getPackageManager(), a);
                ui.post(() -> artLoaded(a));
            }
        });
        shelfKey = null;
        updateShelf();
    }

    private void artLoaded(Apps.App a) {
        int i = apps.indexOf(a);
        if (i < 0) return;
        grid.tile(i).invalidate();
        if (i == focus) {
            gallery.setFallback(a.haze);
            fadeTint(Apps.tint(a.color));
        }
    }

    private String current() {
        return apps.isEmpty() || focus >= apps.size() ? null : apps.get(focus).pkg;
    }

    private int row() {
        return focus / COLS;
    }

    // ---- keys ----

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (panel.isEditing() && code != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            // Like Apple TV: OK acts on release, so holding it can open the menu instead.
            if (down) {
                if (e.getRepeatCount() == 0) {
                    selectHeld = true;
                    selectLong = false;
                } else if (e.getRepeatCount() == 1 && selectHeld && !panel.isOpen() && !moving) {
                    selectLong = true;
                    menu();
                }
                return true;
            }
            boolean act = selectHeld && !selectLong;
            selectHeld = false;
            if (act) key(code);
            return true;
        }
        if (!isNav(code)) {
            if (down && code == KeyEvent.KEYCODE_MENU) {
                if (panel.isOpen()) closePanel();
                else if (!moving) menu();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        if (down) key(code);
        return true;
    }

    private void key(int code) {
        if (panel.isOpen()) panel.key(code);
        else if (moving) moveKey(code);
        else gridKey(code);
    }

    private static boolean isNav(int code) {
        return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
    }

    private void gridKey(int code) {
        if (apps.isEmpty()) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) quick();
            return;
        }
        int col = focus % COLS, r = row();
        int rows = (apps.size() + COLS - 1) / COLS;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (col > 0) move(col - 1, r, 0);
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (col < COLS - 1 && focus + 1 < apps.size()) move(col + 1, r, 0);
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (r > 0) move(col, r - 1, -1);
                else quick();
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (r + 1 < rows) move(col, r + 1, 1);
                break;
            default:
                open(apps.get(focus));
        }
    }

    private void move(int col, int r, int dy) {
        int next = Math.min(r * COLS + col, apps.size() - 1);
        if (next == focus) return;
        int dx = Integer.signum((next % COLS) - (focus % COLS));
        int oldRow = row();
        grid.tile(focus).setFocus(false, 0, 0);
        focus = next;
        grid.tile(focus).setFocus(true, dy == 0 ? dx : 0, dy);
        if (row() != oldRow) placeGrid(true);
        if (row() == 0 || oldRow == 0) magnify(true);
        grid.names(grid.names(), focus);
        updateGreeting();
        ui.removeCallbacks(updateShelf);
        ui.postDelayed(updateShelf, SHELF_DELAY_MS);
    }

    /**
     * Row 0 sits in the dock over the shelf. From any later row the whole list opens as "All apps":
     * every tile a little larger with its name, over the picture's blur. Longer lists scroll.
     */
    private void placeGrid(boolean animate) {
        int r = row(), rows = (apps.size() + COLS - 1) / COLS;
        boolean full = r > 0;
        int first = full ? Math.max(0, Math.min(r - 1, rows - ALL_ROWS)) : 0;
        float k = full ? ALL_SCALE : 1f;
        float tx = full ? px(ALL_LEFT) - grid.left * k : 0;
        float ty = full ? px(ALL_TOP) - grid.rowTop(first) * k : 0;
        float names = full ? 1f : 0f, head = full && first == 0 ? 1f : 0f;
        // The rows scrolled past fade behind the title's place instead of running over the clock.
        for (int i = 0; i < apps.size(); i++) grid.tile(i).setAlpha(full && i / COLS < first ? 0f : 1f);
        grid.scrolled(full ? first : 0);
        grid.animate().cancel();
        if (animate) {
            float from = grid.names();
            grid.animate().translationX(tx).translationY(ty).scaleX(k).scaleY(k).setDuration(300)
                    .setInterpolator(new DecelerateInterpolator(1.4f))
                    .setUpdateListener(a -> grid.names(from + (names - from) * a.getAnimatedFraction(), focus)).start();
            titles.animate().alpha(full ? 0f : 1f).setDuration(200).start();
            allTitle.animate().alpha(head).setDuration(200).start();
        } else {
            grid.setTranslationX(tx);
            grid.setTranslationY(ty);
            grid.setScaleX(k);
            grid.setScaleY(k);
            grid.names(names, focus);
            titles.setAlpha(full ? 0f : 1f);
            allTitle.setAlpha(head);
        }
        gallery.setGridMode(full);
        gallery.setGlassShown(!full);
        showHint();
        updateGreeting();
    }

    /** The line at the bottom: how to move an app, or in All apps how to get at its options. */
    private void showHint() {
        // With more rows below, the next one's tiles are where the line would be.
        int rows = (apps.size() + COLS - 1) / COLS, first = Math.max(0, Math.min(row() - 1, rows - ALL_ROWS));
        boolean on = moving || row() > 0 && first + ALL_ROWS >= rows;
        if (on) {
            hint.setText(moving ? "Moving " + apps.get(focus).label + ". Arrows to move, OK when done"
                    : "Hold OK on an app to move or hide it");
        }
        hint.animate().alpha(on ? 1f : 0f).setDuration(200).start();
    }

    /**
     * macOS dock magnification: the focused tile grows to 1.5x, its neighbours a little, and
     * every tile slides so none overlap; the glass widens with them. One animator moves all of it
     * along the same curve. Off (all 1x) while focus is in the rows below.
     */
    private void magnify(boolean animate) {
        int n = dockScale.length;
        if (n == 0) return;
        boolean on = row() == 0;
        float[] scale = new float[n], shift = new float[n];
        float total = 0;
        for (int i = 0; i < n; i++) {
            int d = Math.abs(i - focus);
            scale[i] = on && d < MAGNIFY.length ? MAGNIFY[d] : 1f;
            total += grid.tileW * scale[i];
        }
        // Keep the grown dock inside the TV-safe area (80 px a side at 1080p): overscan can crop
        // anything nearer the edge. Squeeze every tile alike, so the magnification curve survives.
        float room = W - 2 * px(80) - 2 * dockPad - grid.gap * (n - 1);
        if (total > room) {
            float k = room / total;
            total = 0;
            for (int i = 0; i < n; i++) {
                scale[i] *= k;
                total += grid.tileW * scale[i];
            }
        }
        total += grid.gap * (n - 1);
        float x = W / 2f - total / 2f;
        for (int i = 0; i < n; i++) {
            float w = grid.tileW * scale[i];
            float baseCentre = grid.left + i * (grid.tileW + grid.gap) + grid.tileW / 2f;
            shift[i] = x + w / 2f - baseCentre;
            x += w + grid.gap;
        }
        float toLeft = W / 2f - total / 2f - dockPad, toRight = W / 2f + total / 2f + dockPad;
        if (magnifier != null) magnifier.cancel();
        if (!animate) {
            applyDock(scale, shift, toLeft, toRight);
            return;
        }
        final float[] fromScale = dockScale.clone(), fromShift = dockShift.clone();
        final float fromLeft = glassLeft, fromRight = glassRight;
        final float[] sc = new float[n], sh = new float[n];
        magnifier = ValueAnimator.ofFloat(0f, 1f).setDuration(MAGNIFY_MS);
        magnifier.setInterpolator(new DecelerateInterpolator(1.6f));
        magnifier.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            for (int i = 0; i < n; i++) {
                sc[i] = fromScale[i] + (scale[i] - fromScale[i]) * f;
                sh[i] = fromShift[i] + (shift[i] - fromShift[i]) * f;
            }
            applyDock(sc, sh, fromLeft + (toLeft - fromLeft) * f, fromRight + (toRight - fromRight) * f);
        });
        magnifier.start();
    }

    private void applyDock(float[] scale, float[] shift, float left, float right) {
        for (int i = 0; i < scale.length && i < grid.tiles(); i++) {
            Tile t = grid.tile(i);
            t.setScaleX(scale[i]);
            t.setScaleY(scale[i]);
            t.setTranslationX(shift[i]);
        }
        dockScale = scale;
        dockShift = shift;
        glassLeft = left;
        glassRight = right;
        gallery.setGlassSpan(left, right);
    }

    // ---- moving an app ----

    private void startMoving() {
        closePanel();
        moving = true;
        showHint();
    }

    private void stopMoving() {
        if (!moving) return;
        moving = false;
        Apps.saveOrder(this, apps);
        showHint();
    }

    private void moveKey(int code) {
        int col = focus % COLS, to = focus;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (col > 0) to--;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (col < COLS - 1) to++;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                to -= COLS;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (row() < (apps.size() - 1) / COLS) to = Math.min(to + COLS, apps.size() - 1);
                break;
            default:
                stopMoving();
                return;
        }
        if (to < 0 || to >= apps.size() || to == focus) return;
        if (to / COLS == row()) carry(to);
        else {
            // To another row: everything in between shifts along, so lay the tiles out afresh.
            List<Apps.App> order = new ArrayList<>(apps);
            order.add(to, order.remove(focus));
            Apps.saveOrder(this, order);
            show(order);
            moving = true;
            showHint();
        }
    }

    /** Trades places with the neighbour at {@code to}; both slide there from where they are now. */
    private void carry(int to) {
        int from = focus;
        java.util.Collections.swap(apps, from, to);
        grid.swap(from, to);
        focus = to;
        float step = (from - to) * (grid.tileW + grid.gap);
        if (row() == 0) {
            float a = dockScale[from], b = dockShift[from];
            dockScale[from] = dockScale[to];
            dockShift[from] = dockShift[to] - step;
            dockScale[to] = a;
            dockShift[to] = b + step;
            applyDock(dockScale, dockShift, glassLeft, glassRight);
            magnify(true);
        } else {
            slideIn(grid.tile(to), step);
            slideIn(grid.tile(from), -step);
        }
        grid.names(grid.names(), focus);
    }

    private static void slideIn(Tile t, float from) {
        t.setTranslationX(from);
        t.animate().translationX(0).setInterpolator(new DecelerateInterpolator(1.6f)).setDuration(200).start();
    }

    // ---- shelf and titles ----

    /** Starts the focused app's slideshow: what it last played, trending titles, photos. */
    private void updateShelf() {
        if (apps.isEmpty()) return;
        // All apps keeps the picture it opened over: a new one per move would be work nobody sees.
        if (row() > 0 && shelfKey != null) return;
        Apps.App a = apps.get(focus);
        if (a.pkg.equals(shelfKey)) return;
        shelfKey = a.pkg;
        fadeTint(Apps.tint(a.color));
        gallery.setFallback(a.haze);
        List<Feed.Item> items = Feed.items(this, a.pkg, a.label);
        File clip = items.isEmpty() ? null : items.get(0).video;
        if (clip != null) {
            items = items.subList(0, 1);    // the clip's still: text and the glass's frost
            play(clip);
        } else {
            stopVideo();
        }
        gallery.setItems(items);
    }

    /** Plays {@code clip} muted and looping under the gallery, from its first rendered frame. */
    private void play(File clip) {
        if (clip.equals(playing) && player != null) return;
        releasePlayer();
        playing = clip;
        if (surfaceReady) startPlayer(clip, video.getHolder());
    }

    private void startPlayer(File clip, SurfaceHolder holder) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setDataSource(clip.getPath());
            mp.setDisplay(holder);
            mp.setLooping(true);
            mp.setVolume(0f, 0f);
            mp.setOnPreparedListener(MediaPlayer::start);
            mp.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) gallery.setVideoMode(true);
                return false;
            });
            mp.setOnErrorListener((p, what, extra) -> {
                stopVideo();
                return true;
            });
            mp.prepareAsync();
            player = mp;
        } catch (IOException | RuntimeException e) {
            mp.release();
            playing = null;
        }
    }

    private void releasePlayer() {
        gallery.setVideoMode(false);
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private void stopVideo() {
        playing = null;
        releasePlayer();
    }

    /** Whether a logo's visible pixels are dark on average (relative luminance under 0.18). */
    private static boolean dark(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 64, Math.max(1, 64 * b.getHeight() / b.getWidth()), true);
        double sum = 0, weight = 0;
        for (int y = 0; y < s.getHeight(); y++) {
            for (int x = 0; x < s.getWidth(); x++) {
                int p = s.getPixel(x, y);
                double a = (p >>> 24) / 255.0;
                if (a < 0.5) continue;
                sum += a * (0.2126 * lin((p >> 16) & 0xFF) + 0.7152 * lin((p >> 8) & 0xFF) + 0.0722 * lin(p & 0xFF));
                weight += a;
            }
        }
        if (s != b) s.recycle();
        return weight > 0 && sum / weight < 0.18;
    }

    private static double lin(int v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** A slide started: show its logo or title, the overline above and the caption below. */
    private void onSlide(Feed.Item item, Bitmap logoArt) {
        // Quiet by default: just the title (or its logo). Overline and caption only where they
        // carry information: Continue watching, F1 times, the artist under an album.
        boolean showOver = item != null && item.is(Feed.OVERLINE) && Feed.has(item.overline);
        overline.setText(showOver ? item.overline : "");
        // The reason for a pick stays small; "Continue watching" and the like keep their size.
        overline.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(showOver && item.overline.startsWith("Because") ? 22 : 28));
        overline.setVisibility(showOver ? View.VISIBLE : View.GONE);
        String name = item == null ? "" : item.title;
        logo.setImageBitmap(logoArt);
        logo.setVisibility(logoArt != null ? View.VISIBLE : View.GONE);
        // A dark title treatment (Inception's deep red) can't reach 3:1 over dark art however much
        // we shade it; show those in white, as the Apple TV app does. Bright ones keep their colour.
        logo.setColorFilter(logoArt != null && dark(logoArt)
                ? new android.graphics.PorterDuffColorFilter(0xF2FFFFFF, android.graphics.PorterDuff.Mode.SRC_IN) : null);
        title.setText(name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(name.length() > 20 ? 76 : 104));
        title.setVisibility(logoArt == null && Feed.has(name) ? View.VISIBLE : View.GONE);
        String caption = item != null && item.is(Feed.CAPTION) ? item.caption : "";
        detail.setText(Marks.with(this, caption.replace(Feed.LINE, "\n"), px(32)));
        detail.setVisibility(Feed.has(caption) ? View.VISIBLE : View.GONE);
        showDots();
        if (!greeting && row() == 0) {
            titles.setAlpha(0f);
            titles.setTranslationY(px(12));
            titles.animate().alpha(1f).translationY(0).setDuration(320).start();
        }
    }

    /** One dot per slide, the current one longer. */
    private void showDots() {
        int n = gallery.count(), at = gallery.index();
        dots.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        while (dots.getChildCount() > n) dots.removeViewAt(n);
        while (dots.getChildCount() < n) {
            View v = new View(this);
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(px(5));
            v.setBackground(d);
            dots.addView(v, margins(px(10), px(10), 0, 0, px(10), 0));
        }
        for (int i = 0; i < n; i++) {
            View v = dots.getChildAt(i);
            v.getLayoutParams().width = px(i == at ? 34 : 10);
            ((GradientDrawable) v.getBackground()).setColor(i == at ? 0xFFFFFFFF : 0x6BFFFFFF);
        }
        dots.requestLayout();
    }

    private void showWeather() {
        Feed.Weather w = Feed.weather(this);
        if (w == null) {
            weatherPill.setVisibility(View.GONE);
            return;
        }
        weatherPill.setVisibility(View.VISIBLE);
        weatherPill.setText(Math.round(w.temp) + "°");
        weatherPill.setCompoundDrawables(new WeatherIcon(w.code, w.day, px(28)), null, null, null);
    }

    private void fadeTint(int to) {
        if (tintAnim != null) tintAnim.cancel();
        tintAnim = ValueAnimator.ofObject(new ArgbEvaluator(), tint, to).setDuration(300);
        tintAnim.addUpdateListener(an -> {
            tint = (int) an.getAnimatedValue();
            lastTint = tint;
            gallery.setBase(tint);
        });
        tintAnim.start();
    }

    // ---- greeting ----

    private void showGreeting() {
        greeting = true;
        Calendar now = Calendar.getInstance();
        helloHead.setText(greeting(now));
        helloLine.setText(words.line(now, apps));
        titles.animate().alpha(0f).setDuration(200).start();
        hello.setTranslationY(px(18));
        hello.animate().alpha(1f).translationY(0).setDuration(450).setInterpolator(new DecelerateInterpolator()).start();
        ui.removeCallbacks(nextLine);
        ui.postDelayed(nextLine, LINE_EVERY_MS);
    }

    private String greeting(Calendar now) {
        return words.headline(name(), now);
    }

    private void nextLine() {
        if (!greeting) return;
        helloLine.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            helloLine.setText(words.line(Calendar.getInstance(), apps));
            helloLine.animate().alpha(0.9f).setDuration(350).start();
        }).start();
        ui.postDelayed(nextLine, LINE_EVERY_MS);
    }

    private void hideGreeting() {
        greeting = false;
        ui.removeCallbacks(nextLine);
        hello.animate().alpha(0f).translationY(-px(12)).setDuration(220).start();
        if (row() == 0) titles.animate().alpha(1f).setDuration(260).setStartDelay(120).start();
    }

    /** Shows the greeting while YouTube is focused in the dock, and hides it everywhere else. */
    private void updateGreeting() {
        boolean want = !apps.isEmpty() && YOUTUBE.equals(current()) && row() == 0;
        if (want && !greeting) showGreeting();
        else if (!want && greeting) hideGreeting();
    }

    // ---- actions ----

    private void open(Apps.App a) {
        launch(new Intent(a.intent));
    }

    private void launch(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Could not open that", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Fire OS answers the generic settings action with a stub that reopens Amazon's home; the TV
     * settings entry point opens the real settings screen.
     */
    private void openSettings() {
        Intent tv = new Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.LEANBACK_SETTINGS");
        launch(tv.resolveActivity(getPackageManager()) != null ? tv : new Intent(Settings.ACTION_SETTINGS));
    }

    private List<TvInputInfo> inputs() {
        List<TvInputInfo> out = new ArrayList<>();
        TvInputManager tv = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tv == null) return out;
        for (TvInputInfo in : tv.getTvInputList()) {
            if (in.isPassthroughInput() && !in.isHidden(this)) out.add(in);
        }
        return out;
    }

    // ---- the side panel ----

    private void openPanel(int at) {
        panel.show(at);
        gallery.stop();     // still behind the panel, so it slides in smoothly
    }

    private void closePanel() {
        if (!panel.isOpen()) return;
        panel.close(true);
        gallery.start();
    }

    /** Press Up from the dock: the things worth one press, then settings. */
    private void quick() {
        quick(0);
    }

    private void quick(int at) {
        panel.begin(null);
        panel.header(quickHeader());
        panel.square(R.drawable.p_sports, "Sports", "Fixtures and scores", false, () -> {
            closePanel();
            // On top of Home in its own task: launch()'s RESET_TASK_IF_NEEDED would clear it straight away.
            startActivity(new Intent(this, Scoreboard.class));
        });
        final Panel.Item[] it = new Panel.Item[3];
        if (Guard.canSleep()) {
            it[0] = panel.square(R.drawable.p_timer, "Sleep timer", sleepWords(), false, () -> {
                int left = Guard.sleepLeft(), i = 0;
                while (i < SLEEP.length && SLEEP[i] <= left) i++;
                if (left == 0) i = 1;
                Guard.sleepIn(i < SLEEP.length ? SLEEP[i] : 0);
                it[0].value(sleepWords());
            });
        }
        // The stick has no inputs of its own; Wi-Fi then takes the whole line.
        boolean inputs = !inputs().isEmpty();
        if (inputs) panel.square(R.drawable.p_inputs, "Inputs", "HDMI and TV", false, () -> inputsPage());
        panel.square(R.drawable.p_wifi, "Wi-Fi", online() ? "Connected" : "Not connected", inputs != Guard.canSleep(),
                () -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        panel.space(8);
        it[1] = panel.toggle(R.drawable.p_score, "Live score pill", !off("scores.off"), () -> {
            it[1].on(flip("scores.off"));
            Apps.prefs(this).edit().remove(Scores.CLOSED).apply();     // matches closed with the menu button come back
        });
        it[2] = panel.toggle(R.drawable.p_volume, "Half-step volume", !off("volume.off"), () -> it[2].on(flip("volume.off")));
        panel.rule();
        if (Feed.hasShelves(this)) {
            refreshRow = panel.row(R.drawable.p_refresh, "Refresh now", refreshWords(), this::refreshNow);
        }
        final int settings = panel.count();
        panel.row(R.drawable.p_home, "Home settings", "Name, city, apps", () -> settingsPage(settings, 0));
        panel.row(R.drawable.p_sliders, "Fire TV settings", "", this::openSettings);
        openPanel(at);
    }

    /** The quick panel's "Refresh now", kept so a refresh that ends while the panel is open can say so. */
    private Panel.Item refreshRow;

    /** Fetches the streaming shelves again, so what was just rated or listed on GoodWatch counts. */
    private void refreshNow() {
        if (Feed.shelving()) return;
        Feed.refreshShelves(this, ok -> ui.post(() -> {
            if (isDestroyed()) return;
            if (refreshRow != null) refreshRow.value(ok ? refreshWords() : "Did not work");
            if (hasWindowFocus()) say(ok ? "Shelves updated" : "Could not refresh the shelves");
            if (!ok) return;
            shelfKey = null;
            if (Watcher.onChange != null) updateShelf();     // Home is in front; otherwise onResume does it
        }));
        refreshRow.value(refreshWords());
        say("Refreshing, this takes a few minutes");
    }

    private String refreshWords() {
        if (Feed.shelving()) return "Refreshing...";
        long at = Feed.shelvesAt(this);
        if (at == 0) return "";
        return new java.text.SimpleDateFormat(android.text.format.DateUtils.isToday(at) ? "h:mm a" : "EEE h:mm a",
                java.util.Locale.ENGLISH).format(new java.util.Date(at));
    }

    private View quickHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.BOTTOM);
        h.setBaselineAligned(false);
        TextClock time = new TextClock(this);
        time.setFormat12Hour("h:mm");
        time.setFormat24Hour("H:mm");
        time.setTextColor(Panel.TEXT);
        time.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(92));
        time.setTypeface(Fonts.outfit(this, 700));
        time.setLetterSpacing(-0.03f);
        time.setIncludeFontPadding(false);
        h.addView(time);
        Feed.Weather w = Feed.weather(this);
        String day = new java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.ENGLISH).format(new java.util.Date());
        TextView side = panel.text(w == null ? day : day + "\n" + w.city + ", " + Math.round(w.temp) + "°, "
                + w.describe().toLowerCase(java.util.Locale.US), 25, 500, 0xFFD5D9E0);
        side.setSingleLine(false);
        side.setGravity(Gravity.END);
        side.setLineSpacing(px(6), 1f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.bottomMargin = px(13);
        h.addView(side, p);
        return h;
    }

    private static String sleepWords() {
        int left = Guard.sleepLeft();
        return left == 0 ? "Off" : "In " + left + " min";
    }

    private boolean off(String key) {
        return Apps.prefs(this).getBoolean(key, false);
    }

    /** Flips an "off" setting; returns whether the thing is now on. Scores and Volume read these live. */
    private boolean flip(String key) {
        boolean off = !off(key);
        Apps.prefs(this).edit().putBoolean(key, off).apply();
        return !off;
    }

    private boolean online() {
        ConnectivityManager net = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkCapabilities on = net.getNetworkCapabilities(net.getActiveNetwork());
        return on != null && on.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    private void inputsPage() {
        panel.begin(this::quick);
        panel.title("Inputs");
        for (TvInputInfo in : inputs()) {
            CharSequence custom = in.loadCustomLabel(this);
            String name = String.valueOf(TextUtils.isEmpty(custom) ? in.loadLabel(this) : custom);
            panel.row(R.drawable.p_inputs, name, "", () -> launch(new Intent(Intent.ACTION_VIEW,
                    TvContract.buildChannelUriForPassthroughInput(in.getId()))));
        }
        panel.show(0);
    }

    /** Name, city and hidden apps. {@code from} is the row on the quick panel to return to. */
    private void settingsPage(int from, int at) {
        panel.begin(() -> quick(from));
        panel.title("Home settings");
        final Panel.Item[] it = new Panel.Item[2];
        it[0] = panel.row(R.drawable.p_name, "Your name", name(), () -> panel.edit(it[0], name(), words -> {
            Apps.prefs(this).edit().putString("name", words).apply();
            it[0].value(words);
        }));
        it[1] = panel.row(R.drawable.p_city, "City", Feed.city(this), () -> panel.edit(it[1], Feed.city(this), words -> {
            it[1].value("Looking...");
            worker.execute(() -> {
                boolean found = Feed.setCity(this, words);
                ui.post(() -> {
                    it[1].value(Feed.city(this));
                    if (!found) say("Could not find " + words);
                });
                if (found) Feed.refresh(this, () -> ui.post(this::showWeather));
            });
        }));
        panel.row(R.drawable.p_show, "Hidden apps", hiddenWords(), () -> hiddenPage(() -> settingsPage(from, 2)));
        panel.show(at);
    }

    private String hiddenWords() {
        int n = hidden().size();
        return n == 0 ? "None" : String.valueOf(n);
    }

    /** Hidden apps still installed. */
    private List<String> hidden() {
        List<String> out = new ArrayList<>();
        for (String p : Apps.hidden(this)) if (Apps.installed(this, p)) out.add(p);
        return out;
    }

    private void hiddenPage(Runnable back) {
        panel.begin(back);
        panel.title("Hidden apps");
        List<String> list = hidden();
        panel.note(list.isEmpty() ? "Nothing is hidden." : "OK puts an app back on Home.");
        for (String p : list) {
            String name = p;
            try {
                name = getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(p, 0)).toString();
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            }
            panel.row(R.drawable.p_show, name, "", () -> {
                Apps.setHidden(this, p, false);
                reload();
                hiddenPage(back);
            });
        }
        panel.show(0);
    }

    private void say(String words) {
        Toast.makeText(this, words, Toast.LENGTH_SHORT).show();
    }

    /** Menu or long-press OK on a tile: that app's options. */
    private void menu() {
        if (!apps.isEmpty()) menu(0);
    }

    private void menu(int at) {
        final Apps.App a = apps.get(focus);
        final String name = a.label.toString();
        panel.begin(null);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        if (a.art != null) {
            ImageView art = new ImageView(this);
            art.setImageBitmap(a.art);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(px(14));
            art.setBackground(shape);
            art.setClipToOutline(true);
            head.addView(art, margins(px(176), px(99), 0, 0, px(26), 0));
        }
        head.addView(panel.text(name, 44, 600, Panel.TEXT));
        panel.header(head);
        panel.row(R.drawable.p_move, row() == 0 ? "Move on the dock" : "Move", "", this::startMoving);
        panel.row(R.drawable.p_hide, "Hide from Home", "", () -> {
            closePanel();
            Apps.setHidden(this, a.pkg, true);
            reload();
            say(name + " is hidden");
        });
        panel.row(R.drawable.p_close, "Close app", "", () -> {
            closePanel();
            ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).killBackgroundProcesses(a.pkg);
            say(name + " closed");
        });
        panel.row(R.drawable.p_info, "App info", "", () ->
                launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg))));
        panel.rule();
        panel.row(R.drawable.p_show, "Hidden apps", hiddenWords(), () -> hiddenPage(() -> menu(4)));
        panel.row(R.drawable.p_home, "Open Amazon's home", "", () -> Guard.amazon(this));
        openPanel(at);
    }
}
