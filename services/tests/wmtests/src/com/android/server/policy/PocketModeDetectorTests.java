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

import static com.android.server.policy.PocketModeDetector.STATE_CHECKING;
import static com.android.server.policy.PocketModeDetector.STATE_CLEAR;
import static com.android.server.policy.PocketModeDetector.STATE_POCKET;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.filters.SmallTest;

import org.junit.Test;

/**
 * Tests for {@link PocketModeDetector}. The recorded readings come from a proximity and light
 * sensor under the display of a phone, in milliseconds after the screen started turning on.
 *
 * Build/Install/Run:
 *  atest WmTests:PocketModeDetectorTests
 */
@SmallTest
public class PocketModeDetectorTests {
    /** Covered: near for 136 ms, then far although nothing moved. */
    private static final String COVERED_NEAR_FLICKERS =
            "24 lux 0;217 far;217 near;353 far;676 lux 2;875 lux 0";
    /** Covered: pocket mode starts, then a far reading that lasts until the screen turns off. */
    private static final String COVERED_FAR_WHILE_LOCKED =
            "40 lux 0;108 far;129 near;458 lux 2.9;459 far;658 lux 0;768 lux 1.2;879 lux 0";
    /** Covered: the near reading comes a second late. */
    private static final String COVERED_NEAR_LATE =
            "33 lux 0;98 far;400 lux 2.5;700 lux 0;1131 near;1300 lux 1;1500 lux 0";
    /** Covered: no near reading at all. */
    private static final String COVERED_NEVER_NEAR =
            "33 lux 0;111 far;400 lux 2.3;700 lux 1.2;1000 lux 1;1300 lux 0";
    /** Covered for two seconds, then uncovered in a dim room. */
    private static final String UNCOVERED_LATER =
            "28 lux 0;76 far;135 near;689 lux 1.8;698 far;892 lux 0;2102 lux 2.6;2304 lux 37.1;"
                    + "2413 lux 10.6;2486 lux 6.1;2653 lux 5.4";
    /** Not covered, in a dim room. */
    private static final String IN_HAND_DIM = "34 lux 5;115 far;400 lux 7.6;700 lux 6.5;900 lux 5";

    private final PocketModeDetector mDetector =
            new PocketModeDetector(true /* hasLightSensor */, true /* hasPocketSensor */);
    private long mNextEvaluation = -1;
    private long mNow = -1;

    @Test
    public void coveredNearFlickers_locksAndStaysLocked() {
        wake();
        play(COVERED_NEAR_FLICKERS, 366);
        assertEquals(STATE_CHECKING, state());
        play(COVERED_NEAR_FLICKERS, 367);
        assertEquals(STATE_POCKET, state());
        play(COVERED_NEAR_FLICKERS, 3000);
        assertEquals(STATE_POCKET, state());
    }

    @Test
    public void coveredFarWhileLocked_staysLocked() {
        wake();
        play(COVERED_FAR_WHILE_LOCKED, 279);
        assertEquals(STATE_POCKET, state());
        play(COVERED_FAR_WHILE_LOCKED, 3200);
        assertEquals(STATE_POCKET, state());
    }

    @Test
    public void coveredNearLate_pocketSensorKeepsChecking() {
        wake();
        play("0 pocket;" + COVERED_NEAR_LATE, 1130);
        assertEquals(STATE_CHECKING, state());
        play(COVERED_NEAR_LATE, 1281);
        assertEquals(STATE_POCKET, state());
    }

    @Test
    public void coveredNearLate_withoutPocketSensor_locksLater() {
        final PocketModeDetector detector = new PocketModeDetector(true, false);
        detector.start(0, true);
        detector.onLight(33, 0);
        detector.onProximity(98, false);
        assertEquals(STATE_CHECKING, detector.evaluate(397));
        assertEquals(STATE_CLEAR, detector.evaluate(398));
        detector.onProximity(1131, true);
        assertEquals(STATE_CLEAR, detector.evaluate(1280));
        assertEquals(STATE_POCKET, detector.evaluate(1281));
    }

