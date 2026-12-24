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
import android.graphics.RectF;
import android.hardware.biometrics.common.ICancellationSignal;
import android.hardware.biometrics.common.OperationContext;
import android.hardware.biometrics.face.AuthenticateSuccess;
import android.hardware.biometrics.face.AuthenticationFrame;
import android.hardware.biometrics.face.BaseFrame;
import android.hardware.biometrics.face.EnrollmentFrame;
import android.hardware.biometrics.face.EnrollmentStage;
import android.hardware.biometrics.face.EnrollmentStageConfig;
import android.hardware.biometrics.face.Error;
import android.hardware.biometrics.face.FaceEnrollOptions;
import android.hardware.biometrics.face.ISession;
import android.hardware.biometrics.face.ISessionCallback;
import android.hardware.common.NativeHandle;
import android.hardware.keymaster.HardwareAuthToken;
import android.hardware.keymaster.HardwareAuthenticatorType;
import android.hardware.keymaster.Timestamp;
import android.os.Handler;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Slog;
import android.view.Surface;

import com.android.server.biometrics.HardwareAuthTokenUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Session of one user with {@link MiuiFaceHal}. Every call returns at once; the work runs on
 * the HAL handler and ends with the callbacks the face HAL contract prescribes: exactly one
 * final callback per operation (success, rejection, lockout or error), onError(CANCELED) after
 * a cancellation, and onSessionClosed after close.
 */
final class MiuiFaceSession extends ISession.Stub {
    private static final String TAG = "MiuiFaceSession";

    /** The engine treats requests of the keyguard package as device unlock requests. */
    private static final String AUTH_PACKAGE = "com.android.systemui";
    private static final String ENROLL_PACKAGE = "com.android.settings";

    /** Without a decision the engine ends an authentication with TIMEOUT after this. */
    private static final int AUTH_TIMEOUT_MS = 4500;
    private static final int ENROLL_TIMEOUT_MS = 60_000;
    /** Margin after the engine's own timeouts before the HAL gives up on the engine. */
    private static final int WATCHDOG_MARGIN_MS = 3000;
    private static final long ENGINE_WAIT_MS = 3000;
    private static final long ENUMERATE_ENGINE_WAIT_MS = 10_000;
    private static final long REMOVE_STEP_TIMEOUT_MS = 5000;
    private static final int ENROLL_STEPS = 1;
    /** Where the face must be in the portrait 480x640 analysis image of the engine. */
    private static final RectF ENROLL_AREA = new RectF(20f, 20f, 460f, 600f);

    private final MiuiFaceHal mHal;
    private final Handler mHandler;
    private final MiuiFaceEngine mEngine;
    private final int mUserId;
    private final ISessionCallback mCallback;
    private volatile boolean mClosed;

    MiuiFaceSession(@NonNull MiuiFaceHal hal, int userId, @NonNull ISessionCallback callback) {
        mHal = hal;
        mHandler = hal.getHandler();
        mEngine = hal.getEngine();
        mUserId = userId;
        mCallback = callback;
    }

    boolean isClosed() {
        return mClosed;
    }

    @Override
    public int getInterfaceVersion() {
        return this.VERSION;
    }

    @Override
    public String getInterfaceHash() {
        return this.HASH;
    }

    // Challenges

    @Override
    public void generateChallenge() {
        mHandler.post(() -> {
            final long challenge = mHal.newChallenge(mUserId);
            deliver(() -> mCallback.onChallengeGenerated(challenge));
        });
    }

    @Override
    public void revokeChallenge(long challenge) {
        mHandler.post(() -> {
            mHal.revokeChallenge(mUserId, challenge);
            deliver(() -> mCallback.onChallengeRevoked(challenge));
        });
    }

    // Enrollment

    @Override
    public EnrollmentStageConfig[] getEnrollmentConfig(byte enrollmentType) {
        return new EnrollmentStageConfig[0];
    }

