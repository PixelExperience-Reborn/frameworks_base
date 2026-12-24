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

import android.view.MotionEvent;

import com.android.internal.annotations.VisibleForTesting;

/**
 * Recognizes a swipe down with three fingers in the touch events of a display.
 *
 * <p>The three fingers have to land within {@link #LAND_WINDOW_MS} of the first one, without
 * moving on the way, and then all go down together, each more down than sideways. Once each of
 * them has gone down by the touch slop, {@link #onTouchEvent} returns {@link #CLAIM}: the caller
 * takes the pointers away from the windows below, so that the app under the fingers does not
 * scroll with them. Once each has gone down by the trigger distance, within
 * {@link #MAX_DURATION_MS} of the third finger landing, it returns {@link #TRIGGER}. A fourth
 * finger, a finger lifted, a move up or sideways, or a slow swipe ends the gesture without a
 * trigger, and so does anything after the trigger until all fingers are up.
 *
 * <p>Not thread-safe: feed it the events of one display on one thread.
 */
final class ThreeFingerSwipeDetector {
    /** Nothing to do. */
    static final int NONE = 0;
    /** The gesture is a swipe with three fingers: take the pointers from the windows below. */
    static final int CLAIM = 1;
    /** The swipe went far enough: do what it is for. Comes with {@link #CLAIM} if not yet sent. */
    static final int TRIGGER = 1 << 1;

    @VisibleForTesting
    static final int FINGERS = 3;
    /** How long after the first finger the third one may land. */
    @VisibleForTesting
    static final long LAND_WINDOW_MS = 300;
    /** How long after the third finger landed the fingers may take to reach the distance. */
    @VisibleForTesting
    static final long MAX_DURATION_MS = 1000;

    /** No gesture, or the rest of one that ended. */
    private static final int STATE_IDLE = 0;
    /** Fewer than three fingers are down. */
    private static final int STATE_LANDING = 1;
    /** Three fingers are down and have not gone down by the slop yet. */
    private static final int STATE_ARMED = 2;
    /** Claimed: waiting for the fingers to go down by the trigger distance. */
    private static final int STATE_CLAIMED = 3;

    private float mSlop;
    private float mTriggerDistance;

    private int mState = STATE_IDLE;
    private long mDownTime;
    private long mStartTime;
    private int mCount;
    private final int[] mIds = new int[FINGERS];
    private final float[] mStartX = new float[FINGERS];
    private final float[] mStartY = new float[FINGERS];

    ThreeFingerSwipeDetector(float slop, float triggerDistance) {
        setDistances(slop, triggerDistance);
    }

    /** Sets the touch slop and the trigger distance, in pixels, for the next gesture. */
    void setDistances(float slop, float triggerDistance) {
        mSlop = slop;
        mTriggerDistance = Math.max(triggerDistance, slop);
    }

    /** Ignores the rest of the current gesture. */
    void cancel() {
        mState = STATE_IDLE;
    }

    /**
     * Feeds a touch event of the display.
     *
     * @return {@link #NONE}, or {@link #CLAIM} and {@link #TRIGGER} alone or together
     */
    int onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mState = STATE_LANDING;
                mDownTime = event.getEventTime();
                mCount = 0;
                track(event, 0);
                return NONE;
            case MotionEvent.ACTION_POINTER_DOWN:
                onPointerDown(event);
                return NONE;
            case MotionEvent.ACTION_MOVE:
                return onMove(event);
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mState = STATE_IDLE;
                return NONE;
            default:
                return NONE;
        }
    }

    private void onPointerDown(MotionEvent event) {
        if (mState != STATE_LANDING
                || event.getEventTime() - mDownTime > LAND_WINDOW_MS
                || event.getPointerCount() > FINGERS) {
            mState = STATE_IDLE;
            return;
        }
        if (event.getPointerCount() < FINGERS) {
            track(event, event.getActionIndex());
            return;
        }
        // The swipe is measured from where the three fingers are when the last one lands.
        mCount = 0;
        for (int i = 0; i < FINGERS; i++) {
            track(event, i);
        }
        mStartTime = event.getEventTime();
        mState = STATE_ARMED;
    }

    private int onMove(MotionEvent event) {
        if (mState == STATE_LANDING) {
            // Fingers that move before the last one lands are a gesture of the app below.
            for (int i = 0; i < event.getPointerCount(); i++) {
                final int slot = slotOf(event.getPointerId(i));
                if (slot >= 0 && Math.hypot(event.getX(i) - mStartX[slot],
                        event.getY(i) - mStartY[slot]) > mSlop) {
                    mState = STATE_IDLE;
                    break;
                }
            }
            return NONE;
        }
        if (mState != STATE_ARMED && mState != STATE_CLAIMED) {
            return NONE;
        }
        if (event.getPointerCount() != FINGERS) {
            mState = STATE_IDLE;
            return NONE;
        }
        float leastDown = Float.MAX_VALUE;
        for (int i = 0; i < FINGERS; i++) {
            final int slot = slotOf(event.getPointerId(i));
            if (slot < 0) {
                mState = STATE_IDLE;
                return NONE;
            }
            final float dx = Math.abs(event.getX(i) - mStartX[slot]);
            final float dy = event.getY(i) - mStartY[slot];
            if (dy < -mSlop || (dx > mSlop && dx > dy)) {
                mState = STATE_IDLE;
                return NONE;
            }
            leastDown = Math.min(leastDown, dy);
        }
        if (event.getEventTime() - mStartTime > MAX_DURATION_MS) {
            mState = STATE_IDLE;
            return NONE;
        }
        if (leastDown >= mTriggerDistance) {
            final int result = mState == STATE_ARMED ? CLAIM | TRIGGER : TRIGGER;
            mState = STATE_IDLE;
            return result;
        }
        if (mState == STATE_ARMED && leastDown >= mSlop) {
            mState = STATE_CLAIMED;
            return CLAIM;
        }
        return NONE;
    }

    private void track(MotionEvent event, int pointerIndex) {
        if (mCount >= FINGERS) return;
        mIds[mCount] = event.getPointerId(pointerIndex);
        mStartX[mCount] = event.getX(pointerIndex);
        mStartY[mCount] = event.getY(pointerIndex);
        mCount++;
    }

    private int slotOf(int pointerId) {
        for (int i = 0; i < mCount; i++) {
            if (mIds[i] == pointerId) return i;
        }
        return -1;
    }
}
