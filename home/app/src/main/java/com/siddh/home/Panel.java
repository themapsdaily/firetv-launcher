package com.siddh.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The panel that slides in from the right over Home: an app's options (hold OK) and the quick panel
 * (press Up). It only draws and moves focus; {@link Home} fills it, one page at a time.
 *
 * A page is a header, then rows, square tiles and switches. Focus is an index here, as on Home.
 */
final class Panel extends FrameLayout {
    static final int TEXT = 0xFFF4F5F7, SOFT = 0xFFB9BEC8, INK = 0xFF0A0B0D, INK_SOFT = 0xFF4A4F59;
    private static final int FACE = 0xFF17181E, SQUARE = 0x17FFFFFF, ON = 0xFF2F9E5B, OFF = 0x3DFFFFFF, OFF_LIT = 0x4D0A0B0D;
    private static final long MOVE_MS = 220;

    /** Something that takes focus. */
    final class Item {
        final View view;
        final int line, column;
        private final int radius, idle;
        private final Runnable action;
        private final List<TextView> strong = new ArrayList<>(), soft = new ArrayList<>();
        private ImageView icon;
        private TextView value;
        private GradientDrawable track;
        private View knob;
        private boolean on, lit;

        Item(View view, int line, int column, int radius, int idle, Runnable action) {
            this.view = view;
            this.line = line;
            this.column = column;
            this.radius = radius;
            this.idle = idle;
            this.action = action;
        }

        void value(String s) {
            value.setText(s);
        }

        void on(boolean on) {
            this.on = on;
            paintTrack();
            ((LayoutParams) knob.getLayoutParams()).gravity = Gravity.CENTER_VERTICAL | (on ? Gravity.END : Gravity.START);
            knob.requestLayout();
        }

        private void paintTrack() {
            track.setColor(on ? ON : lit ? OFF_LIT : OFF);
        }

        private void paint(boolean focused) {
            lit = focused;
            if (track != null) paintTrack();
            view.setBackground(round(focused ? TEXT : idle, radius));
            for (TextView t : strong) t.setTextColor(focused ? INK : TEXT);
            for (TextView t : soft) t.setTextColor(focused ? INK_SOFT : SOFT);
            if (icon != null) icon.setColorFilter(focused ? INK : TEXT);
        }
    }

    private final float s;
    private final View scrim;
    private final ScrollView face;
    private final LinearLayout list;
    private final List<Item> items = new ArrayList<>();
    private LinearLayout squares;
    private int focus, lines;
    private boolean open;
    private Runnable back;
    private EditText editing;

    Panel(Context c, float s) {
        super(c);
        this.s = s;
        setVisibility(GONE);
        scrim = new View(c);
        scrim.setBackgroundColor(0x73080A0D);
        addView(scrim, new LayoutParams(-1, -1));
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(px(32), px(40), px(32), px(40));
        face = new ScrollView(c);
        face.setVerticalScrollBarEnabled(false);
        face.setFocusable(false);
        GradientDrawable bg = round(FACE, 44);
        bg.setStroke(Math.max(1, px(1.5f)), 0x24FFFFFF);
        face.setBackground(bg);
        face.setClipToOutline(true);
        face.setElevation(px(24));
        face.addView(list, new LayoutParams(-1, -2));
        LayoutParams p = new LayoutParams(px(640), -2, Gravity.TOP | Gravity.END);
        p.setMargins(0, px(40), px(40), px(40));
        addView(face, p);
    }

    private int px(float v) {
        return Math.round(v * s);
    }

    private GradientDrawable round(int colour, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(colour);
        d.setCornerRadius(px(radius));
        return d;
    }

    // ---- opening and closing ----

    boolean isOpen() {
        return open;
    }

    /** Starts a page over the current one. {@code back} runs on Back; null closes the panel. */
    void begin(Runnable back) {
        this.back = back;
        stopEditing();
        list.removeAllViews();
        items.clear();
        squares = null;
        lines = 0;
        focus = 0;
        face.scrollTo(0, 0);
    }