    @Override
    public ICancellationSignal enroll(HardwareAuthToken hat, byte enrollmentType,
            byte[] features, NativeHandle previewSurface) {
        // A native handle cannot be turned back into a Surface: enroll without a preview.
        return startEnroll(hat, null);
    }

    @Override
    public ICancellationSignal enrollWithContext(HardwareAuthToken hat, byte enrollmentType,
            byte[] features, NativeHandle previewSurface, OperationContext context) {
        return startEnroll(hat, null);
    }

    @Override
    public ICancellationSignal enrollWithOptions(FaceEnrollOptions options) {
        return startEnroll(options.hardwareAuthToken, options.surfacePreview);
    }

    private ICancellationSignal startEnroll(HardwareAuthToken hat, @Nullable Surface preview) {
        final EnrollOp op = new EnrollOp(hat, preview);
        mHandler.post(op::start);
        return op.mSignal;
    }

    // Authentication

    @Override
    public ICancellationSignal authenticate(long operationId) {
        final AuthOp op = new AuthOp(operationId);
        mHandler.post(op::start);
        return op.mSignal;
    }

    @Override
    public ICancellationSignal authenticateWithContext(long operationId,
            OperationContext context) {
        return authenticate(operationId);
    }

    @Override
    public ICancellationSignal detectInteraction() {
        // Not offered: SensorProps.supportsDetectInteraction is false.
        final Op op = new Op("detectInteraction") {
            @Override
            void start() {
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
            }
        };
        mHandler.post(op::start);
        return op.mSignal;
    }

    @Override
    public ICancellationSignal detectInteractionWithContext(OperationContext context) {
        return detectInteraction();
    }

    @Override
    public void onContextChanged(OperationContext context) {
        // The engine does not use the display or fold state.
    }

    // Enrollments

    @Override
    public void enumerateEnrollments() {
        final Op op = new Op("enumerate") {
            @Override
            void start() {
                if (!MiuiFaceHal.isOwner(mUserId)) {
                    report(new int[0]);
                    return;
                }
                mHal.whenEngineAvailable(this, ENUMERATE_ENGINE_WAIT_MS, () -> {
                    final int[] ids = mEngine.getEnrolledFaceIds(mUserId, ENROLL_PACKAGE);
                    if (ids != null) {
                        mHal.getStore().setEnrollments(mUserId, ids);
                        report(ids);
                    } else {
                        reportCached();
                    }
                }, this::reportCached);
            }

            /**
             * Without the engine the last known enrollments are reported: an empty list would
             * make the framework drop a face that the engine still holds.
             */
            private void reportCached() {
                report(mHal.getStore().getEnrollments(mUserId));
            }

            private void report(int[] ids) {
                finish();
                deliver(() -> mCallback.onEnrollmentsEnumerated(ids));
            }
        };
        mHandler.post(op::start);
    }

    @Override
    public void removeEnrollments(int[] enrollmentIds) {
        final RemoveOp op = new RemoveOp(enrollmentIds.clone());
        mHandler.post(op::start);
    }

    // Features: the engine has none of the optional features (attention, diverse poses).

    @Override
    public void getFeatures() {
        mHandler.post(() -> deliver(() -> mCallback.onFeaturesRetrieved(new byte[0])));
    }

    @Override
    public void setFeature(HardwareAuthToken hat, byte feature, boolean enabled) {
        mHandler.post(() -> {
            if (enabled) {
                deliver(() -> mCallback.onError(Error.UNABLE_TO_PROCESS, 0));
            } else {
                deliver(() -> mCallback.onFeatureSet(feature));
            }
        });
    }

    // Authenticator id

    @Override
    public void getAuthenticatorId() {
        mHandler.post(() -> {
            final long id = mHal.getStore().getAuthenticatorId(mUserId);
            deliver(() -> mCallback.onAuthenticatorIdRetrieved(id));
        });
    }

    @Override
    public void invalidateAuthenticatorId() {
        mHandler.post(() -> {
            final long id = mHal.getStore().invalidateAuthenticatorId(mUserId);
            deliver(() -> mCallback.onAuthenticatorIdInvalidated(id));
        });
    }

