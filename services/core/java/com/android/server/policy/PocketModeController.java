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
import static android.view.WindowManager.LayoutParams.TYPE_POINTER;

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
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Message;
import android.os.PowerManager;
import android.os.PowerManager.WakeReason;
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
 * <p>{@link PocketModeDetector} decides from the proximity, light and pocket sensors whether the
 * device is in a pocket. While it checks, right after the screen turned on, the same window is
 * already there without content, so that no touch gets through before the first readings. A press
 * and hold of the power button turns pocket mode off until the screen next turns off, for a covered
 * or faulty sensor. The emergency gesture of the power button stays.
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
    /** How long the pocket mode window shows before the screen turns off. */
    @VisibleForTesting
    static final long SLEEP_DELAY_MS = 3000;
    /** How long after the screen turned on the lock screen may take to show. */
    private static final long WAKE_GRACE_MS = 500;

    /**
     * The pocket sensor of Xiaomi, made from the motion and light sensors. It reports like a
     * proximity sensor: near in a pocket and far out of it. Version 2 is the one with this meaning.
     */
    @VisibleForTesting
    static final int XIAOMI_POCKET_SENSOR_TYPE = 33171095;
    private static final String XIAOMI_POCKET_SENSOR_STRING_TYPE = "xiaomi.sensor.oem_pocket";
    private static final int XIAOMI_POCKET_SENSOR_VERSION = 2;
    /** Pocket sensor readings below this mean in a pocket. */
    private static final float POCKET_SENSOR_NEAR = 4.0f;

    private static final int MSG_EVALUATE = 1;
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
    @Nullable
    private Sensor mPocketSensor;
    @NonNull
    private PocketModeDetector mDetector = new PocketModeDetector(false /* hasLightSensor */,
            false /* hasPocketSensor */);

    private boolean mSystemReady;
    private boolean mEnabled;
    private boolean mInteractive;
    /** When the screen last started turning on, or -1 if the fingerprint sensor turned it on. */
    private long mWakeMillis = -1;
    /** Turned off by a press and hold of the power button until the screen turns off. */
    private boolean mSuspended;
    /** Whether the sensors are registered. */
    private boolean mActive;

    /** Whether the device is in a pocket: the window shows its text and keys are blocked. */
    private volatile boolean mLocked;
    /** Long press of the power button that started while locked; it is consumed until it ends. */
    private volatile boolean mPowerLongPressConsumed;

    /** Keys whose down event was blocked, so that their up event is blocked too (input thread). */
    private final SparseBooleanArray mBlockedKeys = new SparseBooleanArray();

    /** The window that takes the touches, empty while the detector checks. */
    @Nullable
    private FrameLayout mView;

    private final SensorEventListener mSensorListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (!mActive) return;
            final long now = SystemClock.uptimeMillis();
            if (event.sensor == mProximitySensor) {
                final boolean near = isNear(event.values[0], NEAR_DISTANCE_CM,
                        mProximitySensor.getMaximumRange());
                if (DEBUG) Slog.d(TAG, "near=" + near);
                mDetector.onProximity(now, near);
            } else if (event.sensor == mLightSensor) {
                if (DEBUG) Slog.d(TAG, "lux=" + event.values[0]);
                mDetector.onLight(now, event.values[0]);
            } else if (event.sensor == mPocketSensor) {
                final boolean inPocket = isNear(event.values[0], POCKET_SENSOR_NEAR,
                        mPocketSensor.getMaximumRange());
                Slog.i(TAG, "Pocket sensor: " + (inPocket ? "in a pocket" : "out of a pocket"));
                mDetector.onPocketSensor(inPocket);
            }
            evaluate();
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
                    case MSG_EVALUATE:
                        evaluate();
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
                mPocketSensor = findPocketSensor(mSensorManager);
            }
            mDetector = new PocketModeDetector(mLightSensor != null,
                    mPocketSensor != null);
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

    /** The screen of the default display started turning on. */
    void onStartedWakingUp(@WakeReason int reason) {
        final long now = SystemClock.uptimeMillis();
        mHandler.post(() -> {
            mInteractive = true;
            // A finger that unlocks the device is not in a pocket.
            mWakeMillis = reason == PowerManager.WAKE_REASON_BIOMETRIC ? -1 : now;
            update();
        });
    }

    /** The screen of the default display started turning off. */
    void onStartedGoingToSleep() {
        mHandler.post(() -> {
            mInteractive = false;
            mSuspended = false;
            mWakeMillis = -1;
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
    static boolean isNear(float distance, float threshold, float maximumRange) {
        return distance >= 0.0f && distance < Math.min(maximumRange, threshold);
    }

    @Nullable
    private static Sensor findPocketSensor(SensorManager sensorManager) {
        final Sensor sensor = sensorManager.getDefaultSensor(XIAOMI_POCKET_SENSOR_TYPE);
        return sensor != null && sensor.getVersion() == XIAOMI_POCKET_SENSOR_VERSION
                && XIAOMI_POCKET_SENSOR_STRING_TYPE.equals(sensor.getStringType()) ? sensor : null;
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
            final long now = SystemClock.uptimeMillis();
            mDetector.start(now, mWakeMillis >= 0 && now - mWakeMillis < WAKE_GRACE_MS);
            registerSensor(mProximitySensor);
            registerSensor(mLightSensor);
            registerSensor(mPocketSensor);
        } else {
            mSensorManager.unregisterListener(mSensorListener);
            mDetector.reset();
        }
        evaluate();
    }

    private void registerSensor(@Nullable Sensor sensor) {
        if (sensor == null) return;
        mSensorManager.registerListener(mSensorListener, sensor,
                SensorManager.SENSOR_DELAY_NORMAL, mHandler);
    }

    /** Shows or removes the window as the detector says, and asks it again when that may change. */
    private void evaluate() {
        final long now = SystemClock.uptimeMillis();
        final int state = mDetector.evaluate(now);
        mHandler.removeMessages(MSG_EVALUATE);
        final long next = mActive ? mDetector.getNextEvaluationMillis(now) : -1;
        if (next >= 0) {
            mHandler.sendEmptyMessageAtTime(MSG_EVALUATE, next);
        }
        if (state == PocketModeDetector.STATE_CLEAR) {
            removeView();
        } else {
            showView();
        }
        setLocked(state == PocketModeDetector.STATE_POCKET);
    }

    private void setLocked(boolean locked) {
        if (locked == mLocked) return;
        mLocked = locked;
        if (locked) {
            Slog.i(TAG, "In a pocket: blocking the screen, " + mDetector);
            showContent();
            cancelCurrentTouch();
            mHandler.sendEmptyMessageDelayed(MSG_SLEEP, SLEEP_DELAY_MS);
        } else {
            Slog.i(TAG, "Out of the pocket, " + mDetector);
            mHandler.removeMessages(MSG_SLEEP);
        }
        mCallbacks.onPocketLockChanged(locked);
    }

    /** Ends a touch that started on another window before the pocket mode window showed. */
    private void cancelCurrentTouch() {
        final InputManager inputManager = mContext.getSystemService(InputManager.class);
        if (inputManager != null) {
            inputManager.cancelCurrentTouch();
        }
    }

    private void showView() {
        if (mView != null) return;
        try {
            final Context context = ActivityThread.currentActivityThread().getSystemUiContext();
            final FrameLayout view = new FrameLayout(context);
            view.setOnTouchListener((v, event) -> true);
            // The topmost window type. The window manager makes the system overlay types, the
            // secure one included, pass every touch to the windows below them.
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    MATCH_PARENT, MATCH_PARENT, TYPE_POINTER,
                    FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS
                            | FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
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

    /** Turns the empty window into a black screen with a short explanation in the middle. */
    private void showContent() {
        if (mView == null || mView.getChildCount() > 0) return;
        mView.setBackgroundColor(Color.BLACK);
        mView.addView(createContent(mView.getContext()), new FrameLayout.LayoutParams(
                MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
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

    private static View createContent(Context context) {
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

        return column;
    }

    void dump(String prefix, PrintWriter pw) {
        pw.print(prefix); pw.println("PocketModeController");
        final String p = prefix + "  ";
        pw.print(p); pw.print("mEnabled="); pw.print(mEnabled);
        pw.print(" mInteractive="); pw.print(mInteractive);
        pw.print(" mSuspended="); pw.print(mSuspended);
        pw.print(" mActive="); pw.println(mActive);
        pw.print(p); pw.print("mLocked="); pw.print(mLocked);
        pw.print(" window="); pw.print(mView != null);
        pw.print(" detector: "); pw.println(mDetector);
        pw.print(p); pw.print("proximity="); pw.print(mProximitySensor);
        pw.print(" light="); pw.println(mLightSensor);
        pw.print(p); pw.print("pocketSensor="); pw.println(mPocketSensor);
    }
}
