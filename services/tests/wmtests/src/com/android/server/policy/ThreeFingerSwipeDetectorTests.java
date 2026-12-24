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

import static com.android.server.policy.ThreeFingerSwipeDetector.CLAIM;
import static com.android.server.policy.ThreeFingerSwipeDetector.LAND_WINDOW_MS;
import static com.android.server.policy.ThreeFingerSwipeDetector.MAX_DURATION_MS;
import static com.android.server.policy.ThreeFingerSwipeDetector.NONE;
import static com.android.server.policy.ThreeFingerSwipeDetector.TRIGGER;

import static org.junit.Assert.assertEquals;

import android.view.InputDevice;
import android.view.MotionEvent;

import androidx.test.filters.SmallTest;

import org.junit.Before;
import org.junit.Test;

/**
 * Build/Install/Run:
 *  atest WmTests:ThreeFingerSwipeDetectorTests
 */
@SmallTest
public class ThreeFingerSwipeDetectorTests {
    private static final float SLOP = 20;
    private static final float TRIGGER_DISTANCE = 160;
    private static final float[] X = {300, 500, 700};
    private static final float Y = 800;

    private ThreeFingerSwipeDetector mDetector;
    private long mDownTime;
    private final float[] mDx = new float[3];
    private final float[] mDy = new float[3];

    @Before
    public void setUp() {
        mDetector = new ThreeFingerSwipeDetector(SLOP, TRIGGER_DISTANCE);
        mDownTime = 1000;
    }

    @Test
    public void swipeDown_claimsAtSlop_thenTriggers() {
        landThreeFingers(0, 20, 40);
        assertEquals(NONE, moveAll(40, 0, SLOP / 2));
        assertEquals(CLAIM, moveAll(60, 0, SLOP));
        assertEquals(NONE, moveAll(100, 0, TRIGGER_DISTANCE / 2));
        assertEquals(TRIGGER, moveAll(140, 0, TRIGGER_DISTANCE));
        // Nothing more until the fingers are up.
        assertEquals(NONE, moveAll(160, 0, TRIGGER_DISTANCE * 2));
    }

