/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.display.mode;

import static com.google.common.truth.Truth.assertThat;

import android.hardware.display.DisplayManagerGlobal;
import android.view.Display;
import android.view.DisplayInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class DozeObserverTest {

    private static final float FLOAT_TOLERANCE = 0.01f;
    private static final int DISPLAY_ID = 1;

    private final VotesStorage mStorage = new VotesStorage(() -> { }, null);
    private final FakesInjector mInjector = new FakesInjector();

    @Test
    public void testCapsRefreshRateWhileDozing() {
        mInjector.mDozeState = true;
        createObserver(60).observe();

        assertCap(60);
    }

    @Test
    public void testNoVoteWhileAwake() {
        createObserver(60).observe();

        assertThat(mStorage.getVotes(DISPLAY_ID).get(Vote.PRIORITY_DOZE)).isNull();
    }

    @Test
    public void testFollowsDisplayState() {
        DozeObserver observer = createObserver(60);
        observer.observe();

        mInjector.mDozeState = true;
        observer.onDisplayChanged(DISPLAY_ID);
        assertCap(60);

        mInjector.mDozeState = false;
        observer.onDisplayChanged(DISPLAY_ID);
        assertThat(mStorage.getVotes(DISPLAY_ID).get(Vote.PRIORITY_DOZE)).isNull();
    }

    @Test
    public void testRemovesVoteWithDisplay() {
        mInjector.mDozeState = true;
        DozeObserver observer = createObserver(60);
        observer.observe();

        observer.onDisplayRemoved(DISPLAY_ID);

        assertThat(mStorage.getVotes(DISPLAY_ID).get(Vote.PRIORITY_DOZE)).isNull();
    }

    @Test
    public void testCapIsAtLeastLowestRefreshRate() {
        mInjector.mDozeState = true;
        createObserver(30).observe();

        assertCap(60);
    }

    @Test
    public void testDisabledWithoutLimit() {
        mInjector.mDozeState = true;
        DozeObserver observer = createObserver(0);
        observer.observe();
        observer.onDisplayChanged(DISPLAY_ID);

        assertThat(mStorage.getVotes(DISPLAY_ID).get(Vote.PRIORITY_DOZE)).isNull();
    }

    @Test
    public void testDozeVoteIsBelowUdfpsOnly() {
        assertThat(Vote.PRIORITY_DOZE).isGreaterThan(
                Vote.PRIORITY_AUTH_OPTIMIZER_RENDER_FRAME_RATE);
        assertThat(Vote.PRIORITY_DOZE).isGreaterThan(
                Vote.PRIORITY_USER_SETTING_PEAK_REFRESH_RATE);
        assertThat(Vote.PRIORITY_DOZE).isGreaterThan(
                Vote.PRIORITY_USER_SETTING_MIN_RENDER_FRAME_RATE);
        assertThat(Vote.PRIORITY_UDFPS).isEqualTo(Vote.PRIORITY_DOZE + 1);
        assertThat(Vote.MAX_PRIORITY).isEqualTo(Vote.PRIORITY_UDFPS);
    }

    private DozeObserver createObserver(float maxRefreshRate) {
        return new DozeObserver(mStorage, mInjector, maxRefreshRate);
    }

    private void assertCap(float maxRefreshRate) {
        Vote vote = mStorage.getVotes(DISPLAY_ID).get(Vote.PRIORITY_DOZE);
        assertThat(vote).isInstanceOf(CombinedVote.class);
        RefreshRateVote.PhysicalVote physicalVote =
                (RefreshRateVote.PhysicalVote) ((CombinedVote) vote).mVotes.get(0);
        assertThat(physicalVote.mMinRefreshRate).isWithin(FLOAT_TOLERANCE).of(0);
        assertThat(physicalVote.mMaxRefreshRate).isWithin(FLOAT_TOLERANCE).of(maxRefreshRate);
    }

    private static Display createDisplayWithModes(int id, float... refreshRates) {
        DisplayInfo info = new DisplayInfo();
        info.type = Display.TYPE_INTERNAL;
        info.supportedModes = new Display.Mode[refreshRates.length];
        for (int i = 0; i < refreshRates.length; i++) {
            info.supportedModes[i] = new Display.Mode(/* modeId= */ i + 1, 1440, 3200,
                    refreshRates[i]);
        }
        info.defaultModeId = 1;
        info.modeId = 1;
        return new Display(DisplayManagerGlobal.getInstance(), id, info,
                InstrumentationRegistry.getInstrumentation().getContext().getResources());
    }

    private static class FakesInjector extends DisplayModeDirectorTest.FakesInjector {
        private final Display mDisplay = createDisplayWithModes(DISPLAY_ID, 60, 90, 120);
        private boolean mDozeState = false;

        @Override
        public Display getDisplay(int displayId) {
            return displayId == DISPLAY_ID ? mDisplay : null;
        }

        @Override
        public Display[] getDisplays() {
            return new Display[] { mDisplay };
        }

        @Override
        public boolean isDozeState(Display d) {
            return mDozeState;
        }
    }
}
