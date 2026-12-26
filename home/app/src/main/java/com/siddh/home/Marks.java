package com.siddh.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Draws the scores in a caption ({@link GoodWatch#scores}) with their logos: "IMDb 8.0" and
 * "Rotten Tomatoes 83%" as the logo and the number. Rotten Tomatoes' own marks: a tomato from 60%,
 * a splat below; popcorn, or a spilt box, when only the audience has scored it.
 */
final class Marks {
    private static final Pattern SCORE = Pattern.compile("IMDb (?=\\d)|Rotten Tomatoes (audience )?(?=(\\d+)%)");

    private Marks() {}

    static CharSequence with(Context c, String caption, int height) {
        SpannableStringBuilder out = new SpannableStringBuilder(caption);
        Matcher m = SCORE.matcher(caption);
        while (m.find()) {
            Drawable d = c.getDrawable(m.group(2) == null ? R.drawable.mark_imdb
                    : rotten(m.group(1) != null, Integer.parseInt(m.group(2))));
            d.setBounds(0, 0, Math.round(height * d.getIntrinsicWidth() / (float) d.getIntrinsicHeight()), height);
            out.setSpan(new Mark(d, height / 3), m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private static int rotten(boolean audience, int score) {
        if (audience) return score >= 60 ? R.drawable.mark_rt_liked : R.drawable.mark_rt_disliked;
        return score >= 60 ? R.drawable.mark_rt_fresh : R.drawable.mark_rt_rotten;
    }

    /** A picture in place of its words, centred on the figures beside it. */
    private static final class Mark extends ReplacementSpan {
        private final Drawable art;
        private final int gap;

        Mark(Drawable art, int gap) {
            this.art = art;
            this.gap = gap;
        }

        @Override public int getSize(Paint p, CharSequence t, int start, int end, Paint.FontMetricsInt fm) {
            return art.getBounds().width() + gap;
        }

        @Override public void draw(Canvas canvas, CharSequence t, int start, int end, float x, int top, int y, int bottom, Paint p) {
            canvas.save();
            // Figures are about 0.7 of the text size tall.
            canvas.translate(x, y - p.getTextSize() * 0.35f - art.getBounds().height() / 2f);
            art.draw(canvas);
            canvas.restore();
        }
    }
}
