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
import android.hardware.face.Face;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.IServiceCallback;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Slog;
import android.view.Surface;

import java.util.ArrayList;
import java.util.List;

/**
 * Client of the face engine of HyperOS: the binder service {@code miui.face.FaceService} that the
 * persistent system app {@code com.miui.face} (Biometric.apk of the stock firmware) publishes. The
 * engine owns the front camera session and the face templates; this class speaks its wire
 * protocol and hands its callbacks to the face HAL on the HAL's handler.
 *
 * <p>Every request gets its own {@link Operation}: a client token and a receiver binder of its
 * own. The engine answers on the receiver of the request, so callbacks of a request that was
 * cancelled or replaced are recognised and dropped.
 *
 * <p>All methods but {@link #start()} must be called on the handler given to the constructor.
 */
final class MiuiFaceEngine {
    private static final String TAG = "MiuiFaceEngine";

    /** Package of the engine app. */
    static final String PACKAGE = "com.miui.face";
    /** Name and interface descriptor of the engine service. */
    static final String SERVICE_NAME = "miui.face.FaceService";
    private static final String DESCRIPTOR = "miui.face.FaceService";
    /** Interface descriptor the engine writes into its callbacks. */
    private static final String RECEIVER_DESCRIPTOR = "receiver.FaceService";

    // Requests of the engine service.
    private static final int TRANSACTION_PRE_INIT_AUTHENTICATE = 2;
    private static final int TRANSACTION_AUTHENTICATE = 3;
    private static final int TRANSACTION_CANCEL_AUTHENTICATE = 4;
    private static final int TRANSACTION_ENROLL = 5;
    private static final int TRANSACTION_CANCEL_ENROLL = 6;
    private static final int TRANSACTION_REMOVE = 7;
    private static final int TRANSACTION_GET_ENROLLED_FACES = 9;
    private static final int TRANSACTION_HAS_ENROLLED_FACES = 12;

    // Callbacks of the engine, sent to the receiver of a request.
    private static final int CALLBACK_ENROLL_RESULT = 201;
    private static final int CALLBACK_ACQUIRED = 202;
    private static final int CALLBACK_AUTHENTICATION_SUCCEEDED = 203;
    private static final int CALLBACK_AUTHENTICATION_FAILED = 204;
    private static final int CALLBACK_ERROR = 205;
    private static final int CALLBACK_REMOVED = 206;
    private static final int CALLBACK_PRE_INIT = 207;
    private static final int CALLBACK_LOCKOUT_RESET = 261;
    private static final int CALLBACK_EXT_CMD = 301;

    /** Enrollment variant with a detection area and an enrollment area. */
    private static final int ENROLL_FLAGS_AREAS = 0;

    /** Results of one engine request, delivered on the handler of the HAL. */
    interface Callback {
        /** Enrollment finished; the engine reports one result with {@code remaining == 0}. */
        default void onEnrollResult(int faceId, int remaining) {}

        /** Feedback about the current camera frame (engine message code). */
        default void onAcquired(int acquiredInfo, int vendorCode) {}

        /** The face matched the enrolled template {@code faceId}. */
        default void onAuthenticated(int faceId) {}

        /** A face was seen but did not match. */
        default void onRejected() {}

        /** The request ended with an error (engine error code). */
        default void onError(int error, int vendorCode) {}

        /** Template {@code faceId} was removed. */
        default void onRemoved(int faceId, int remaining) {}
    }

    /** Availability of the engine service. Called on the handler of the HAL. */
    interface AvailabilityListener {
        void onEngineAvailable();

        void onEngineDied();
    }

    /** One request to the engine. */
    final class Operation {
        private final String mName;
        private final Callback mCallback;
        private final Binder mToken = new Binder();
        private final Receiver mReceiver = new Receiver(this);
        private boolean mClosed;

        private Operation(String name, Callback callback) {
            mName = name;
            mCallback = callback;
        }

        /** Stops the delivery of further callbacks of this request. */
        void close() {
            mClosed = true;
        }

        boolean isClosed() {
            return mClosed;
        }

        @Override
        public String toString() {
            return mName + (mClosed ? " (closed)" : "");
        }
    }

    private final Handler mHandler;
    private final AvailabilityListener mAvailabilityListener;
    @Nullable private IBinder mService;
    private final IBinder.DeathRecipient mDeathRecipient = new IBinder.DeathRecipient() {
        @Override
        public void binderDied() {
            // Not used: binderDied(IBinder) below identifies the binder that died.
        }

        @Override
        public void binderDied(@NonNull IBinder who) {
            mHandler.post(() -> onServiceDied(who));
        }
    };

    MiuiFaceEngine(@NonNull Handler handler, @NonNull AvailabilityListener listener) {
        mHandler = handler;
        mAvailabilityListener = listener;
    }