    // Lockout

    @Override
    public void resetLockout(HardwareAuthToken hat) {
        mHandler.post(() -> {
            if (!MiuiFaceHal.isTokenOfUser(hat, mUserId)) {
                Slog.w(TAG, "resetLockout without a credential token of the user");
                deliver(() -> mCallback.onError(Error.UNABLE_TO_PROCESS, 0));
                return;
            }
            mHal.cancelLockoutExpiry(mUserId);
            mHal.getLockout(mUserId).reset();
            deliver(mCallback::onLockoutCleared);
        });
    }

    /** End of a timed lockout, from the HAL timer. */
    void notifyLockoutCleared() {
        deliver(mCallback::onLockoutCleared);
    }

    @Override
    public void close() {
        mHandler.post(() -> {
            // An operation still running gets its final callback before the session ends.
            mHal.abortActiveOpOf(this);
            mClosed = true;
            try {
                mCallback.onSessionClosed();
            } catch (RemoteException e) {
                Slog.w(TAG, "onSessionClosed failed", e);
            }
        });
    }

    private interface Notification {
        void run() throws RemoteException;
    }

    private void deliver(Notification notification) {
        if (mClosed) {
            return;
        }
        try {
            notification.run();
        } catch (RemoteException e) {
            Slog.w(TAG, "Callback failed", e);
        }
    }

    // Operations

    /** One operation of this session; all methods run on the HAL handler. */
    abstract class Op {
        private final String mName;
        private boolean mFinished;
        final ICancellationSignal mSignal = new ICancellationSignal.Stub() {
            @Override
            public void cancel() {
                mHandler.post(Op.this::onCancel);
            }

            @Override
            public int getInterfaceVersion() {
                return this.VERSION;
            }

            @Override
            public String getInterfaceHash() {
                return this.HASH;
            }
        };

        Op(String name) {
            mName = name;
        }

        abstract void start();

        MiuiFaceSession getSession() {
            return MiuiFaceSession.this;
        }

        boolean isFinished() {
            return mFinished;
        }

        /** Marks the operation done; later engine callbacks and timers are ignored. */
        void finish() {
            if (mFinished) {
                return;
            }
            mFinished = true;
            mHandler.removeCallbacksAndMessages(this);
            mHal.dropWaiters(this);
            mHal.clearActiveOp(this);
            onFinished();
        }

        /** Releases the engine request of the operation. */
        void onFinished() {}

        /** Stops the engine work of the operation; the operation is already finished. */
        void stopEngine() {}

        void finishWithError(byte error, int vendorCode) {
            if (mFinished) {
                return;
            }
            stopEngine();
            finish();
            deliver(() -> mCallback.onError(error, vendorCode));
        }

        /** The framework cancelled the operation. */
        void onCancel() {
            finishWithError(Error.CANCELED, 0);
        }

        /** Another operation took the engine over; ends this one as cancelled. */
        void abort() {
            finishWithError(Error.CANCELED, 0);
        }

        void onEngineDied() {
            finishWithError(Error.HW_UNAVAILABLE, 0);
        }

        /** Gives up on an engine that stopped answering. */
        void startWatchdog(long timeoutMs, byte error) {
            mHandler.postDelayed(() -> {
                Slog.w(TAG, Op.this + ": no answer from the engine");
                finishWithError(error, 0);
            }, this, timeoutMs);
        }

        @Override
        public String toString() {
            return mName + "(user " + mUserId + ")";
        }
    }

    private final class AuthOp extends Op implements MiuiFaceEngine.Callback {
        private final long mOperationId;
        @Nullable private MiuiFaceEngine.Operation mRequest;

        AuthOp(long operationId) {
            super("authenticate");
            mOperationId = operationId;
        }

