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

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.biometrics.common.CommonProps;
import android.hardware.biometrics.common.ComponentInfo;
import android.hardware.biometrics.common.SensorStrength;
import android.hardware.biometrics.face.FaceSensorType;
import android.hardware.biometrics.face.IFace;
import android.hardware.biometrics.face.ISession;
import android.hardware.biometrics.face.ISessionCallback;
import android.hardware.biometrics.face.SensorProps;
import android.hardware.keymaster.HardwareAuthToken;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.security.GateKeeper;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.R;
import com.android.internal.util.ArrayUtils;
import com.android.server.ServiceThread;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Face HAL of devices with the HyperOS face engine: an in-process implementation of
 * {@link IFace} that FaceService uses like any other face HAL instance ("miui"). It turns the
 * session calls of the framework into requests of the engine app ({@link MiuiFaceEngine}) and
 * keeps what the HAL contract puts on the HAL: challenges, lockout, authenticator ids, and the
 * order and completeness of the callbacks.
 *
 * <p>The engine is a 2D camera face matcher with liveness detection, so the sensor is declared
 * a convenience sensor: it unlocks the device but does not unlock Keystore keys or satisfy
 * BiometricPrompt requests for stronger classes. Its templates are not per user, so face
 * unlock belongs to the device owner, like on HyperOS.
 */
public final class MiuiFaceHal extends IFace.Stub implements MiuiFaceEngine.AvailabilityListener {
    private static final String TAG = "MiuiFaceHal";

    /** Name of the HAL instance in FaceService. */
    public static final String INSTANCE = "miui";
    /** Unique among the biometric sensors: the fingerprint HAL of the device is sensor 0. */
    static final int SENSOR_ID = 1;
    static final int MAX_ENROLLMENTS = 1;
    /** Size of the analysis stream of the engine; the preview uses the same aspect ratio. */
    static final int PREVIEW_WIDTH = 640;
    static final int PREVIEW_HEIGHT = 480;

    /** How long a challenge of generateChallenge stays usable for an enrollment. */
    private static final long CHALLENGE_TIMEOUT_MS = 10 * 60 * 1000;
    private static final int MAX_CHALLENGES = 10;

    private static MiuiFaceHal sInstance;

    /**
     * Whether this device uses the HyperOS face engine: the device says so with
     * {@code config_faceMiuiEngine} and the engine app is installed in the system image.
     */
    public static boolean isSupported(@NonNull Context context) {
        if (!context.getResources().getBoolean(R.bool.config_faceMiuiEngine)) {
            return false;
        }
        try {
            context.getPackageManager().getApplicationInfo(MiuiFaceEngine.PACKAGE,
                    PackageManager.MATCH_SYSTEM_ONLY);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            Slog.w(TAG, "config_faceMiuiEngine is set but " + MiuiFaceEngine.PACKAGE
                    + " is not installed");
            return false;
        }
    }

    /**
     * The face HAL instances to register: {@code declared} plus this HAL when the device has
     * it. This HAL lives in system_server, so the service manager does not list it.
     */
    @NonNull
    public static String[] addInstance(@NonNull Context context, @Nullable String[] declared) {
        final String[] instances = declared != null ? declared : new String[0];
        if (ArrayUtils.contains(instances, INSTANCE) || !isSupported(context)) {
            return instances;
        }
        Slog.i(TAG, "Face unlock by the HyperOS engine");
        return ArrayUtils.appendElement(String.class, instances, INSTANCE);
    }

    /** Whether {@code fqName} names this HAL ("android.hardware.biometrics.face.IFace/miui"). */
    public static boolean isInstance(@Nullable String fqName) {
        return (IFace.DESCRIPTOR + "/" + INSTANCE).equals(fqName);
    }

    /** The HAL, created on first use. */
    @NonNull
    public static synchronized MiuiFaceHal getInstance(@NonNull Context context) {
        if (sInstance == null) {
            sInstance = new MiuiFaceHal(context);
        }
        return sInstance;
    }

    private final Context mContext;
    private final Handler mHandler;
    private final MiuiFaceEngine mEngine;
    private final MiuiFaceStore mStore = new MiuiFaceStore();
    private final SparseArray<MiuiFaceLockout> mLockouts = new SparseArray<>();
    private final SecureRandom mRandom = new SecureRandom();
    private final List<Challenge> mChallenges = new ArrayList<>();
    private final List<EngineWaiter> mEngineWaiters = new ArrayList<>();
    /** The latest session of each user, which receives the end of a timed lockout. */
    private final SparseArray<MiuiFaceSession> mSessions = new SparseArray<>();
    @Nullable private MiuiFaceSession.Op mActiveOp;