    /** Shows the page just filled, focused on item {@code at}. */
    void show(int at) {
        focus = Math.max(0, Math.min(at, items.size() - 1));
        paint();
        if (open) return;
        open = true;
        setVisibility(VISIBLE);
        scrim.animate().cancel();
        face.animate().cancel();
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(MOVE_MS).start();
        face.setAlpha(0f);
        face.setTranslationX(px(90));
        face.animate().alpha(1f).translationX(0).setDuration(MOVE_MS)
                .setInterpolator(new DecelerateInterpolator(1.6f)).withEndAction(null).start();
    }

    void close(boolean animate) {
        if (!open) return;
        stopEditing();
        open = false;
        scrim.animate().cancel();
        face.animate().cancel();
        if (!animate) {
            setVisibility(GONE);
            return;
        }
        scrim.animate().alpha(0f).setDuration(160).start();
        face.animate().alpha(0f).translationX(px(60)).setDuration(160).withEndAction(() -> setVisibility(GONE)).start();
    }

    /** Back: out of a text field, then to the page before. Returns false when the panel should close. */
    boolean back() {
        if (editing != null) {
            stopEditing();
            return true;
        }
        if (back == null) return false;
        back.run();
        return true;
    }

    // ---- filling a page ----

    TextView text(String words, float size, int weight, int colour) {
        TextView t = new TextView(getContext());
        style(t, size, weight, colour);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(words);
        return t;
    }

    private void style(TextView t, float size, int weight, int colour) {
        t.setTypeface(Fonts.outfit(getContext(), weight));
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTextColor(colour);
        t.setIncludeFontPadding(false);
    }