        @Override
        void start() {
            if (isFinished()) {
                return;
            }
            if (!MiuiFaceHal.isOwner(mUserId)) {
                // Other users have no face; the framework does not start this normally.
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
                return;
            }
            final MiuiFaceLockout lockout = mHal.getLockout(mUserId);
            switch (lockout.getMode()) {
                case MiuiFaceLockout.TIMED: {
                    final long remaining = lockout.getRemainingMs();
                    finish();
                    deliver(() -> mCallback.onLockoutTimed(remaining));
                    return;
                }
                case MiuiFaceLockout.PERMANENT:
                    finish();
                    deliver(mCallback::onLockoutPermanent);
                    return;
                default:
                    break;
            }
            mHal.setActiveOp(this);
            mHal.whenEngineAvailable(this, ENGINE_WAIT_MS, this::request,
                    () -> finishWithError(Error.HW_UNAVAILABLE, 0));
        }

        private void request() {
            mRequest = mEngine.newOperation("authenticate", this);
            if (!mEngine.authenticate(mRequest, mOperationId, mUserId, AUTH_PACKAGE,
                    AUTH_TIMEOUT_MS)) {
                finishWithError(Error.HW_UNAVAILABLE, 0);
                return;
            }
            startWatchdog(AUTH_TIMEOUT_MS + WATCHDOG_MARGIN_MS, Error.TIMEOUT);
        }

        @Override
        void stopEngine() {
            if (mRequest != null && !mRequest.isClosed()) {
                mEngine.cancelAuthenticate(mRequest, AUTH_PACKAGE);
            }
        }

        @Override
        void onFinished() {
            if (mRequest != null) {
                mRequest.close();
            }
        }

        @Override
        public void onAcquired(int acquiredInfo, int vendorCode) {
            if (acquiredInfo == MiuiFaceCodes.MIUI_CAMERA_OPEN_FAILED) {
                finishWithError(Error.HW_UNAVAILABLE, 0);
                return;
            }
            final MiuiFaceCodes.Acquired acquired = MiuiFaceCodes.toAcquired(acquiredInfo);
            if (acquired == null) {
                return;
            }
            final AuthenticationFrame frame = new AuthenticationFrame();
            frame.data = baseFrame(acquired);
            deliver(() -> mCallback.onAuthenticationFrame(frame));
        }

        @Override
        public void onAuthenticated(int faceId) {
            if (isFinished()) {
                return;
            }
            mHal.cancelLockoutExpiry(mUserId);
            mHal.getLockout(mUserId).reset();
            final AuthenticateSuccess result = new AuthenticateSuccess();
            result.enrollmentId = faceId;
            result.hat = authToken(mOperationId);
            finish();
            deliver(() -> mCallback.onAuthenticationSucceededWithResult(result));
        }

        @Override
        public void onRejected() {
            if (isFinished()) {
                return;
            }
            final int lockout = mHal.getLockout(mUserId).addFailure();
            finish();
            // A rejection that starts a lockout is reported as the lockout only: the face
            // client of the framework ends on its first final callback.
            if (lockout == MiuiFaceLockout.TIMED) {
                mHal.scheduleLockoutExpiry(mUserId, MiuiFaceLockout.TIMED_DURATION_MS);
                deliver(() -> mCallback.onLockoutTimed(MiuiFaceLockout.TIMED_DURATION_MS));
            } else if (lockout == MiuiFaceLockout.PERMANENT) {
                mHal.cancelLockoutExpiry(mUserId);
                deliver(mCallback::onLockoutPermanent);
            } else {
                deliver(mCallback::onAuthenticationFailed);
            }
        }

        @Override
        public void onError(int error, int vendorCode) {
            if (isFinished()) {
                return;
            }
            finish();
            final byte halError = MiuiFaceCodes.toError(error);
            deliver(() -> mCallback.onError(halError, 0));
        }
    }

    private final class EnrollOp extends Op implements MiuiFaceEngine.Callback {
        private final HardwareAuthToken mHat;
        @Nullable private final Surface mPreview;
        @Nullable private MiuiFaceEngine.Operation mRequest;

        EnrollOp(HardwareAuthToken hat, @Nullable Surface preview) {
            super("enroll");
            mHat = hat;
            mPreview = preview;
        }

