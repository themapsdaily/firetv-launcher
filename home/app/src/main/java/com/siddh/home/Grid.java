package com.siddh.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lays tiles out in rows of {@link #cols}. Row 0 sits in the dock; later rows peek in below it.
 * Moving down opens the whole list as "All apps", and then every tile has its name under it.
 */
final class Grid extends ViewGroup {
    final int cols, tileW, tileH, gap, rowH, left, top;
    private final List<Tile> tiles = new ArrayList<>();
    private final TextPaint ink = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final List<String> names = new ArrayList<>();
    private int focus = -1;
    private float shown;
    private int firstRow;

    Grid(Context c, int cols, int tileW, int tileH, int gap, int rowGap, int left, int top) {
        super(c);
        this.cols = cols;
        this.tileW = tileW;
        this.tileH = tileH;
        this.gap = gap;
        this.rowH = tileH + rowGap;
        this.left = left;
        this.top = top;
        ink.setTypeface(Fonts.outfit(c, 600));
        ink.setTextSize(tileH * 0.186f);
        ink.setTextAlign(Paint.Align.CENTER);
        setClipChildren(false);
        setClipToPadding(false);
        setWillNotDraw(false);
        setPivotX(0);
        setPivotY(0);
    }

    int tiles() {
        return tiles.size();
    }

    Tile tile(int i) {
        return tiles.get(i);
    }

    void addTile(Tile t) {
        tiles.add(t);
        names.add(TextUtils.ellipsize(t.app.label, ink, tileW + gap * 0.6f, TextUtils.TruncateAt.END).toString());
        addView(t);
    }

    void clearTiles() {
        removeAllViews();
        tiles.clear();
        names.clear();
        focus = -1;
    }

    /** Trades two tiles' places at once, without waiting for a layout pass. */
    void swap(int i, int j) {
        Collections.swap(tiles, i, j);
        Collections.swap(names, i, j);
        place(i);
        place(j);
        invalidate();
    }

    int rowTop(int row) {
        return top + row * rowH;
    }

    /** How visible the names are, 0 to 1, and which tile is focused (its name is brighter and a little lower). */
    void names(float alpha, int focus) {
        shown = alpha;
        this.focus = focus;
        invalidate();
    }

    /** Rows above {@code first} are scrolled away, their names too. */
    void scrolled(int first) {
        firstRow = first;
    }

    float names() {
        return shown;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int tw = MeasureSpec.makeMeasureSpec(tileW, MeasureSpec.EXACTLY);
        int th = MeasureSpec.makeMeasureSpec(tileH, MeasureSpec.EXACTLY);
        for (Tile t : tiles) t.measure(tw, th);
        setMeasuredDimension(MeasureSpec.getSize(wSpec), MeasureSpec.getSize(hSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (int i = 0; i < tiles.size(); i++) place(i);
    }

    private void place(int i) {
        int x = left + (i % cols) * (tileW + gap), y = rowTop(i / cols);
        tiles.get(i).layout(x, y, x + tileW, y + tileH);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (shown <= 0f) return;
        for (int i = firstRow * cols; i < tiles.size(); i++) {
            boolean on = i == focus;
            ink.setColor(on ? 0xFFFFFFFF : 0xFFC9CED6);
            ink.setAlpha((int) (255 * shown));
            float drop = tileH * (on ? 0.35f : 0.28f);
            c.drawText(names.get(i), left + (i % cols) * (tileW + gap) + tileW / 2f, rowTop(i / cols) + tileH + drop, ink);
        }
    }
}
