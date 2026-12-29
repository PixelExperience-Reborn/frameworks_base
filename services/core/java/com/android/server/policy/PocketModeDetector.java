/*
 * Copyright (C) 2026 PixelExperience-Reborn
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.policy;

import android.annotation.IntDef;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Decides from sensor readings whether the device is in a pocket. It only does arithmetic on the
 * readings and times it is given; {@link PocketModeController} owns the sensors and the window.
 *
 * <p>A proximity sensor under the display is not reliable while the display is lit: covered, it
 * reads far for the first moments after the display turns on, and it drops back to far for up to a
 * few seconds. So a far reading alone does not mean that the device is out of the pocket:
 *
 * <ul>
 * <li>After the screen turned on, touches wait ({@link #STATE_CHECKING}) until the first readings
 * settle. Any light above {@link #DARK_LUX}, or a far reading with some light, ends the wait at
 * once, so only a device in the dark waits longer.
 * <li>In the dark a near reading starts pocket mode, even if a far one follows it at once.
 * <li>In the dark a far reading does not end pocket mode. Light does, or a pocket sensor that
 * noticed the device leave the pocket.
 * </ul>
 *
 * <p>The pocket sensor, where there is one, only supports the proximity sensor: it makes the check
 * after the screen turned on wait longer, and holds or ends pocket mode. It does not start pocket
 * mode by itself.
 */
final class PocketModeDetector {
    /** Not in a pocket. */
    static final int STATE_CLEAR = 0;
    /** The screen just turned on, and the sensors did not settle yet. */
    static final int STATE_CHECKING = 1;
    /** In a pocket. */
    static final int STATE_POCKET = 2;

    @IntDef({STATE_CLEAR, STATE_CHECKING, STATE_POCKET})
    @Retention(RetentionPolicy.SOURCE)
    @interface State {}

    /** Above this illuminance, in lux, the device is not in a pocket. */
    static final float DARK_LUX = 15.0f;
    /**
     * At or below this illuminance, in lux, the light sensor may be covered: the light of the
     * display that reflects from the cover stays below it.
     */
    static final float COVERED_LUX = 3.0f;

    /** How long a near reading lasts before pocket mode starts after the screen turned on. */
    static final long NEAR_AFTER_WAKE_MS = 150;
    /** How long it lasts later: a hand reaches over the sensor while the lock screen is in use. */
    static final long NEAR_IN_USE_MS = 500;
    /** How long after the screen turned on a near reading counts as covered since then. */
    static final long SETTLE_MS = 2000;
    /** How long a far reading lasts before it counts. */
    static final long FAR_MS = 300;
    /** How long to wait for a first light reading before going without it. */
    static final long LIGHT_WAIT_MS = 600;
    /** The longest check without a proximity reading, or in the dark without a pocket one. */
    static final long CHECK_TIMEOUT_MS = 1000;
    /**
     * The longest check of all. It gets this long while the pocket sensor reads in a pocket and the
     * proximity sensor does not.
     */
    static final long CHECK_MAX_MS = SETTLE_MS;

    private static final int UNKNOWN = -1;
    private static final int NO = 0;
    private static final int YES = 1;

    /** Every delay from the start, and from a change of the proximity or light reading. */
    private static final long[] START_DELAYS =
            {CHECK_TIMEOUT_MS, CHECK_MAX_MS};
    private static final long[] READING_DELAYS =
            {NEAR_AFTER_WAKE_MS, FAR_MS, NEAR_IN_USE_MS, LIGHT_WAIT_MS};

    private final boolean mHasLightSensor;
    private final boolean mHasPocketSensor;

    @State
    private int mState = STATE_CLEAR;
    private boolean mAfterWake;
    private long mStartMillis;

    private int mNear = UNKNOWN;
    private long mNearChangedMillis;
    /** When the first near reading that came soon after the screen turned on arrived, or -1. */
    private long mCoveredSinceWakeMillis = -1;

    private float mLux = Float.NaN;
    /** Since when there is more light than under a cover, or -1. */
    private long mLitSinceMillis = -1;

    private int mPocketSensor = UNKNOWN;
    /** Whether the pocket sensor went from in a pocket to out of it during pocket mode. */
    private boolean mPocketSensorLeft;

    PocketModeDetector(boolean hasLightSensor, boolean hasPocketSensor) {
        mHasLightSensor = hasLightSensor;
        mHasPocketSensor = hasPocketSensor;
    }

    /**
     * Starts over without readings.
     *
     * @param afterWake whether the screen just turned on: touches wait for the first readings
     */
    void start(long now, boolean afterWake) {
        reset();
        mStartMillis = now;
        mAfterWake = afterWake;
        mState = afterWake ? STATE_CHECKING : STATE_CLEAR;
    }

    /** Stops: not in a pocket. */
    void reset() {
        mState = STATE_CLEAR;
        mAfterWake = false;
        mStartMillis = 0;
        mNear = UNKNOWN;
        mNearChangedMillis = 0;
        mCoveredSinceWakeMillis = -1;
        mLux = Float.NaN;
        mLitSinceMillis = -1;
        mPocketSensor = UNKNOWN;
        mPocketSensorLeft = false;
    }

