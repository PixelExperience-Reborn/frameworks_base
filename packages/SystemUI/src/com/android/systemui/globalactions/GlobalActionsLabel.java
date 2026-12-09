/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.globalactions;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.widget.TextView;

import com.android.internal.annotations.VisibleForTesting;

/**
 * Label of a power menu action (global_actions_grid_item_lite): one line that scrolls for as
 * long as the menu is shown.
 *
 * <p>TextView's marquee only scrolls a text longer than its line, so in a menu with long and
 * short labels some moved and some stood still. This label scrolls whatever the length of its
 * text, and the labels of a menu scroll together: they pause, start, move at the same speed over
 * the same distance and stop at the same time, see {@link #scrollTogether}. A text that fits its
 * line rests centred, a longer one rests at its start. The text stays inside the label, with
 * faded edges, so it never runs into the label next to it.
 */
public class GlobalActionsLabel extends TextView {
    /** Pause with the text at rest before each pass, as TextView's marquee. */
    @VisibleForTesting
    static final long PAUSE_MS = 1200;
    /** Scroll speed, as TextView's marquee. */
    private static final float SPEED_DP_PER_SECOND = 30f;

    private final float mSpeedPxPerMs;
    private final Runnable mInvalidate = this::invalidate;
    /** When the labels started to scroll, in AnimationUtils.currentAnimationTimeMillis time. */
    private long mStartTime = -1;
    /** Width of the longest text of the labels that scroll with this one. */
    private float mGroupTextWidth;

    public GlobalActionsLabel(Context context) {
        this(context, null);
    }

    public GlobalActionsLabel(Context context, AttributeSet attrs) {
        this(context, attrs, android.R.attr.textViewStyle);
    }

    public GlobalActionsLabel(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mSpeedPxPerMs = SPEED_DP_PER_SECOND * getResources().getDisplayMetrics().density / 1000f;
        setHorizontalFadingEdgeEnabled(true);
    }

    /**
     * Makes the labels of the actions in a power menu scroll together, from startTime on, in
     * AnimationUtils.currentAnimationTimeMillis time: they all move over the distance that the
     * longest of them needs.
     */
    static void scrollTogether(ViewGroup list, long startTime) {
        float widest = 0f;
        for (int i = 0; i < list.getChildCount(); i++) {
            final GlobalActionsLabel label = labelOf(list.getChildAt(i));
            if (label != null) {
                widest = Math.max(widest, label.getTextWidth());
            }
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            final GlobalActionsLabel label = labelOf(list.getChildAt(i));
            if (label != null) {
                label.setScrollGroup(startTime, widest);
            }
        }
    }

    private static GlobalActionsLabel labelOf(View item) {
        final View label = item.findViewById(com.android.internal.R.id.message);
        return label instanceof GlobalActionsLabel ? (GlobalActionsLabel) label : null;
    }

    @VisibleForTesting
    long getStartTime() {
        return mStartTime;
    }

    @VisibleForTesting
    float getGroupTextWidth() {
        return mGroupTextWidth;
    }

    private void setScrollGroup(long startTime, float groupTextWidth) {
        if (mStartTime != startTime || mGroupTextWidth != groupTextWidth) {
            mStartTime = startTime;
            mGroupTextWidth = groupTextWidth;
            invalidate();
        }
    }

    @Override
    public void setEllipsize(TextUtils.TruncateAt where) {
        // The label draws its text itself, scrolling: TextView shall neither cut it nor run a
        // marquee of its own (GlobalActionsItem.setMarquee asks for one).
        super.setEllipsize(null);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mInvalidate);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final CharSequence text = getText();
        final int lineWidth = getLineWidth();
        if (getLayout() == null || TextUtils.isEmpty(text) || lineWidth <= 0) {
            super.onDraw(canvas);
            return;
        }
        final long now = AnimationUtils.currentAnimationTimeMillis();
        if (mStartTime < 0) {
            // Not in a menu that scrolls its labels together: scroll from the first frame on.
            mStartTime = now;
        }
        final float textWidth = getTextWidth();
        final boolean rtl = isRtlText();
        final float distance = getPassDistance(lineWidth, textWidth, mGroupTextWidth);
        final float scroll = getScroll(now - mStartTime, distance);
        final float x = getRestPosition(lineWidth, textWidth, rtl) + (rtl ? scroll : -scroll);