    /**
     * Starts following the engine service: service manager reports its registration at once if
     * it is already running, and again each time the app is restarted.
     */
    void start() {
        try {
            ServiceManager.registerForNotifications(SERVICE_NAME, new IServiceCallback.Stub() {
                @Override
                public void onRegistration(String name, IBinder binder) {
                    mHandler.post(() -> onServiceRegistered(binder));
                }
            });
        } catch (RemoteException | RuntimeException e) {
            Slog.e(TAG, "Unable to follow " + SERVICE_NAME, e);
        }
    }

    boolean isAvailable() {
        return getService() != null;
    }

    /** New request whose callbacks go to {@code callback}. */
    Operation newOperation(@NonNull String name, @NonNull Callback callback) {
        return new Operation(name, callback);
    }

    /** Opens the camera and loads the template ahead of an authentication. */
    boolean preInitAuthenticate(@NonNull Operation op, @NonNull String opPackageName) {
        return call(op, TRANSACTION_PRE_INIT_AUTHENTICATE, false, data -> {
            data.writeStrongBinder(op.mToken);
            data.writeString(opPackageName);
            data.writeStrongBinder(op.mReceiver);
        });
    }

    /**
     * Starts an authentication; it ends with one of onAuthenticated, onRejected or onError (the
     * engine reports a timeout after {@code timeoutMs} without a decision).
     */
    boolean authenticate(@NonNull Operation op, long operationId, int userId,
            @NonNull String opPackageName, int timeoutMs) {
        return call(op, TRANSACTION_AUTHENTICATE, true, data -> {
            data.writeStrongBinder(op.mToken);
            data.writeLong(operationId);
            data.writeInt(userId);
            data.writeStrongBinder(op.mReceiver);
            data.writeInt(0 /* flags */);
            data.writeString(opPackageName);
            data.writeInt(timeoutMs);
        });
    }

    boolean cancelAuthenticate(@NonNull Operation op, @NonNull String opPackageName) {
        return call(op, TRANSACTION_CANCEL_AUTHENTICATE, false, data -> {
            data.writeStrongBinder(op.mToken);
            data.writeString(opPackageName);
        });
    }

    /**
     * Starts an enrollment that draws the camera preview into {@code preview} (may be null).
     * The areas are in the coordinates of the portrait 480x640 analysis image and must be set:
     * the engine dereferences them.
     */
    boolean enroll(@NonNull Operation op, @NonNull byte[] hardwareAuthToken, int userId,
            @NonNull String opPackageName, @Nullable Surface preview, @NonNull RectF detectArea,
            @NonNull RectF enrollArea, int steps, int timeoutMs) {
        return call(op, TRANSACTION_ENROLL, true, data -> {
            data.writeStrongBinder(op.mToken);
            data.writeByteArray(hardwareAuthToken);
            data.writeInt(userId);
            data.writeStrongBinder(op.mReceiver);
            data.writeInt(ENROLL_FLAGS_AREAS);
            data.writeString(opPackageName);
            writeParcelable(data, preview);
            writeParcelable(data, detectArea);
            writeParcelable(data, enrollArea);
            data.writeInt(steps);
            data.writeInt(timeoutMs);
        });
    }

    boolean cancelEnroll(@NonNull Operation op) {
        return call(op, TRANSACTION_CANCEL_ENROLL, false,
                data -> data.writeStrongBinder(op.mToken));
    }

    boolean remove(@NonNull Operation op, int faceId, int userId) {
        return call(op, TRANSACTION_REMOVE, false, data -> {
            data.writeStrongBinder(op.mToken);
            data.writeInt(faceId);
            data.writeInt(userId /* groupId */);
            data.writeInt(userId);
            data.writeStrongBinder(op.mReceiver);
        });
    }