    private static final class Challenge {
        final int userId;
        final long value;
        final long createdAt;

        Challenge(int userId, long value, long createdAt) {
            this.userId = userId;
            this.value = value;
            this.createdAt = createdAt;
        }
    }

    private static final class EngineWaiter {
        final MiuiFaceSession.Op op;
        final Runnable onAvailable;
        final Runnable onTimeout;

        EngineWaiter(MiuiFaceSession.Op op, Runnable onAvailable, Runnable onTimeout) {
            this.op = op;
            this.onAvailable = onAvailable;
            this.onTimeout = onTimeout;
        }
    }

    private MiuiFaceHal(Context context) {
        mContext = context;
        final ServiceThread thread = new ServiceThread(TAG, Process.THREAD_PRIORITY_FOREGROUND,
                false /* allowIo */);
        thread.start();
        mHandler = new Handler(thread.getLooper());
        mEngine = new MiuiFaceEngine(mHandler, this);
        mEngine.start();
    }

    @Override
    public int getInterfaceVersion() {
        return this.VERSION;
    }

    @Override
    public String getInterfaceHash() {
        return this.HASH;
    }

    @Override
    public SensorProps[] getSensorProps() {
        final CommonProps common = new CommonProps();
        common.sensorId = SENSOR_ID;
        common.sensorStrength = SensorStrength.CONVENIENCE;
        common.maxEnrollmentsPerUser = MAX_ENROLLMENTS;
        common.componentInfo = new ComponentInfo[] {
                component("faceSensor", "front camera", ""),
                component("matchingAlgorithm", "", engineVersion()),
        };

        final SensorProps props = new SensorProps();
        props.commonProps = common;
        props.sensorType = FaceSensorType.RGB;
        props.halControlsPreview = false;
        props.previewDisplayId = 0;
        props.enrollPreviewWidth = PREVIEW_WIDTH;
        props.enrollPreviewHeight = PREVIEW_HEIGHT;
        props.enrollTranslationX = 0f;
        props.enrollTranslationY = 0f;
        props.enrollPreviewScale = 1f;
        props.supportsDetectInteraction = false;
        return new SensorProps[] {props};
    }

    @Override
    public ISession createSession(int sensorId, int userId, ISessionCallback cb) {
        if (sensorId != SENSOR_ID) {
            throw new IllegalArgumentException("Unknown sensor " + sensorId);
        }
        Slog.d(TAG, "createSession user " + userId);
        final MiuiFaceSession session = new MiuiFaceSession(this, userId, cb);
        mHandler.post(() -> mSessions.put(userId, session));
        return session;
    }

    private static ComponentInfo component(String id, String hardware, String software) {
        final ComponentInfo info = new ComponentInfo();
        info.componentId = id;
        info.hardwareVersion = hardware;
        info.firmwareVersion = "";
        info.serialNumber = "";
        info.softwareVersion = software;
        return info;
    }