    void header(View v) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(px(28), 0, px(28), px(32));
        list.addView(v, p);
    }

    void title(String words) {
        header(text(words, 46, 600, TEXT));
    }

    /** A quiet line of text that takes no focus. */
    void note(String words) {
        TextView t = text(words, 26, 500, SOFT);
        t.setSingleLine(false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(px(28), px(10), px(28), px(18));
        list.addView(t, p);
    }

    void rule() {
        View v = new View(getContext());
        v.setBackgroundColor(0x24FFFFFF);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, px(1)));
        p.setMargins(px(28), px(16), px(28), px(16));
        list.addView(v, p);
    }

    void space(float h) {
        list.addView(new View(getContext()), new LinearLayout.LayoutParams(-1, px(h)));
    }

    private ImageView icon(int drawable, float size) {
        ImageView v = new ImageView(getContext());
        v.setImageResource(drawable);
        v.setLayoutParams(new LinearLayout.LayoutParams(px(size), px(size)));
        return v;
    }

    /** Icon, label, and a value on the right (may be empty). */
    Item row(int drawable, String label, String value, Runnable action) {
        LinearLayout r = line(84);
        Item it = new Item(r, lines++, 0, 20, 0, action);
        it.icon = icon(drawable, 32);
        r.addView(it.icon);
        TextView t = text(label, 30, 600, TEXT);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.leftMargin = px(22);
        r.addView(t, p);
        it.strong.add(t);
        it.value = text(value, 26, 500, SOFT);
        it.value.setMaxWidth(px(300));
        r.addView(it.value);
        it.soft.add(it.value);
        items.add(it);
        return it;
    }

    /** A row with an on/off switch. */
    Item toggle(int drawable, String label, boolean on, Runnable action) {
        Item it = row(drawable, label, "", action);
        it.view.getLayoutParams().height = px(76);
        FrameLayout sw = new FrameLayout(getContext());
        it.track = round(0, 22);
        sw.setBackground(it.track);
        sw.setPadding(px(5), 0, px(5), 0);
        it.knob = new View(getContext());
        it.knob.setBackground(round(0xFFFFFFFF, 17));
        sw.addView(it.knob, new LayoutParams(px(34), px(34)));
        ((LinearLayout) it.view).addView(sw, new LinearLayout.LayoutParams(px(76), px(44)));
        it.on(on);
        return it;
    }

    private LinearLayout line(float h) {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(28), 0, px(28), 0);
        list.addView(r, new LinearLayout.LayoutParams(-1, px(h)));
        squares = null;
        return r;
    }

    /** A square tile, two to a line; {@code wide} takes a whole line. */
    Item square(int drawable, String label, String value, boolean wide, Runnable action) {
        boolean second = !wide && squares != null && squares.getChildCount() == 1;
        if (!second) {
            squares = new LinearLayout(getContext());
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, px(158));
            p.bottomMargin = px(16);
            list.addView(squares, p);
            lines++;
        }
        LinearLayout v = new LinearLayout(getContext());
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(px(24), px(24), px(24), px(22));
        Item it = new Item(v, lines - 1, second ? 1 : 0, 28, SQUARE, action);
        it.icon = icon(drawable, 38);
        v.addView(it.icon);
        v.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 0, 1f));
        TextView t = text(label, 28, 600, TEXT);
        v.addView(t);
        it.strong.add(t);
        it.value = text(value, 23, 500, SOFT);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
        vp.topMargin = px(5);
        v.addView(it.value, vp);
        it.soft.add(it.value);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1f);
        if (second) p.leftMargin = px(16);
        squares.addView(v, p);
        if (wide) squares = null;
        items.add(it);
        return it;
    }

    // ---- focus ----

    void key(int code) {
        if (items.isEmpty()) return;
        Item at = items.get(focus);
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                go(at.line - 1, at.column);
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                go(at.line + 1, at.column);
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (at.column > 0) go(at.line, at.column - 1);
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                go(at.line, at.column + 1);
                break;
            default:
                if (at.action != null) at.action.run();
        }
    }

    /** To the item on {@code line} nearest {@code column}; nowhere if the line has none that far right. */
    private void go(int line, int column) {
        int best = -1;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.line == line && it.column <= column) best = i;
        }
        if (best < 0 || best == focus) return;
        focus = best;
        paint();
        View v = items.get(best).view;
        // The first item brings the header back into view.
        android.graphics.Rect r = new android.graphics.Rect(0, best == 0 ? -px(200) : -px(40), v.getWidth(), v.getHeight() + px(40));
        list.offsetDescendantRectToMyCoords(v, r);
        int top = face.getScrollY(), h = face.getHeight();
        if (r.top < top) face.smoothScrollTo(0, Math.max(0, r.top));
        else if (r.bottom > top + h) face.smoothScrollTo(0, r.bottom - h);
    }

    /** How many items the page has so far. */
    int count() {
        return items.size();
    }

    private void paint() {
        for (int i = 0; i < items.size(); i++) items.get(i).paint(i == focus);
    }

    // ---- typing ----

    interface Typed {
        void done(String words);
    }

    boolean isEditing() {
        return editing != null;
    }

    /** Turns {@code it}'s value into a text field with the TV's keyboard; {@code done} gets the words. */
    void edit(Item it, String now, Typed done) {
        stopEditing();
        EditText e = new EditText(getContext());
        style(e, 26, 500, INK);
        e.setBackground(null);
        e.setPadding(0, 0, 0, 0);
        e.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setText(now);
        e.setSelection(now.length());
        it.value.setVisibility(GONE);
        ((ViewGroup) it.view).addView(e, new LinearLayout.LayoutParams(px(300), -2));
        editing = e;
        e.setTag(it);
        e.setOnEditorActionListener((v, action, key) -> {
            String words = v.getText().toString().trim();
            stopEditing();
            if (!words.isEmpty() && !words.equals(now)) done.done(words);
            return true;
        });
        e.requestFocus();
        e.post(() -> keyboard().showSoftInput(e, 0));
    }

    private void stopEditing() {
        if (editing == null) return;
        EditText e = editing;
        editing = null;
        keyboard().hideSoftInputFromWindow(e.getWindowToken(), 0);
        ((Item) e.getTag()).value.setVisibility(VISIBLE);
        ((ViewGroup) e.getParent()).removeView(e);
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
    }
}
