/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.globalactions;

import static com.google.common.truth.Truth.assertThat;

import android.animation.ValueAnimator;
import android.widget.LinearLayout;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.systemui.SysuiTestCase;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class GlobalActionsLabelTest extends SysuiTestCase {
    private static final int LINE_WIDTH = 300;

    private float mDurationScale;
    private GlobalActionsLabel mLabel;

    @Before
    public void setUp() {
        // The labels stand still when animations are off, as on some test devices.
        mDurationScale = ValueAnimator.getDurationScale();
        ValueAnimator.setDurationScale(1f);
        mLabel = new GlobalActionsLabel(mContext);
    }

    @After
    public void tearDown() {
        ValueAnimator.setDurationScale(mDurationScale);
    }

    @Test
    public void textThatFits_isNotTooLong() {
        assertThat(GlobalActionsLabel.isTooLong(LINE_WIDTH, 100f)).isFalse();
        assertThat(GlobalActionsLabel.isTooLong(LINE_WIDTH, LINE_WIDTH)).isFalse();
    }

    @Test
    public void longerText_isTooLong() {
        assertThat(GlobalActionsLabel.isTooLong(LINE_WIDTH, LINE_WIDTH + 1f)).isTrue();
    }

    @Test
    public void restPosition_textThatFits_isCentred() {
        assertThat(GlobalActionsLabel.getRestPosition(LINE_WIDTH, 100f, false)).isEqualTo(100f);
        assertThat(GlobalActionsLabel.getRestPosition(LINE_WIDTH, 100f, true)).isEqualTo(100f);
    }

    @Test
    public void restPosition_longerText_restsAtItsStart() {
        assertThat(GlobalActionsLabel.getRestPosition(LINE_WIDTH, 400f, false)).isEqualTo(0f);
        assertThat(GlobalActionsLabel.getRestPosition(LINE_WIDTH, 400f, true)).isEqualTo(-100f);
    }

    @Test
    public void passDistance_isTheSameForEveryLabelOfAGroup() {
        final float shortLabel = GlobalActionsLabel.getPassDistance(LINE_WIDTH, 100f, 450f);
        final float longLabel = GlobalActionsLabel.getPassDistance(LINE_WIDTH, 450f, 450f);

        assertThat(shortLabel).isEqualTo(longLabel);
        assertThat(longLabel).isEqualTo(450f + LINE_WIDTH);
    }

    @Test
    public void passDistance_textLeavesTheLineBeforeItsRepeatComesIn() {
        final float textWidth = 400f;
        final float distance = GlobalActionsLabel.getPassDistance(LINE_WIDTH, textWidth, 0f);
        // Resting at the start of the line, the text has left it once it moved by its width;
        // its repeat, one pass behind, comes in at the other edge only from then on.
        final float repeatStartWhenTextHasLeft = distance - textWidth;

        assertThat(repeatStartWhenTextHasLeft).isAtLeast((float) LINE_WIDTH);
    }

    @Test
    public void scroll_restsDuringThePause() {
        assertThat(mLabel.getScroll(0, 400f)).isEqualTo(0f);
        assertThat(mLabel.getScroll(GlobalActionsLabel.PAUSE_MS - 1, 400f)).isEqualTo(0f);
    }

    @Test
    public void scroll_movesAfterThePause() {
        final float early = mLabel.getScroll(GlobalActionsLabel.PAUSE_MS + 100, 400f);
        final float later = mLabel.getScroll(GlobalActionsLabel.PAUSE_MS + 200, 400f);

        assertThat(early).isGreaterThan(0f);
        assertThat(later).isGreaterThan(early);
        assertThat(later).isAtMost(400f);
    }

    @Test
    public void scroll_comesRoundAfterOnePass() {
        long elapsed = GlobalActionsLabel.PAUSE_MS;
        float scroll = 0f;
        // Scroll until the pass is over: the text is back at rest, for the next pause.
        while (true) {
            final float next = mLabel.getScroll(elapsed, 400f);
            if (next < scroll) {
                break;
            }
            scroll = next;
            elapsed += 16;
            assertThat(elapsed).isLessThan(60_000L);
        }
        assertThat(mLabel.getScroll(elapsed, 400f)).isEqualTo(0f);
        assertThat(scroll).isWithin(400f / 10f).of(400f);
    }

    @Test
    public void scroll_animationsOff_standsStill() {
        ValueAnimator.setDurationScale(0f);

        assertThat(mLabel.getScroll(GlobalActionsLabel.PAUSE_MS + 1000, 400f)).isEqualTo(0f);
    }

    @Test
    public void scrollTogether_labelsOfAMenuShareTheirStartAndDistance() {
        final GlobalActionsLabel shortLabel = new GlobalActionsLabel(mContext);
        shortLabel.setId(com.android.internal.R.id.message);
        shortLabel.setText("Off");
        final GlobalActionsLabel longLabel = new GlobalActionsLabel(mContext);
        longLabel.setId(com.android.internal.R.id.message);
        longLabel.setText("A label far longer than its line");
        final LinearLayout list = new LinearLayout(mContext);
        list.addView(item(shortLabel));
        list.addView(item(longLabel));

        GlobalActionsLabel.scrollTogether(list, 1234L);

        assertThat(shortLabel.getStartTime()).isEqualTo(1234L);
        assertThat(longLabel.getStartTime()).isEqualTo(1234L);
        assertThat(shortLabel.getGroupTextWidth()).isEqualTo(longLabel.getGroupTextWidth());
        assertThat(longLabel.getGroupTextWidth()).isGreaterThan(0f);
    }

    private LinearLayout item(GlobalActionsLabel label) {
        final LinearLayout item = new LinearLayout(mContext);
        item.addView(label);
        return item;
    }
}