        final TextPaint paint = getPaint();
        paint.setColor(getCurrentTextColor());
        paint.drawableState = getDrawableState();
        final float left = getScrollX() + getCompoundPaddingLeft();
        final float baseline = getScrollY() + getBaseline();
        canvas.save();
        canvas.clipRect(left, getScrollY(), left + lineWidth, getScrollY() + getHeight());
        canvas.drawText(text, 0, text.length(), left + x, baseline, paint);
        if (scroll > 0f) {
            // The text comes round again: its repeat follows it one pass behind.
            final float repeat = x + (rtl ? -distance : distance);
            canvas.drawText(text, 0, text.length(), left + repeat, baseline, paint);
        }
        canvas.restore();

        scheduleNextFrame(now - mStartTime, distance);
    }

    private void scheduleNextFrame(long elapsed, float distance) {
        removeCallbacks(mInvalidate);
        if (!isAttachedToWindow() || !scrolls()) {
            return;
        }
        final long phase = getPhase(elapsed, distance);
        if (phase < PAUSE_MS) {
            // At rest: nothing to draw until the next pass starts.
            postDelayed(mInvalidate, PAUSE_MS - phase);
        } else {
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected float getLeftFadingEdgeStrength() {
        return getEdgeStrength(true);
    }

    @Override
    protected float getRightFadingEdgeStrength() {
        return getEdgeStrength(false);
    }

    /** The edges fade while the text passes them, and at rest where the text is cut. */
    private float getEdgeStrength(boolean leftEdge) {
        final int lineWidth = getLineWidth();
        if (getLayout() == null || TextUtils.isEmpty(getText()) || lineWidth <= 0) {
            return 0f;
        }
        final float textWidth = getTextWidth();
        if (mStartTime >= 0) {
            final long elapsed = AnimationUtils.currentAnimationTimeMillis() - mStartTime;
            if (getScroll(elapsed, getPassDistance(lineWidth, textWidth, mGroupTextWidth)) > 0f) {
                return 1f;
            }
        }
        final float rest = getRestPosition(lineWidth, textWidth, isRtlText());
        if (leftEdge) {
            return rest < 0f ? 1f : 0f;
        }
        return rest + textWidth > lineWidth ? 1f : 0f;
    }

    private int getLineWidth() {
        return getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight();
    }

    private float getTextWidth() {
        final CharSequence text = getText();
        return TextUtils.isEmpty(text) ? 0f : Layout.getDesiredWidth(text, getPaint());
    }

    private boolean isRtlText() {
        final Layout layout = getLayout();
        return layout != null && layout.getLineCount() > 0
                && layout.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT;
    }

    /** Whether labels scroll: not when the user turned animations off. */
    private static boolean scrolls() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    /** Where the text rests on its line: centred when it fits, else at its start. */
    @VisibleForTesting
    static float getRestPosition(int lineWidth, float textWidth, boolean rtl) {
        if (textWidth <= lineWidth) {
            return (lineWidth - textWidth) / 2f;
        }
        return rtl ? lineWidth - textWidth : 0f;
    }

    /**
     * Distance of one pass, after which the repeat of the text is where the text was: as long as
     * the longest text of the group or the line, whichever is longer, plus a third of the line
     * between the text and its repeat, as TextView's marquee.
     */
    @VisibleForTesting
    static float getPassDistance(int lineWidth, float textWidth, float groupTextWidth) {
        return Math.max(Math.max(textWidth, groupTextWidth), lineWidth) + lineWidth / 3f;
    }

    /** Time into the current pass, the pause included. */
    private long getPhase(long elapsed, float distance) {
        if (elapsed < 0) {
            return 0;
        }
        return elapsed % (PAUSE_MS + getScrollDuration(distance));
    }

    private long getScrollDuration(float distance) {
        return Math.max(1L, (long) Math.ceil(distance / mSpeedPxPerMs));
    }

    /** How far the text has moved from where it rests, after elapsed milliseconds. */
    @VisibleForTesting
    float getScroll(long elapsed, float distance) {
        if (!scrolls() || distance <= 0f) {
            return 0f;
        }
        final long phase = getPhase(elapsed, distance);
        if (phase < PAUSE_MS) {
            return 0f;
        }
        return Math.min(distance, (phase - PAUSE_MS) * mSpeedPxPerMs);
    }
}
