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

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
import static android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
import static android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
import static android.view.WindowManager.LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS;
import static android.view.WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityThread;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Message;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.util.SparseBooleanArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.internal.annotations.VisibleForTesting;

import java.io.PrintWriter;

/**
 * Pocket mode: while the lock screen shows and the device is in a pocket or a bag, a window over
 * everything takes all touches, the volume and camera keys do nothing, the power button double
 * press does not open the camera, and the screen turns off after a short while.
 *
 * <p>The device counts as in a pocket while the proximity sensor reads near and, on a device with
 * an ambient light sensor, it is dark. The light sensor only gates entering pocket mode; leaving it
 * follows the proximity sensor alone, so that light leaking into a pocket does not open the screen
 * to touches. A press and hold of the power button turns pocket mode off until the screen next
 * turns off, for a covered or faulty sensor. The emergency gesture of the power button stays.
 *
 * <p>All state lives on the policy handler; {@link #shouldBlockKey} runs on the input thread and
 * only reads {@link #mLocked} besides its own key table.
 */
final class PocketModeController {
    private static final String TAG = "PocketMode";
    private static final boolean DEBUG = false;

    /** Proximity readings closer than this, in centimeters, count as near. */
    @VisibleForTesting
    static final float NEAR_DISTANCE_CM = 5.0f;
    /** At or below this illuminance, in lux, the device may be in a pocket. */
    @VisibleForTesting
    static final float DARK_LUX = 15.0f;
    /** How long a near reading has to last before pocket mode starts. */
    @VisibleForTesting
    static final long ENTER_DELAY_MS = 150;
    /** How long to wait for a first light reading before going by the proximity sensor alone. */
    @VisibleForTesting
    static final long LIGHT_WAIT_MS = 600;
    /** How long the pocket mode window shows before the screen turns off. */
    @VisibleForTesting
    static final long SLEEP_DELAY_MS = 3000;

    private static final int MSG_ENTER = 1;
    private static final int MSG_SLEEP = 2;

    /** What pocket mode needs from the window manager policy. */
    interface Callbacks {
        /** Whether the lock screen shows and no activity covers it. */
        boolean isKeyguardShowingAndNotOccluded();

        /** Whether a call rings or is in progress: calls have their own proximity handling. */
        boolean isInCallOrRinging();

        /** Turns the screen off. */
        void goToSleep(long eventTime);

        /** Called when pocket mode starts or stops blocking the screen. */
        void onPocketLockChanged(boolean locked);
    }

    private final Context mContext;
    private final Handler mHandler;
    private final Callbacks mCallbacks;
    private final boolean mEnabledByDefault;

    private SensorManager mSensorManager;
    @Nullable
    private Sensor mProximitySensor;
    @Nullable
    private Sensor mLightSensor;

    private boolean mSystemReady;
    private boolean mEnabled;
    private boolean mInteractive;
    /** Turned off by a press and hold of the power button until the screen turns off. */
    private boolean mSuspended;
    /** Whether the sensors are registered. */
    private boolean mActive;

    private boolean mNear;
    private long mNearSinceMillis;
    private float mLux = Float.NaN;

    /** Whether the pocket mode window shows and keys are blocked. */
    private volatile boolean mLocked;
    /** Long press of the power button that started while locked; it is consumed until it ends. */
    private volatile boolean mPowerLongPressConsumed;

    /** Keys whose down event was blocked, so that their up event is blocked too (input thread). */
    private final SparseBooleanArray mBlockedKeys = new SparseBooleanArray();

    @Nullable
    private View mView;