        @Override
        void start() {
            if (isFinished()) {
                return;
            }
            if (!MiuiFaceHal.isOwner(mUserId)) {
                finishWithError(Error.VENDOR, MiuiFaceCodes.VENDOR_ERROR_OWNER_ONLY);
                return;
            }
            if (!MiuiFaceHal.isTokenOfUser(mHat, mUserId)) {
                Slog.w(TAG, "enroll without a credential token of the user");
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
                return;
            }
            if (!mHal.isValidChallenge(mUserId, mHat.challenge)) {
                Slog.w(TAG, "enroll without a valid challenge");
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
                return;
            }
            mHal.setActiveOp(this);
            mHal.whenEngineAvailable(this, ENGINE_WAIT_MS, this::request,
                    () -> finishWithError(Error.HW_UNAVAILABLE, 0));
        }

        private void request() {
            if (mPreview != null && !mPreview.isValid()) {
                Slog.w(TAG, "Preview surface is gone");
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
                return;
            }
            mRequest = mEngine.newOperation("enroll", this);
            if (!mEngine.enroll(mRequest, HardwareAuthTokenUtils.toByteArray(mHat), mUserId,
                    ENROLL_PACKAGE, mPreview, ENROLL_AREA, ENROLL_AREA, ENROLL_STEPS,
                    ENROLL_TIMEOUT_MS)) {
                finishWithError(Error.HW_UNAVAILABLE, 0);
                return;
            }
            startWatchdog(ENROLL_TIMEOUT_MS + WATCHDOG_MARGIN_MS, Error.TIMEOUT);
        }

        @Override
        void stopEngine() {
            if (mRequest != null && !mRequest.isClosed()) {
                mEngine.cancelEnroll(mRequest);
            }
        }

        @Override
        void onFinished() {
            if (mRequest != null) {
                mRequest.close();
            }
        }

        @Override
        public void onAcquired(int acquiredInfo, int vendorCode) {
            if (acquiredInfo == MiuiFaceCodes.MIUI_CAMERA_OPEN_FAILED) {
                finishWithError(Error.HW_UNAVAILABLE, 0);
                return;
            }
            final MiuiFaceCodes.Acquired acquired = MiuiFaceCodes.toAcquired(acquiredInfo);
            if (acquired == null) {
                return;
            }
            final EnrollmentFrame frame = new EnrollmentFrame();
            frame.cell = null;
            frame.stage = acquired.info == android.hardware.biometrics.face.AcquiredInfo.START
                    ? EnrollmentStage.FIRST_FRAME_RECEIVED : EnrollmentStage.WAITING_FOR_CENTERING;
            frame.data = baseFrame(acquired);
            deliver(() -> mCallback.onEnrollmentFrame(frame));
        }

        @Override
        public void onEnrollResult(int faceId, int remaining) {
            if (isFinished()) {
                return;
            }
            if (faceId == 0) {
                finishWithError(Error.UNABLE_TO_PROCESS, 0);
                return;
            }
            final int[] known = mHal.getStore().getEnrollments(mUserId);
            final int[] ids = Arrays.copyOf(known, known.length + 1);
            ids[known.length] = faceId;
            final int[] engineIds = mEngine.getEnrolledFaceIds(mUserId, ENROLL_PACKAGE);
            mHal.getStore().setEnrollments(mUserId, engineIds != null ? engineIds : ids);
            finish();
            deliver(() -> mCallback.onEnrollmentProgress(faceId, 0 /* remaining */));
        }

        @Override
        public void onError(int error, int vendorCode) {
            if (isFinished()) {
                return;
            }
            finish();
            final byte halError = MiuiFaceCodes.toError(error);
            deliver(() -> mCallback.onError(halError, 0));
        }
    }

    private final class RemoveOp extends Op {
        private final int[] mIds;
        private final List<Integer> mRemoved = new ArrayList<>();
        private int mNext;
        @Nullable private MiuiFaceEngine.Operation mRequest;

        RemoveOp(int[] ids) {
            super("remove");
            mIds = ids;
        }

