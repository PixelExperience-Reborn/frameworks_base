/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.display.mode;

import android.annotation.Nullable;
import android.hardware.display.DisplayManager;
import android.util.SparseBooleanArray;
import android.view.Display;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.server.display.feature.flags.Flags;

import java.io.PrintWriter;

/**
 * Caps the physical refresh rate of a display while it dozes, on the always-on display and in
 * doze pulses, to {@code config_maxRefreshRateInDoze}. The refresh rate the user chose and app
 * requests only apply to the awake display.
 *
 * <p>The vote is {@link Vote#PRIORITY_DOZE}, so only the UDFPS vote is above it: a finger on an
 * under-display sensor still gets the refresh rate the sensor needs. A physical vote also caps
 * the render frame rate. When the display has no mode at or below the configured rate, the cap
 * is its lowest refresh rate instead, so the vote never leaves the display without a mode.
 */
final class DozeObserver implements DisplayManager.DisplayListener {
    private final VotesStorage mVotesStorage;
    private final DisplayModeDirector.Injector mInjector;
    private final float mMaxRefreshRate;

    private final Object mLock = new Object();
    // Displays with a doze vote.
    @GuardedBy("mLock")
    private final SparseBooleanArray mDozeStateByDisplay = new SparseBooleanArray();

    /**
     * @param maxRefreshRate the highest physical refresh rate of a dozing display; 0 or less
     *                       leaves dozing displays to the other votes.
     */
    DozeObserver(VotesStorage votesStorage, DisplayModeDirector.Injector injector,
            float maxRefreshRate) {
        mVotesStorage = votesStorage;
        mInjector = injector;
        mMaxRefreshRate = maxRefreshRate;
    }

    void observe() {
        if (!isEnabled()) {
            return;
        }
        long events = DisplayManager.EVENT_TYPE_DISPLAY_ADDED
                | DisplayManager.EVENT_TYPE_DISPLAY_CHANGED
                | DisplayManager.EVENT_TYPE_DISPLAY_REMOVED;
        if (Flags.displayListenerPerformanceImprovements()) {
            // With this flag display state changes are their own event.
            events |= DisplayManager.EVENT_TYPE_DISPLAY_STATE;
        }
        mInjector.registerDisplayListener(this, BackgroundThread.getHandler(), events);

        synchronized (mLock) {
            for (Display d : mInjector.getDisplays()) {
                updateVoteLocked(d.getDisplayId(), d);
            }
        }
    }

    private boolean isEnabled() {
        return mMaxRefreshRate > 0f;
    }

    @Override
    public void onDisplayAdded(int displayId) {
        synchronized (mLock) {
            updateVoteLocked(displayId, mInjector.getDisplay(displayId));
        }
    }

    @Override
    public void onDisplayChanged(int displayId) {
        synchronized (mLock) {
            updateVoteLocked(displayId, mInjector.getDisplay(displayId));
        }
    }

    @Override
    public void onDisplayRemoved(int displayId) {
        synchronized (mLock) {
            if (mDozeStateByDisplay.get(displayId)) {
                mVotesStorage.updateVote(displayId, Vote.PRIORITY_DOZE, null);
            }
            mDozeStateByDisplay.delete(displayId);
        }
    }

    @GuardedBy("mLock")
    private void updateVoteLocked(int displayId, @Nullable Display display) {
        final boolean dozing = display != null && mInjector.isDozeState(display);
        final boolean known = mDozeStateByDisplay.indexOfKey(displayId) >= 0;
        if (known && mDozeStateByDisplay.get(displayId) == dozing) {
            return;
        }
        mDozeStateByDisplay.put(displayId, dozing);
        if (dozing) {
            mVotesStorage.updateVote(displayId, Vote.PRIORITY_DOZE,
                    Vote.forPhysicalRefreshRates(0f, maxRefreshRateFor(display)));
        } else if (known) {
            mVotesStorage.updateVote(displayId, Vote.PRIORITY_DOZE, null);
        }
    }

    private float maxRefreshRateFor(Display display) {
        float lowest = Float.POSITIVE_INFINITY;
        for (Display.Mode mode : display.getSupportedModes()) {
            lowest = Math.min(lowest, mode.getRefreshRate());
        }
        return lowest == Float.POSITIVE_INFINITY ? mMaxRefreshRate
                : Math.max(mMaxRefreshRate, lowest);
    }

    void dump(PrintWriter pw) {
        pw.println("  DozeObserver");
        pw.println("    mMaxRefreshRate=" + mMaxRefreshRate);
        synchronized (mLock) {
            pw.println("    mDozeStateByDisplay:");
            for (int i = 0; i < mDozeStateByDisplay.size(); i++) {
                pw.println("      " + mDozeStateByDisplay.keyAt(i) + " -> "
                        + mDozeStateByDisplay.valueAt(i));
            }
        }
    }
}