    private final SensorEventListener mSensorListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!mActive) return;
            if (event.sensor == mProximitySensor) {
                onProximityChanged(isNear(event.values[0], mProximitySensor.getMaximumRange()));
            } else if (event.sensor == mLightSensor) {
                onLightChanged(event.values[0]);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private final ContentObserver mSettingObserver;

    PocketModeController(@NonNull Context context, @NonNull Handler handler,
            @NonNull Callbacks callbacks) {
        mContext = context;
        mCallbacks = callbacks;
        mEnabledByDefault = context.getResources().getBoolean(
                com.android.internal.R.bool.config_pocketModeEnabledByDefault);
        mHandler = new Handler(handler.getLooper()) {
            @Override
            public void handleMessage(Message msg) {
                switch (msg.what) {
                    case MSG_ENTER:
                        maybeEnter();
                        break;
                    case MSG_SLEEP:
                        if (mLocked) {
                            Slog.i(TAG, "In a pocket: turning the screen off");
                            mCallbacks.goToSleep(SystemClock.uptimeMillis());
                        }
                        break;
                }
            }
        };
        mSettingObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                readSetting();
                update();
            }
        };
    }

    /** Looks up the sensors and starts following the setting. */
    void systemReady() {
        mHandler.post(() -> {
            mSensorManager = mContext.getSystemService(SensorManager.class);
            if (mSensorManager != null) {
                mProximitySensor = mSensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
                mLightSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
            }
            if (mProximitySensor == null) {
                Slog.i(TAG, "No proximity sensor: pocket mode is not available");
            }
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(Settings.Secure.POCKET_MODE_ENABLED),
                    false /* notifyForDescendants */, mSettingObserver, UserHandle.USER_ALL);
            readSetting();
            mSystemReady = true;
            update();
        });
    }

    /** The current user changed. */
    void onUserSwitched() {
        mHandler.post(() -> {
            if (!mSystemReady) return;
            readSetting();
            update();
        });
    }

    /** The screen of the default display started turning on or off. */
    void onInteractiveChanged(boolean interactive) {
        mHandler.post(() -> {
            mInteractive = interactive;
            if (!interactive) {
                mSuspended = false;
            }
            update();
        });
    }

    /** The lock screen started or stopped showing, or an activity covered or uncovered it. */
    void onKeyguardStateChanged() {
        mHandler.post(this::update);
    }

    /** Whether pocket mode blocks the screen right now. */
    boolean isLocked() {
        return mLocked;
    }

    /**
     * Whether a key event is dropped. Called on the input thread for every key before it is
     * queued. Only the down events of the volume and camera keys that arrive while pocket mode
     * blocks the screen are dropped, together with their up events, so that no key is left
     * half pressed for the app that saw its down event.
     */
    boolean shouldBlockKey(@NonNull KeyEvent event) {
        final int keyCode = event.getKeyCode();
        if (!isPocketKey(keyCode)) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                if (mLocked) {
                    mBlockedKeys.put(keyCode, true);
                } else {
                    mBlockedKeys.delete(keyCode);
                }
            }
            return mBlockedKeys.get(keyCode);
        }
        final boolean blocked = mBlockedKeys.get(keyCode);
        if (event.getAction() == KeyEvent.ACTION_UP) {
            mBlockedKeys.delete(keyCode);
        }
        return blocked;
    }

    /**
     * Handles a step of a press and hold of the power button. Returns true when pocket mode
     * consumes the press: it started while pocket mode blocked the screen. When such a press
     * completes, pocket mode turns off until the screen next turns off. The start comes on the
     * input thread and the other steps on the policy handler, so this only flips a flag and posts.
     */
    boolean onPowerLongPress(int action) {
        if (action == SingleKeyGestureEvent.ACTION_START) {
            mPowerLongPressConsumed = mLocked;
            return mPowerLongPressConsumed;
        }
        final boolean consumed = mPowerLongPressConsumed;
        if (action == SingleKeyGestureEvent.ACTION_COMPLETE
                || action == SingleKeyGestureEvent.ACTION_CANCEL) {
            mPowerLongPressConsumed = false;
        }
        if (consumed && action == SingleKeyGestureEvent.ACTION_COMPLETE) {
            mHandler.post(() -> {
                Slog.i(TAG, "Power button held: pocket mode off until the screen turns off");
                mSuspended = true;
                update();
            });
        }
        return consumed;
    }

    private static boolean isPocketKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_CAMERA:
            case KeyEvent.KEYCODE_FOCUS:
                return true;
            default:
                return false;
        }
    }

    @VisibleForTesting
    static boolean isNear(float distance, float maximumRange) {
        return distance >= 0.0f && distance < Math.min(maximumRange, NEAR_DISTANCE_CM);
    }

    private void readSetting() {
        mEnabled = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                Settings.Secure.POCKET_MODE_ENABLED, mEnabledByDefault ? 1 : 0,
                UserHandle.USER_CURRENT) != 0;
    }

    private void update() {
        final boolean shouldBeActive = mSystemReady && mEnabled && mInteractive && !mSuspended
                && mProximitySensor != null
                && mCallbacks.isKeyguardShowingAndNotOccluded()
                && !mCallbacks.isInCallOrRinging();
        if (shouldBeActive == mActive) return;
        mActive = shouldBeActive;
        if (DEBUG) Slog.d(TAG, "active=" + shouldBeActive);
        if (shouldBeActive) {
            mNear = false;
            mLux = Float.NaN;
            mSensorManager.registerListener(mSensorListener, mProximitySensor,
                    SensorManager.SENSOR_DELAY_NORMAL, mHandler);
            if (mLightSensor != null) {
                mSensorManager.registerListener(mSensorListener, mLightSensor,
                        SensorManager.SENSOR_DELAY_NORMAL, mHandler);
            }
        } else {
            mSensorManager.unregisterListener(mSensorListener);
            mHandler.removeMessages(MSG_ENTER);
            mNear = false;
            setLocked(false);
        }
    }

    private void onProximityChanged(boolean near) {
        if (DEBUG) Slog.d(TAG, "near=" + near);
        if (near == mNear) return;
        mNear = near;
        if (near) {
            mNearSinceMillis = SystemClock.uptimeMillis();
            mHandler.removeMessages(MSG_ENTER);
            mHandler.sendEmptyMessageDelayed(MSG_ENTER, ENTER_DELAY_MS);
        } else {
            mHandler.removeMessages(MSG_ENTER);
            setLocked(false);
        }
    }

    private void onLightChanged(float lux) {
        final boolean hadReading = !Float.isNaN(mLux);
        mLux = lux;
        if (mNear && !mLocked && (!hadReading || lux <= DARK_LUX)
                && !mHandler.hasMessages(MSG_ENTER)) {
            maybeEnter();
        }
    }

    private void maybeEnter() {
        if (!mActive || !mNear || mLocked) return;
        final long nearFor = SystemClock.uptimeMillis() - mNearSinceMillis;
        if (nearFor < ENTER_DELAY_MS) {
            mHandler.sendEmptyMessageDelayed(MSG_ENTER, ENTER_DELAY_MS - nearFor);
            return;
        }
        if (mLightSensor != null) {
            if (Float.isNaN(mLux)) {
                if (nearFor < LIGHT_WAIT_MS) {
                    mHandler.sendEmptyMessageDelayed(MSG_ENTER, LIGHT_WAIT_MS - nearFor);
                    return;
                }
                Slog.w(TAG, "No light reading: going by the proximity sensor alone");
            } else if (mLux > DARK_LUX) {
                // Covered, but not dark: a hand, not a pocket. A darker reading retries.
                return;
            }
        }
        setLocked(true);
    }

    private void setLocked(boolean locked) {
        if (locked == mLocked) return;
        mLocked = locked;
        Slog.i(TAG, locked ? "In a pocket: blocking the screen" : "Out of the pocket");
        if (locked) {
            showView();
            mHandler.sendEmptyMessageDelayed(MSG_SLEEP, SLEEP_DELAY_MS);
        } else {
            mHandler.removeMessages(MSG_SLEEP);
            removeView();
        }
        mCallbacks.onPocketLockChanged(locked);
    }

    private void showView() {
        if (mView != null) return;
        try {
            final Context context = ActivityThread.currentActivityThread().getSystemUiContext();
            final View view = createView(context);
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    MATCH_PARENT, MATCH_PARENT, TYPE_SECURE_SYSTEM_OVERLAY,
                    FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS
                            | FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.OPAQUE);
            lp.privateFlags |= SYSTEM_FLAG_SHOW_FOR_ALL_USERS;
            lp.setFitInsetsTypes(0);
            lp.layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setTitle("PocketMode");
            context.getSystemService(WindowManager.class).addView(view, lp);
            mView = view;
        } catch (RuntimeException e) {
            Slog.e(TAG, "Could not show the pocket mode window", e);
        }
    }

    private void removeView() {
        if (mView == null) return;
        try {
            mView.getContext().getSystemService(WindowManager.class).removeViewImmediate(mView);
        } catch (RuntimeException e) {
            Slog.e(TAG, "Could not remove the pocket mode window", e);
        }
        mView = null;
    }

    /** A black screen that takes every touch, with a short explanation in the middle. */
    private static View createView(Context context) {
        final float density = context.getResources().getDisplayMetrics().density;
        final int padding = Math.round(32 * density);

        final TextView title = new TextView(context);
        title.setText(com.android.internal.R.string.pocket_mode_lock_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER);

        final TextView summary = new TextView(context);
        summary.setText(com.android.internal.R.string.pocket_mode_lock_summary);
        summary.setTextColor(0xB3FFFFFF);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        summary.setGravity(Gravity.CENTER);
        summary.setPadding(0, Math.round(12 * density), 0, 0);

        final LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setPadding(padding, padding, padding, padding);
        column.addView(title, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        column.addView(summary, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        final FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);
        root.addView(column, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT,
                Gravity.CENTER));
        root.setOnTouchListener((v, event) -> true);
        return root;
    }

    void dump(String prefix, PrintWriter pw) {
        pw.print(prefix); pw.println("PocketModeController");
        final String p = prefix + "  ";
        pw.print(p); pw.print("mEnabled="); pw.print(mEnabled);
        pw.print(" mInteractive="); pw.print(mInteractive);
        pw.print(" mSuspended="); pw.print(mSuspended);
        pw.print(" mActive="); pw.println(mActive);
        pw.print(p); pw.print("mNear="); pw.print(mNear);
        pw.print(" mLux="); pw.print(mLux);
        pw.print(" mLocked="); pw.println(mLocked);
        pw.print(p); pw.print("proximity="); pw.print(mProximitySensor);
        pw.print(" light="); pw.println(mLightSensor);
    }
}