        @Override
        void start() {
            if (!MiuiFaceHal.isOwner(mUserId)) {
                // Nothing of other users is stored: their removal is complete at once.
                finish();
                deliver(() -> mCallback.onEnrollmentsRemoved(mIds));
                return;
            }
            mHal.setActiveOp(this);
            mHal.whenEngineAvailable(this, ENGINE_WAIT_MS, this::removeNext,
                    () -> finishWithError(Error.HW_UNAVAILABLE, 0));
        }

        private void removeNext() {
            if (isFinished()) {
                return;
            }
            final int[] engineIds = mEngine.getEnrolledFaceIds(mUserId, ENROLL_PACKAGE);
            while (mNext < mIds.length) {
                final int id = mIds[mNext++];
                if (engineIds != null && Arrays.stream(engineIds).noneMatch(e -> e == id)) {
                    // Already gone from the engine.
                    mRemoved.add(id);
                    continue;
                }
                if (mRequest != null) {
                    mRequest.close();
                }
                mRequest = mEngine.newOperation("remove " + id, new MiuiFaceEngine.Callback() {
                    @Override
                    public void onRemoved(int faceId, int remaining) {
                        if (isFinished()) {
                            return;
                        }
                        // One answer per template: later ones of this request are dropped.
                        mRequest.close();
                        mHandler.removeCallbacksAndMessages(RemoveOp.this);
                        mRemoved.add(id);
                        removeNext();
                    }

                    @Override
                    public void onError(int error, int vendorCode) {
                        if (!isFinished()) {
                            failRemoval();
                        }
                    }
                });
                if (!mEngine.remove(mRequest, id, mUserId)) {
                    failRemoval();
                    return;
                }
                startWatchdog(REMOVE_STEP_TIMEOUT_MS, Error.UNABLE_TO_REMOVE);
                return;
            }
            final int[] removed = mRemoved.stream().mapToInt(Integer::intValue).toArray();
            updateStore();
            finish();
            deliver(() -> mCallback.onEnrollmentsRemoved(removed));
        }

        private void failRemoval() {
            updateStore();
            finishWithError(Error.UNABLE_TO_REMOVE, 0);
        }

        private void updateStore() {
            final int[] engineIds = mEngine.getEnrolledFaceIds(mUserId, ENROLL_PACKAGE);
            if (engineIds != null) {
                mHal.getStore().setEnrollments(mUserId, engineIds);
            } else {
                final int[] left = Arrays.stream(mHal.getStore().getEnrollments(mUserId))
                        .filter(e -> !mRemoved.contains(e)).toArray();
                mHal.getStore().setEnrollments(mUserId, left);
            }
        }

        @Override
        void onFinished() {
            if (mRequest != null) {
                mRequest.close();
            }
        }

        @Override
        void onCancel() {
            // Removal is not cancellable in the HAL contract; let it complete.
        }
    }

    private static BaseFrame baseFrame(MiuiFaceCodes.Acquired acquired) {
        final BaseFrame frame = new BaseFrame();
        frame.acquiredInfo = acquired.info;
        frame.vendorCode = acquired.vendorCode;
        frame.pan = 0f;
        frame.tilt = 0f;
        frame.distance = 0f;
        frame.isCancellable = false;
        return frame;
    }

    /**
     * Token of a successful authentication. A convenience sensor's token never reaches
     * Keystore (only tokens of strong sensors are added there), and the HAL holds no key of
     * the Keystore HMAC, so the MAC stays empty and the type says no Keystore authenticator.
     */
    private HardwareAuthToken authToken(long operationId) {
        final HardwareAuthToken hat = new HardwareAuthToken();
        hat.challenge = operationId;
        hat.userId = mUserId;
        hat.authenticatorId = mHal.getStore().getAuthenticatorId(mUserId);
        hat.authenticatorType = HardwareAuthenticatorType.NONE;
        hat.timestamp = new Timestamp();
        hat.timestamp.milliSeconds = SystemClock.elapsedRealtime();
        hat.mac = new byte[32];
        return hat;
    }
}
