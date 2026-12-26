package com.siddh.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The small badge beside a side's name: a country's flag, or an F1 driver's number in the team's
 * colour. Flags come from one sheet, assets/flags/atlas.png (flag-icons, MIT), cut one at a time,
 * so only the few in use are in memory.
 *
 * A badge is named by a key kept in the fixture: "ind" for a flag, "f1:16:ferrari" for a driver.
 */
final class Flags {
    private static final int COLS = 10, CELL_W = 72, CELL_H = 54;
    private static final Map<String, Bitmap> cache = new HashMap<>();
    private static List<String> codes;

    private Flags() {}

    /** Cricket nations as ESPN names them. Franchises and states have no flag. */
    static String country(String team) {
        String name = team.replaceAll("(?i)\\s+(women|under-19s?|u19|a|men)\\b.*$", "").toLowerCase(Locale.US);
        switch (name) {
            case "india": return "ind";
            case "australia": return "aus";
            case "england": return "eng";
            case "pakistan": return "pak";
            case "sri lanka": return "sri";
            case "new zealand": return "nzl";
            case "south africa": return "rsa";
            case "bangladesh": return "ban";
            case "afghanistan": return "afg";
            case "ireland": return "irl";
            case "zimbabwe": return "zim";
            case "netherlands": return "ned";
            case "scotland": return "sco";
            case "nepal": return "nep";
            case "united arab emirates": return "uae";
            case "oman": return "oma";
            case "namibia": return "nam";
            case "canada": return "can";
            case "united states of america": case "united states": case "usa": return "usa";
            case "hong kong": case "hong kong, china": return "hkg";
            case "papua new guinea": return "png";
            case "italy": return "ita";
            case "uganda": return "uga";
            case "kenya": return "ken";
            case "malaysia": return "mas";
            case "thailand": return "tha";
            case "west indies": return "win";     // a team of many nations: a maroon WI, not one flag
            default: return "";
        }
    }

    static String driver(String number, String team) {
        return "f1:" + number + ":" + team;
    }

    /** The badge for {@code key}, or null if there is none and the caller should show letters. */
    static Drawable badge(Context c, String key) {
        if (key.startsWith("f1:")) {
            String[] p = key.split(":");
            return new Badge(null, p.length > 1 ? p[1] : "", team(p.length > 2 ? p[2] : ""), Fonts.outfit(c, 700));
        }
        if ("win".equals(key)) return new Badge(null, "WI", 0xFF7B1E3A, Fonts.outfit(c, 700));
        Bitmap b = key.isEmpty() ? null : flag(c, key);
        return b == null ? null : new Badge(b, "", 0, null);
    }

    /** The team's main colour in 2026. */
    private static int team(String id) {
        switch (id) {
            case "red_bull": return 0xFF2B4FC7;
            case "mclaren": return 0xFFFF8000;
            case "mercedes": return 0xFF00D2BE;
            case "ferrari": return 0xFFE0112B;
            case "alpine": return 0xFFFF87BC;
            case "haas": return 0xFFC3C7CB;
            case "audi": return 0xFF6F757D;
            case "rb": return 0xFF7C9DFF;
            case "williams": return 0xFF1868DB;
            case "aston_martin": return 0xFF1F8A66;
            case "cadillac": return 0xFF15171B;
            default: return 0xFF3A4048;
        }
    }

    private static synchronized Bitmap flag(Context c, String code) {
        if (cache.containsKey(code)) return cache.get(code);
        Bitmap b = null;
        try {
            if (codes == null) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("flags/codes.txt"), StandardCharsets.UTF_8))) {
                    codes = Arrays.asList(r.readLine().trim().split(" "));
                }
            }
            int i = codes.indexOf(code);
            if (i >= 0) {
                try (InputStream in = c.getAssets().open("flags/atlas.png")) {
                    BitmapRegionDecoder d = BitmapRegionDecoder.newInstance(in, false);
                    int x = i % COLS * CELL_W, y = i / COLS * CELL_H;
                    b = d.decodeRegion(new Rect(x, y, x + CELL_W, y + CELL_H), new BitmapFactory.Options());
                    d.recycle();
                }
            }
        } catch (IOException e) {
            Log.w("HomeFlags", code + ": " + e.getMessage());
        }
        cache.put(code, b);
        return b;
    }

    /** A rounded picture or number, with a hairline so white flags keep their edge on any background. */
    private static final class Badge extends Drawable {
        private final Bitmap flag;
        private final String words;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final RectF box = new RectF();

        Badge(Bitmap flag, String words, int colour, android.graphics.Typeface face) {
            this.flag = flag;
            this.words = words;
            edge.setStyle(Paint.Style.STROKE);
            edge.setColor(0x38FFFFFF);
            if (flag != null) {
                fill.setShader(new BitmapShader(flag, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            } else {
                fill.setColor(colour);
                double light = 0.299 * (colour >> 16 & 255) + 0.587 * (colour >> 8 & 255) + 0.114 * (colour & 255);
                ink.setColor(light > 140 ? 0xFF0A0B0D : 0xFFFFFFFF);
                ink.setTypeface(face);
                ink.setTextAlign(Paint.Align.CENTER);
            }
        }

        @Override
        protected void onBoundsChange(Rect b) {
            float line = Math.max(1f, b.height() / 28f);
            edge.setStrokeWidth(line);
            box.set(b);
            box.inset(line / 2, line / 2);
            ink.setTextSize(b.height() * 0.66f);
            if (flag != null) {
                Matrix m = new Matrix();
                m.setRectToRect(new RectF(0, 0, flag.getWidth(), flag.getHeight()), new RectF(b), Matrix.ScaleToFit.FILL);
                fill.getShader().setLocalMatrix(m);
            }
        }

        @Override
        public void draw(Canvas g) {
            float r = box.height() * 0.17f;
            g.drawRoundRect(box, r, r, fill);
            g.drawRoundRect(box, r, r, edge);
            if (flag == null) {
                g.drawText(words, box.centerX(), box.centerY() - (ink.ascent() + ink.descent()) / 2, ink);
            }
        }

        @Override
        public void setAlpha(int a) {
            fill.setAlpha(a);
            ink.setAlpha(a);
        }

        @Override
        public void setColorFilter(ColorFilter f) {
            fill.setColorFilter(f);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