    @Test
    public void fastSwipe_claimsAndTriggersAtOnce() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM | TRIGGER, moveAll(60, 0, TRIGGER_DISTANCE));
    }

    @Test
    public void slightlySlantedSwipe_triggers() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM | TRIGGER, moveAll(80, TRIGGER_DISTANCE * 0.6f, TRIGGER_DISTANCE));
    }

    @Test
    public void twoFingers_doNothing() {
        send(MotionEvent.ACTION_DOWN, 0, 1, 0);
        send(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 10);
        mDy[0] = mDy[1] = TRIGGER_DISTANCE * 2;
        assertEquals(NONE, send(MotionEvent.ACTION_MOVE, 0, 2, 60));
    }

    @Test
    public void fourthFinger_endsTheGesture() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM, moveAll(40, 0, SLOP));
        send(MotionEvent.ACTION_POINTER_DOWN, 3, 4, 50);
        mDy[0] = mDy[1] = mDy[2] = TRIGGER_DISTANCE * 2;
        assertEquals(NONE, send(MotionEvent.ACTION_MOVE, 0, 3, 80));
    }

    @Test
    public void lateThirdFinger_doesNothing() {
        landThreeFingers(0, 10, LAND_WINDOW_MS + 1);
        assertEquals(NONE, moveAll(LAND_WINDOW_MS + 60, 0, TRIGGER_DISTANCE));
    }

    @Test
    public void fingersMovingBeforeTheThirdLands_doNothing() {
        send(MotionEvent.ACTION_DOWN, 0, 1, 0);
        send(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 10);
        mDy[0] = mDy[1] = SLOP * 2;
        send(MotionEvent.ACTION_MOVE, 0, 2, 20);
        send(MotionEvent.ACTION_POINTER_DOWN, 2, 3, 30);
        assertEquals(NONE, moveAll(80, 0, TRIGGER_DISTANCE + SLOP * 2));
    }

    @Test
    public void swipeUp_doesNothing() {
        landThreeFingers(0, 10, 20);
        assertEquals(NONE, moveAll(60, 0, -SLOP * 2));
        assertEquals(NONE, moveAll(100, 0, TRIGGER_DISTANCE));
    }

    @Test
    public void sidewaysSwipe_doesNothing() {
        landThreeFingers(0, 10, 20);
        assertEquals(NONE, moveAll(60, TRIGGER_DISTANCE, SLOP / 2));
        assertEquals(NONE, moveAll(100, TRIGGER_DISTANCE, TRIGGER_DISTANCE));
    }

    @Test
    public void slowSwipe_doesNotTrigger() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM, moveAll(100, 0, SLOP));
        assertEquals(NONE, moveAll(20 + MAX_DURATION_MS + 1, 0, TRIGGER_DISTANCE));
    }

    @Test
    public void oneFingerBehind_doesNotTriggerUntilItCatchesUp() {
        landThreeFingers(0, 10, 20);
        mDy[0] = mDy[1] = TRIGGER_DISTANCE;
        mDy[2] = SLOP;
        assertEquals(CLAIM, send(MotionEvent.ACTION_MOVE, 0, 3, 80));
        mDy[2] = TRIGGER_DISTANCE;
        assertEquals(TRIGGER, send(MotionEvent.ACTION_MOVE, 0, 3, 120));
    }

    @Test
    public void liftedFinger_endsTheGesture() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM, moveAll(40, 0, SLOP));
        send(MotionEvent.ACTION_POINTER_UP, 2, 3, 60);
        mDy[0] = mDy[1] = TRIGGER_DISTANCE;
        assertEquals(NONE, send(MotionEvent.ACTION_MOVE, 0, 2, 80));
    }

    @Test
    public void cancel_endsTheGesture() {
        landThreeFingers(0, 10, 20);
        mDetector.cancel();
        assertEquals(NONE, moveAll(80, 0, TRIGGER_DISTANCE));
    }

    @Test
    public void nextGesture_worksAgain() {
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM | TRIGGER, moveAll(60, 0, TRIGGER_DISTANCE));
        send(MotionEvent.ACTION_UP, 0, 1, 100);
        mDownTime = 5000;
        resetOffsets();
        landThreeFingers(0, 10, 20);
        assertEquals(CLAIM | TRIGGER, moveAll(60, 0, TRIGGER_DISTANCE));
    }

    private void landThreeFingers(long first, long second, long third) {
        send(MotionEvent.ACTION_DOWN, 0, 1, first);
        send(MotionEvent.ACTION_POINTER_DOWN, 1, 2, second);
        send(MotionEvent.ACTION_POINTER_DOWN, 2, 3, third);
    }

    private int moveAll(long time, float dx, float dy) {
        for (int i = 0; i < 3; i++) {
            mDx[i] = dx;
            mDy[i] = dy;
        }
        return send(MotionEvent.ACTION_MOVE, 0, 3, time);
    }

    private void resetOffsets() {
        for (int i = 0; i < 3; i++) {
            mDx[i] = 0;
            mDy[i] = 0;
        }
    }

    /** Sends an event with the first {@code pointers} fingers, at their current offsets. */
    private int send(int action, int actionIndex, int pointers, long time) {
        final MotionEvent.PointerProperties[] properties =
                new MotionEvent.PointerProperties[pointers];
        final MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[pointers];
        for (int i = 0; i < pointers; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = X[i % X.length] + mDx[i % 3];
            coords[i].y = Y + mDy[i % 3];
        }
        final int fullAction = action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_POINTER_UP
                ? action | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                : action;
        final MotionEvent event = MotionEvent.obtain(mDownTime, mDownTime + time, fullAction,
                pointers, properties, coords, 0 /* metaState */, 0 /* buttonState */,
                1 /* xPrecision */, 1 /* yPrecision */, 0 /* deviceId */, 0 /* edgeFlags */,
                InputDevice.SOURCE_TOUCHSCREEN, 0 /* flags */);
        try {
            return mDetector.onTouchEvent(event);
        } finally {
            event.recycle();
        }
    }
}