    @Test
    public void coveredNeverNear_checkEnds() {
        wake();
        play("0 pocket;" + COVERED_NEVER_NEAR, PocketModeDetector.CHECK_MAX_MS - 1);
        assertEquals(STATE_CHECKING, state());
        play(COVERED_NEVER_NEAR, PocketModeDetector.CHECK_MAX_MS);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void uncoveredLater_lightUnlocksAtOnce() {
        wake();
        play(UNCOVERED_LATER, 2303);
        assertEquals(STATE_POCKET, state());
        play(UNCOVERED_LATER, 2304);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void inHandDim_checkEndsWithFirstReading() {
        wake();
        play(IN_HAND_DIM, 114);
        assertEquals(STATE_CHECKING, state());
        play(IN_HAND_DIM, 115);
        assertEquals(STATE_CLEAR, state());
        play(IN_HAND_DIM, 5000);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void inHandBright_checkEndsWithLight() {
        wake();
        play("30 lux 120;100 near", 29);
        assertEquals(STATE_CHECKING, state());
        play("30 lux 120;100 near", 5000);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void inHandInTheDark_checkEndsSoon() {
        wake();
        play("30 lux 0;100 far;120 out", 399);
        assertEquals(STATE_CHECKING, state());
        play("30 lux 0;100 far;120 out", 400);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void noReadings_checkEnds() {
        wake();
        play("", PocketModeDetector.CHECK_TIMEOUT_MS - 1);
        assertEquals(STATE_CHECKING, state());
        play("", PocketModeDetector.CHECK_TIMEOUT_MS);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void restlessProximityWithoutLight_checkEnds() {
        wake();
        play("0 pocket", 0);
        for (long time = 100; time + 199 < PocketModeDetector.CHECK_MAX_MS; time += 200) {
            play(time + " near;" + (time + 100) + " far", time + 199);
            assertEquals(STATE_CHECKING, state());
        }
        play("", PocketModeDetector.CHECK_MAX_MS);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void silentPocketSensor_checkEnds() {
        wake();
        play("30 lux 0;100 far", PocketModeDetector.CHECK_TIMEOUT_MS);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void locked_leavesPocketInTheDark() {
        wake();
        play("30 lux 0;60 pocket;100 near;1000 far;1100 out", 1299);
        assertEquals(STATE_POCKET, state());
        play("30 lux 0;60 pocket;100 near;1000 far;1100 out", 1300);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void locked_leavesPocketInADimRoom() {
        wake();
        play("30 lux 0;100 near;1000 far;1050 lux 6", 1349);
        assertEquals(STATE_POCKET, state());
        play("30 lux 0;100 near;1000 far;1050 lux 6", 1350);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void inUse_handOverSensorDoesNotLock() {
        mDetector.start(0, false /* afterWake */);
        play("30 lux 6;100 far;3000 near;3400 far", 5000);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void inUse_putInPocketLocks() {
        mDetector.start(0, false /* afterWake */);
        play("30 lux 200;100 far;3000 lux 0;3000 near", 3499);
        assertEquals(STATE_CLEAR, state());
        play("30 lux 200;100 far;3000 lux 0;3000 near", 3500);
        assertEquals(STATE_POCKET, state());
    }

    @Test
    public void pocketSensorAlone_doesNotLock() {
        wake();
        play("30 lux 0;60 pocket;100 far", 10000);
        assertEquals(STATE_CLEAR, state());
    }

    @Test
    public void noLightSensor_followsProximity() {
        final PocketModeDetector detector = new PocketModeDetector(false, false);
        detector.start(0, true);
        detector.onProximity(100, true);
        assertEquals(STATE_CHECKING, detector.evaluate(249));
        assertEquals(STATE_POCKET, detector.evaluate(250));
        detector.onProximity(1000, false);
        assertEquals(STATE_POCKET, detector.evaluate(1299));
        assertEquals(STATE_CLEAR, detector.evaluate(1300));
    }

    private void wake() {
        mDetector.start(0, true /* afterWake */);
    }

    private int state() {
        return mDetector.evaluate(mNow);
    }

    /**
     * Gives the detector the readings after the last played time up to {@code until}. It is only
     * evaluated on readings and when it asked to be, as {@link PocketModeController} does, and
     * checked every millisecond that nothing changed in between.
     */
    private void play(String readings, long until) {
        final String[] parts = readings.isEmpty() ? new String[0] : readings.split(";");
        for (long now = mNow + 1; now <= until; now++) {
            boolean evaluate = now == 0 || (mNextEvaluation >= 0 && now >= mNextEvaluation);
            for (String part : parts) {
                final String[] fields = part.split(" ");
                if (Long.parseLong(fields[0]) != now) continue;
                give(now, fields);
                evaluate = true;
            }
            if (evaluate) {
                mDetector.evaluate(now);
                mNextEvaluation = mDetector.getNextEvaluationMillis(now);
                assertTrue(mNextEvaluation == -1 || mNextEvaluation > now);
            }
            final String before = mDetector.toString();
            mDetector.evaluate(now);
            assertEquals("Missed an evaluation at " + now, before, mDetector.toString());
        }
        mNow = until;
    }

    private void give(long now, String[] fields) {
        switch (fields[1]) {
            case "near":
                mDetector.onProximity(now, true);
                break;
            case "far":
                mDetector.onProximity(now, false);
                break;
            case "pocket":
                mDetector.onPocketSensor(true);
                break;
            case "out":
                mDetector.onPocketSensor(false);
                break;
            case "lux":
                mDetector.onLight(now, Float.parseFloat(fields[2]));
                break;
            default:
                throw new IllegalArgumentException(fields[1]);
        }
    }
}