    private String engineVersion() {
        try {
            final PackageInfo info = mContext.getPackageManager().getPackageInfo(
                    MiuiFaceEngine.PACKAGE, PackageManager.MATCH_SYSTEM_ONLY);
            return info.versionName != null ? info.versionName : "";
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // State shared by the sessions. Everything below runs on the HAL handler.

    Handler getHandler() {
        return mHandler;
    }

    MiuiFaceEngine getEngine() {
        return mEngine;
    }

    MiuiFaceStore getStore() {
        return mStore;
    }

    /** Templates of the engine belong to the device owner only. */
    static boolean isOwner(int userId) {
        return userId == UserHandle.USER_SYSTEM;
    }

    /** The latest open session of {@code userId}, or null. */
    @Nullable
    MiuiFaceSession getSession(int userId) {
        final MiuiFaceSession session = mSessions.get(userId);
        return session != null && !session.isClosed() ? session : null;
    }

    MiuiFaceLockout getLockout(int userId) {
        MiuiFaceLockout lockout = mLockouts.get(userId);
        if (lockout == null) {
            lockout = new MiuiFaceLockout();
            mLockouts.put(userId, lockout);
        }
        return lockout;
    }

    /**
     * Ends the timed lockout of {@code userId} after {@code delayMs} and tells the latest
     * session of the user, as the HAL contract asks (onLockoutCleared).
     */
    void scheduleLockoutExpiry(int userId, long delayMs) {
        final MiuiFaceLockout lockout = getLockout(userId);
        mHandler.removeCallbacksAndMessages(lockout);
        mHandler.postDelayed(() -> {
            if (lockout.getMode() == MiuiFaceLockout.PERMANENT) {
                return;
            }
            lockout.onTimedLockoutExpired();
            final MiuiFaceSession session = getSession(userId);
            if (session != null) {
                session.notifyLockoutCleared();
            }
        }, lockout, delayMs);
    }

    void cancelLockoutExpiry(int userId) {
        mHandler.removeCallbacksAndMessages(getLockout(userId));
    }

    long newChallenge(int userId) {
        pruneChallenges();
        long value;
        do {
            value = mRandom.nextLong();
        } while (value == 0);
        if (mChallenges.size() >= MAX_CHALLENGES) {
            mChallenges.remove(0);
        }
        mChallenges.add(new Challenge(userId, value, SystemClock.elapsedRealtime()));
        return value;
    }

    void revokeChallenge(int userId, long value) {
        mChallenges.removeIf(c -> c.userId == userId && c.value == value);
    }

    boolean isValidChallenge(int userId, long value) {
        pruneChallenges();
        for (Challenge c : mChallenges) {
            if (c.userId == userId && c.value == value) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code hat} was issued for a credential of {@code userId}. Gatekeeper puts the
     * secure user id (SID) of the user's credential in {@link HardwareAuthToken#userId}, never
     * the Android user id. The HAL holds no key of the Keystore HMAC, so the MAC of the token
     * cannot be checked here: the SID, and for an enrollment the challenge, bind the token to
     * the user and to the request.
     */
    static boolean isTokenOfUser(@Nullable HardwareAuthToken hat, int userId) {
        if (hat == null) {
            return false;
        }
        final long sid;
        try {
            sid = GateKeeper.getSecureUserId(userId);
        } catch (IllegalStateException e) {
            Slog.w(TAG, "No secure user id for user " + userId, e);
            return false;
        }
        return sid != GateKeeper.INVALID_SECURE_USER_ID && hat.userId == sid;
    }

    private void pruneChallenges() {
        final long now = SystemClock.elapsedRealtime();
        mChallenges.removeIf(c -> now - c.createdAt > CHALLENGE_TIMEOUT_MS);
    }

    /**
     * Makes {@code op} the operation that owns the engine. The framework runs one operation at
     * a time; an operation still running here was lost by the framework and is cancelled.
     */
    void setActiveOp(@NonNull MiuiFaceSession.Op op) {
        if (mActiveOp != null && mActiveOp != op && !mActiveOp.isFinished()) {
            Slog.w(TAG, "Replacing unfinished " + mActiveOp + " with " + op);
            mActiveOp.abort();
        }
        mActiveOp = op;
    }

    /** Ends the running operation of {@code session}, if any, as cancelled. */
    void abortActiveOpOf(@NonNull MiuiFaceSession session) {
        if (mActiveOp != null && !mActiveOp.isFinished() && mActiveOp.getSession() == session) {
            mActiveOp.abort();
        }
    }

    void clearActiveOp(@NonNull MiuiFaceSession.Op op) {
        if (mActiveOp == op) {
            mActiveOp = null;
        }
    }

    /**
     * Runs {@code onAvailable} once the engine service runs, or {@code onTimeout} after
     * {@code timeoutMs}; neither runs if {@code op} finishes first.
     */
    void whenEngineAvailable(@NonNull MiuiFaceSession.Op op, long timeoutMs,
            @NonNull Runnable onAvailable, @NonNull Runnable onTimeout) {
        if (mEngine.isAvailable()) {
            onAvailable.run();
            return;
        }
        Slog.i(TAG, op + " waits for the engine");
        final EngineWaiter waiter = new EngineWaiter(op, onAvailable, onTimeout);
        mEngineWaiters.add(waiter);
        mHandler.postDelayed(() -> {
            if (mEngineWaiters.remove(waiter) && !op.isFinished()) {
                Slog.w(TAG, op + ": engine did not start");
                onTimeout.run();
            }
        }, timeoutMs);
    }

    @Override
    public void onEngineAvailable() {
        final List<EngineWaiter> waiters = new ArrayList<>(mEngineWaiters);
        mEngineWaiters.clear();
        for (EngineWaiter waiter : waiters) {
            if (!waiter.op.isFinished()) {
                waiter.onAvailable.run();
            }
        }
    }

    @Override
    public void onEngineDied() {
        if (mActiveOp != null && !mActiveOp.isFinished()) {
            mActiveOp.onEngineDied();
        }
    }

    /** Removes the waiters of a finished operation. */
    void dropWaiters(@NonNull MiuiFaceSession.Op op) {
        for (Iterator<EngineWaiter> it = mEngineWaiters.iterator(); it.hasNext(); ) {
            if (it.next().op == op) {
                it.remove();
            }
        }
    }
}
