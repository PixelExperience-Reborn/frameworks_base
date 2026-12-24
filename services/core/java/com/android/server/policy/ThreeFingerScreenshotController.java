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

import static android.view.WindowManager.ScreenshotSource.SCREENSHOT_VENDOR_GESTURE;
import static android.view.WindowManager.TAKE_SCREENSHOT_FULLSCREEN;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.InputEventReceiver;
import android.view.InputMonitor;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.util.ScreenshotHelper;
import com.android.internal.util.ScreenshotRequest;

import java.io.PrintWriter;
import java.util.function.BooleanSupplier;

/**
 * Swipe down with three fingers to take a screenshot ({@link
 * Settings.Secure#THREE_FINGER_SCREENSHOT_ENABLED}).
 *
 * <p>While the setting is on, a gesture monitor watches the touches of the default display and a
 * {@link ThreeFingerSwipeDetector} looks for the swipe in them. As soon as three fingers go down
 * together, the monitor takes the pointers from the windows below, which get a cancel, so that
 * the app under the fingers does not scroll or tap; once the fingers have gone far enough, a full
 * screenshot is taken as with the screenshot keys. Nothing happens while the screen is off or
 * dozing, or while pocket mode blocks the screen. While TalkBack explores by touch the monitor is
 * removed, because TalkBack has its own three-finger gestures.
 *
 * <p>All state lives on the policy handler, the thread that also runs the system gesture
 * listener of the window manager; only {@link #mInteractive} is written from other threads.
 */
final class ThreeFingerScreenshotController {
    private static final String TAG = "ThreeFingerScreenshot";

    /** The touch slop, in dp: how far the fingers move before the gesture is claimed. */
    @VisibleForTesting
    static final float SLOP_DP = 8;
    /** How far, in dp, each of the three fingers has to go down to take the screenshot. */
    @VisibleForTesting
    static final float TRIGGER_DISTANCE_DP = 64;

    private final Context mContext;
    private final Handler mHandler;
    /** Whether something else owns the screen right now, such as pocket mode. */
    private final BooleanSupplier mBlocked;
    private final boolean mEnabledByDefault;
    private final ThreeFingerSwipeDetector mDetector =
            new ThreeFingerSwipeDetector(0 /* slop */, 0 /* triggerDistance */);
    private final ContentObserver mSettingObserver;
    private final TouchExplorationStateChangeListener mTouchExplorationListener;

    private boolean mStarted;
    private volatile boolean mEnabled;
    private volatile boolean mTouchExploration;
    private volatile boolean mInteractive = true;
    private int mScreenshots;

    @Nullable
    private AccessibilityManager mAccessibilityManager;
    @Nullable
    private InputMonitor mMonitor;
    @Nullable
    private InputEventReceiver mReceiver;
    @Nullable
    private ScreenshotHelper mScreenshotHelper;