    /** Templates the engine holds, or null if the engine could not be asked. */
    @Nullable
    int[] getEnrolledFaceIds(int userId, @NonNull String opPackageName) {
        final IBinder service = getService();
        if (service == null) {
            return null;
        }
        final Parcel data = Parcel.obtain();
        final Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(userId);
            data.writeString(opPackageName);
            service.transact(TRANSACTION_GET_ENROLLED_FACES, data, reply, 0);
            reply.readException();
            final List<Face> faces = new ArrayList<>();
            reply.readTypedList(faces, Face.CREATOR);
            final int[] ids = new int[faces.size()];
            for (int i = 0; i < ids.length; i++) {
                ids[i] = faces.get(i).getBiometricId();
            }
            return ids;
        } catch (RemoteException | RuntimeException e) {
            Slog.e(TAG, "getEnrolledFaces failed", e);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private interface Writer {
        void write(Parcel data);
    }

    private boolean call(Operation op, int code, boolean readsResult, Writer writer) {
        final IBinder service = getService();
        if (service == null) {
            Slog.w(TAG, op + ": engine not running");
            return false;
        }
        final Parcel data = Parcel.obtain();
        final Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            writer.write(data);
            service.transact(code, data, reply, 0);
            reply.readException();
            if (readsResult) {
                final int result = reply.readInt();
                if (result != 0) {
                    Slog.w(TAG, op + ": engine refused, result " + result);
                    return false;
                }
            }
            return true;
        } catch (RemoteException | RuntimeException e) {
            Slog.e(TAG, op + ": transaction " + code + " failed", e);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void writeParcelable(Parcel data, @Nullable android.os.Parcelable value) {
        if (value == null) {
            data.writeInt(0);
        } else {
            data.writeInt(1);
            value.writeToParcel(data, 0);
        }
    }

    @Nullable
    private IBinder getService() {
        if (mService != null && mService.isBinderAlive()) {
            return mService;
        }
        final IBinder service = ServiceManager.checkService(SERVICE_NAME);
        if (service != null) {
            attach(service);
        }
        return mService;
    }

    private void onServiceRegistered(IBinder binder) {
        if (binder != null && binder != mService) {
            attach(binder);
            Slog.i(TAG, "Engine service registered");
            mAvailabilityListener.onEngineAvailable();
        }
    }

    private void attach(IBinder binder) {
        if (binder == mService) {
            return;
        }
        detach();
        try {
            binder.linkToDeath(mDeathRecipient, 0);
            mService = binder;
        } catch (RemoteException e) {
            Slog.w(TAG, "Engine service died while attaching");
        }
    }

    private void detach() {
        if (mService != null) {
            try {
                mService.unlinkToDeath(mDeathRecipient, 0);
            } catch (RuntimeException ignored) {
                // Already dead.
            }
            mService = null;
        }
    }

    private void onServiceDied(IBinder who) {
        if (who != mService) {
            return;
        }
        Slog.w(TAG, "Engine service died");
        detach();
        mAvailabilityListener.onEngineDied();
    }

    /** Receives the callbacks of one request. Binder threads post them to the HAL handler. */
    private final class Receiver extends Binder {
        private final Operation mOperation;

        Receiver(Operation operation) {
            mOperation = operation;
        }

        @Override
        protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply,
                int flags) throws RemoteException {
            if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION) {
                return super.onTransact(code, data, reply, flags);
            }
            // Only the engine (the system uid) may report results.
            if (Binder.getCallingUid() != Process.SYSTEM_UID) {
                Slog.w(TAG, "Callback from uid " + Binder.getCallingUid() + " ignored");
                return false;
            }
            data.enforceInterface(RECEIVER_DESCRIPTOR);
            final Runnable dispatch;
            switch (code) {
                case CALLBACK_ENROLL_RESULT: {
                    data.readLong(); // device id
                    final int faceId = data.readInt();
                    data.readInt(); // group id
                    final int remaining = data.readInt();
                    dispatch = () -> mOperation.mCallback.onEnrollResult(faceId, remaining);
                    break;
                }
                case CALLBACK_ACQUIRED: {
                    data.readLong();
                    final int acquiredInfo = data.readInt();
                    final int vendorCode = data.readInt();
                    dispatch = () -> mOperation.mCallback.onAcquired(acquiredInfo, vendorCode);
                    break;
                }
                case CALLBACK_AUTHENTICATION_SUCCEEDED: {
                    data.readLong();
                    final Face face = data.readInt() != 0 ? Face.CREATOR.createFromParcel(data)
                            : null;
                    data.readInt(); // user id
                    final int faceId = face != null ? face.getBiometricId() : 0;
                    dispatch = faceId != 0
                            ? () -> mOperation.mCallback.onAuthenticated(faceId)
                            : () -> mOperation.mCallback.onRejected();
                    break;
                }
                case CALLBACK_AUTHENTICATION_FAILED:
                    data.readLong();
                    dispatch = () -> mOperation.mCallback.onRejected();
                    break;
                case CALLBACK_ERROR: {
                    data.readLong();
                    final int error = data.readInt();
                    final int vendorCode = data.readInt();
                    dispatch = () -> mOperation.mCallback.onError(error, vendorCode);
                    break;
                }
                case CALLBACK_REMOVED: {
                    data.readLong();
                    final int faceId = data.readInt();
                    data.readInt();
                    final int remaining = data.readInt();
                    dispatch = () -> mOperation.mCallback.onRemoved(faceId, remaining);
                    break;
                }
                case CALLBACK_PRE_INIT:
                case CALLBACK_LOCKOUT_RESET:
                case CALLBACK_EXT_CMD:
                    // The HAL keeps the lockout itself and uses no engine extension.
                    return true;
                default:
                    Slog.w(TAG, "Unknown engine callback " + code);
                    return true;
            }
            mHandler.post(() -> {
                if (!mOperation.isClosed()) {
                    dispatch.run();
                }
            });
            return true;
        }
    }
}
