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

package com.android.server.biometrics.sensors.face.miui;

import android.os.SystemClock;

/**
 * Lockout of one user, kept by the HAL as the face HAL contract asks: after
 * {@link #TIMED_THRESHOLD} rejections in a row face authentication is refused for
 * {@link #TIMED_DURATION_MS}, after {@link #PERMANENT_THRESHOLD} it is refused until the user
 * proves their screen lock (resetLockout). These are the thresholds the framework used for
 * sensors before the HAL took the lockout over.
 *
 * <p>Not thread safe: used on the HAL handler only.
 */
final class MiuiFaceLockout {
    static final int TIMED_THRESHOLD = 5;
    static final int PERMANENT_THRESHOLD = 20;
    static final long TIMED_DURATION_MS = 30_000;

    static final int NONE = 0;
    static final int TIMED = 1;
    static final int PERMANENT = 2;

    private int mFailures;
    private int mTimedFailures;
    private long mTimedUntil;
    private boolean mPermanent;

    /** NONE, TIMED or PERMANENT at this moment. */
    int getMode() {
        if (mPermanent) {
            return PERMANENT;
        }
        return getRemainingMs() > 0 ? TIMED : NONE;
    }

    long getRemainingMs() {
        return mTimedUntil == 0 ? 0 : Math.max(0, mTimedUntil - SystemClock.elapsedRealtime());
    }

    /**
     * Counts a rejection and returns the lockout it starts: NONE, TIMED or PERMANENT.
     */
    int addFailure() {
        mFailures++;
        mTimedFailures++;
        if (mFailures >= PERMANENT_THRESHOLD) {
            mPermanent = true;
            mTimedUntil = 0;
            return PERMANENT;
        }
        if (mTimedFailures >= TIMED_THRESHOLD) {
            mTimedFailures = 0;
            mTimedUntil = SystemClock.elapsedRealtime() + TIMED_DURATION_MS;
            return TIMED;
        }
        return NONE;
    }

    /** The timed lockout ran out; the count towards the permanent lockout stays. */
    void onTimedLockoutExpired() {
        mTimedUntil = 0;
    }

    /** A successful authentication or a proof of the screen lock clears everything. */
    void reset() {
        mFailures = 0;
        mTimedFailures = 0;
        mTimedUntil = 0;
        mPermanent = false;
    }

    boolean isClear() {
        return mFailures == 0 && !mPermanent && mTimedUntil == 0;
    }
}