    ThreeFingerScreenshotController(@NonNull Context context, @NonNull Handler handler,
            @NonNull BooleanSupplier blocked) {
        mContext = context;
        mHandler = new Handler(handler.getLooper());
        mBlocked = blocked;
        mEnabledByDefault = context.getResources().getBoolean(
                com.android.internal.R.bool.config_threeFingerScreenshotEnabledByDefault);
        mSettingObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                readSetting();
                update();
            }
        };
        mTouchExplorationListener = enabled -> {
            mTouchExploration = enabled;
            update();
        };
    }

    /** Starts following the setting, once the window manager can create the gesture monitor. */
    void systemBooted() {
        mHandler.post(() -> {
            if (mStarted) return;
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.THREE_FINGER_SCREENSHOT_ENABLED),
                    false /* notifyForDescendants */, mSettingObserver, UserHandle.USER_ALL);
            mAccessibilityManager = mContext.getSystemService(AccessibilityManager.class);
            if (mAccessibilityManager != null) {
                mAccessibilityManager.addTouchExplorationStateChangeListener(
                        mTouchExplorationListener, mHandler);
                mTouchExploration = mAccessibilityManager.isTouchExplorationEnabled();
            }
            readSetting();
            mStarted = true;
            update();
        });
    }

    /** The current user changed. */
    void onUserSwitched() {
        mHandler.post(() -> {
            if (!mStarted) return;
            readSetting();
            update();
        });
    }

    /** The default display started waking up or going to sleep. Any thread. */
    void onInteractiveChanged(boolean interactive) {
        mInteractive = interactive;
    }

    private void readSetting() {
        mEnabled = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                Settings.Secure.THREE_FINGER_SCREENSHOT_ENABLED, mEnabledByDefault ? 1 : 0,
                UserHandle.USER_CURRENT) != 0;
    }

    /** Adds the gesture monitor while the gesture is on, and removes it while it is off. */
    private void update() {
        final boolean monitor = mStarted && mEnabled && !mTouchExploration;
        if (monitor == (mMonitor != null)) return;
        if (monitor) {
            startMonitoring();
        } else {
            stopMonitoring();
        }
    }

    private void startMonitoring() {
        final InputManager inputManager = mContext.getSystemService(InputManager.class);
        InputMonitor monitor = null;
        try {
            if (inputManager != null) {
                monitor = inputManager.monitorGestureInput(TAG, Display.DEFAULT_DISPLAY);
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Could not watch the touches of the default display", e);
        }
        if (monitor == null) return;
        mMonitor = monitor;
        mDetector.cancel();
        mReceiver = new InputEventReceiver(monitor.getInputChannel(), mHandler.getLooper()) {
            @Override
            public void onInputEvent(InputEvent event) {
                try {
                    if (event instanceof MotionEvent
                            && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                        onTouchEvent((MotionEvent) event);
                    }
                } finally {
                    finishInputEvent(event, false /* handled */);
                }
            }
        };
    }

    private void stopMonitoring() {
        if (mReceiver != null) {
            mReceiver.dispose();
            mReceiver = null;
        }
        if (mMonitor != null) {
            mMonitor.dispose();
            mMonitor = null;
        }
        mDetector.cancel();
    }

    private void onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // Read the density for each gesture: the display size and density can change.
            final float density = mContext.getResources().getDisplayMetrics().density;
            mDetector.setDistances(SLOP_DP * density, TRIGGER_DISTANCE_DP * density);
        }
        final int result = mDetector.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && (!mInteractive || mBlocked.getAsBoolean())) {
            mDetector.cancel();
            return;
        }
        if ((result & ThreeFingerSwipeDetector.CLAIM) != 0 && mMonitor != null) {
            mMonitor.pilferPointers();
        }
        if ((result & ThreeFingerSwipeDetector.TRIGGER) != 0) {
            takeScreenshot();
        }
    }

    private void takeScreenshot() {
        if (mScreenshotHelper == null) {
            mScreenshotHelper = new ScreenshotHelper(mContext);
        }
        mScreenshots++;
        Slog.i(TAG, "Swipe down with three fingers: taking a screenshot");
        mScreenshotHelper.takeScreenshot(
                new ScreenshotRequest.Builder(TAKE_SCREENSHOT_FULLSCREEN,
                        SCREENSHOT_VENDOR_GESTURE)
                        .setDisplayId(Display.DEFAULT_DISPLAY)
                        .build(),
                mHandler, null /* completionConsumer */);
    }

    void dump(String prefix, PrintWriter pw) {
        pw.print(prefix); pw.println("ThreeFingerScreenshot:");
        final String inner = prefix + "  ";
        pw.print(inner); pw.print("enabled="); pw.print(mEnabled);
                pw.print(" touchExploration="); pw.print(mTouchExploration);
                pw.print(" monitoring="); pw.print(mMonitor != null);
                pw.print(" interactive="); pw.print(mInteractive);
                pw.print(" screenshots="); pw.println(mScreenshots);
    }
}