    void onProximity(long now, boolean near) {
        final int value = near ? YES : NO;
        if (value == mNear) return;
        mNear = value;
        mNearChangedMillis = now;
        if (near && mCoveredSinceWakeMillis < 0 && isSettling(now)) {
            mCoveredSinceWakeMillis = now;
        }
    }

    void onLight(long now, float lux) {
        mLux = lux;
        if (lux <= COVERED_LUX) {
            mLitSinceMillis = -1;
        } else if (mLitSinceMillis < 0) {
            mLitSinceMillis = now;
        }
    }

    void onPocketSensor(boolean inPocket) {
        if (mState == STATE_POCKET && mPocketSensor == YES && !inPocket) {
            mPocketSensorLeft = true;
        } else if (inPocket) {
            mPocketSensorLeft = false;
        }
        mPocketSensor = inPocket ? YES : NO;
    }

    /** Updates the state from the readings so far and returns it. */
    @State
    int evaluate(long now) {
        if (mState == STATE_POCKET) {
            if (isOutOfPocket(now)) {
                mState = STATE_CLEAR;
                // The next near reading starts over: the device is in use now.
                mCoveredSinceWakeMillis = -1;
                mAfterWake = false;
            }
        } else if (isInPocket(now)) {
            mState = STATE_POCKET;
            mPocketSensorLeft = false;
        } else if (mState == STATE_CHECKING && isCheckOver(now)) {
            mState = STATE_CLEAR;
        }
        return mState;
    }

    /** When {@link #evaluate} may return another state without a new reading, or -1. */
    long getNextEvaluationMillis(long now) {
        long next = Long.MAX_VALUE;
        if (mState == STATE_CHECKING) {
            next = nextAfter(now, mStartMillis, START_DELAYS, next);
        }
        if (mNear != UNKNOWN) {
            next = nextAfter(now, mNearChangedMillis, READING_DELAYS, next);
        }
        if (mCoveredSinceWakeMillis >= 0 && mState != STATE_POCKET) {
            next = nextAfter(now, mCoveredSinceWakeMillis, READING_DELAYS, next);
        }
        if (mLitSinceMillis >= 0 && mState == STATE_POCKET) {
            next = nextAfter(now, mLitSinceMillis, READING_DELAYS, next);
        }
        return next == Long.MAX_VALUE ? -1 : next;
    }

    private static long nextAfter(long now, long base, long[] delays, long next) {
        for (long delay : delays) {
            final long time = base + delay;
            if (time > now && time < next) next = time;
        }
        return next;
    }

    private boolean isSettling(long now) {
        return mAfterWake && now - mStartMillis < SETTLE_MS;
    }

    private boolean isBright() {
        return mHasLightSensor && mLux > DARK_LUX;
    }

    /** Whether the light sensor reads as if something covers it. */
    private boolean isBlack() {
        return mHasLightSensor && mLux <= COVERED_LUX;
    }

    private boolean isInPocket(long now) {
        if (isBright()) {
            // Covered, but not dark: a hand, not a pocket.
            return false;
        }
        final long nearFor = mNear == YES ? now - mNearChangedMillis : -1;
        if (mHasLightSensor && Float.isNaN(mLux)) {
            return nearFor >= LIGHT_WAIT_MS;
        }
        if (isBlack() && mCoveredSinceWakeMillis >= 0
                && now - mCoveredSinceWakeMillis >= NEAR_AFTER_WAKE_MS) {
            return true;
        }
        final boolean sinceWake = mAfterWake && mNearChangedMillis - mStartMillis < SETTLE_MS;
        return nearFor >= (sinceWake ? NEAR_AFTER_WAKE_MS : NEAR_IN_USE_MS);
    }

    private boolean isCheckOver(long now) {
        if (isBright() || now - mStartMillis >= CHECK_MAX_MS) return true;
        if (mNear == UNKNOWN) return now - mStartMillis >= CHECK_TIMEOUT_MS;
        if (mNear == YES) return false;
        if (!mHasLightSensor) return true;
        if (!Float.isNaN(mLux) && !isBlack()) return true;
        if (mPocketSensor == YES) return false;
        if (mHasPocketSensor && mPocketSensor == UNKNOWN) {
            return now - mStartMillis >= CHECK_TIMEOUT_MS;
        }
        return now - mNearChangedMillis >= FAR_MS;
    }

    private boolean isOutOfPocket(long now) {
        if (mNear != NO) return false;
        if (isBright()) return true;
        if (mPocketSensor == YES) return false;
        final long farFor = now - mNearChangedMillis;
        if (!mHasLightSensor || Float.isNaN(mLux)) return farFor >= FAR_MS;
        if (isBlack()) return mPocketSensorLeft && farFor >= FAR_MS;
        return farFor >= FAR_MS && now - mLitSinceMillis >= FAR_MS;
    }

    @Override
    public String toString() {
        return "state=" + stateToString(mState) + " near=" + mNear + " lux=" + mLux
                + " pocketSensor=" + mPocketSensor;
    }

    private static String stateToString(@State int state) {
        switch (state) {
            case STATE_CLEAR:
                return "clear";
            case STATE_CHECKING:
                return "checking";
            case STATE_POCKET:
                return "pocket";
            default:
                return Integer.toString(state);
        }
    }
}
