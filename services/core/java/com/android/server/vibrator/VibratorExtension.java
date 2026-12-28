/*
 * Copyright (C) 2026 The PixelExperience Reborn Project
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

package com.android.server.vibrator;

import android.annotation.Nullable;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.VibrationEffect;
import android.util.Slog;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.annotations.VisibleForTesting;

/**
 * The amplitude control of the vibrator service of Xiaomi vendor images, which their framework
 * uses for its haptic strength setting.
 *
 * <p>That service plays the predefined effects with the waveforms tuned for the device, at a
 * gain of 37.5% to 100% of the strongest vibration: 37.5% + 62.5% x amplitude. Without this
 * control the amplitude comes from the effect strength only (light 0, medium 0.5, strong 1);
 * with it, the next effect plays at the amplitude given here, so every effect follows the
 * strength the user set for its kind of vibration, in fine steps.
 *
 * <p>The control is an extension of the {@code IVibrator} binder of the service, with the
 * interface {@code vendor.hardware.vibratorfeature.IVibratorExt}. Only its
 * {@code setAmplitudeExt(float amplitude, int flag)} call is used: flag 1 sets the amplitude of
 * the next effect only. The service is looked up again after it restarts, and the control is
 * left unused on devices whose service has no such extension.
 */
final class VibratorExtension {
    private static final String TAG = "VibratorExtension";

    @VisibleForTesting
    static final String DESCRIPTOR = "vendor.hardware.vibratorfeature.IVibratorExt";
    /** setAmplitudeExt is the fifth call of the interface. */
    @VisibleForTesting
    static final int TRANSACTION_SET_AMPLITUDE_EXT = IBinder.FIRST_CALL_TRANSACTION + 4;
    /** The amplitude applies to the next predefined effect only. */
    @VisibleForTesting
    static final int FLAG_NEXT_EFFECT = 1;

    /** The gain the service plays an effect with at amplitude 0, out of 1: 12287 / 32767. */
    @VisibleForTesting
    static final float MIN_GAIN = 12287f / 32767f;
    /**
     * The share of the amplitude of the strength the user set that the lightest effect of a
     * vibration keeps: the strength of an effect relative to the vibration only shapes the
     * vibration, the strength the user set leads.
     */
    @VisibleForTesting
    static final float MIN_RELATIVE_AMPLITUDE = 0.4f;

    private static final VibratorExtension sInstance = new VibratorExtension();

    private final Object mLock = new Object();
    @GuardedBy("mLock")
    @Nullable
    private IBinder mVibratorBinder;
    @GuardedBy("mLock")
    @Nullable
    private IBinder mExtension;
    @GuardedBy("mLock")
    private boolean mLoggedMissing;

    static VibratorExtension getInstance() {
        return sInstance;
    }

    /**
     * The amplitude that plays an effect at a strength, in percent of the strongest vibration,
     * scaled by the strength of the effect relative to the others of its vibration.
     */
    static float effectAmplitude(int strengthPercent, float relativeScale) {
        float gain = Math.max(0f, Math.min(1f, strengthPercent / 100f));
        float amplitude = (gain - MIN_GAIN) / (1f - MIN_GAIN);
        amplitude = Math.max(0f, Math.min(1f, amplitude));
        float relative = Math.max(0f, Math.min(1f, relativeScale));
        return amplitude * (MIN_RELATIVE_AMPLITUDE + (1f - MIN_RELATIVE_AMPLITUDE) * relative);
    }

    /**
     * The effect strength that plays an amplitude where the amplitude control is not available:
     * the service plays the strengths at the amplitudes 0, 0.5 and 1.
     */
    static int effectStrengthFor(float amplitude) {
        if (amplitude >= 0.75f) {
            return VibrationEffect.EFFECT_STRENGTH_STRONG;
        }
        return amplitude >= 0.25f
                ? VibrationEffect.EFFECT_STRENGTH_MEDIUM
                : VibrationEffect.EFFECT_STRENGTH_LIGHT;
    }

    /**
     * Sets the amplitude of the next predefined effect the vibrator service plays.
     *
     * @return true if the service took it, false if it has no amplitude control.
     */
    boolean setNextEffectAmplitude(float amplitude) {
        synchronized (mLock) {
            IBinder extension = getExtensionLocked();
            if (extension == null) {
                return false;
            }
            Parcel data = Parcel.obtain(extension);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR);
                data.writeFloat(Math.max(0f, Math.min(1f, amplitude)));
                data.writeInt(FLAG_NEXT_EFFECT);
                if (!extension.transact(TRANSACTION_SET_AMPLITUDE_EXT, data, reply, 0)) {
                    Slog.w(TAG, "Amplitude control did not take the call");
                    return false;
                }
                reply.readException();
                return true;
            } catch (RemoteException | RuntimeException e) {
                Slog.w(TAG, "Failed to set the amplitude of the next effect", e);
                mExtension = null;
                mVibratorBinder = null;
                return false;
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
    }

    @GuardedBy("mLock")
    @Nullable
    private IBinder getExtensionLocked() {
        if (mVibratorBinder != null && mVibratorBinder.isBinderAlive()) {
            return mExtension;
        }
        mVibratorBinder = null;
        mExtension = null;
        String service = VintfHalVibrator.getDeclaredVibratorService();
        if (service == null) {
            return null;
        }
        IBinder binder = ServiceManager.checkService(service);
        if (binder == null) {
            // Not running yet: looked up again at the next effect.
            return null;
        }
        IBinder extension = null;
        try {
            extension = binder.getExtension();
            if (extension != null && !DESCRIPTOR.equals(extension.getInterfaceDescriptor())) {
                extension = null;
            }
        } catch (RemoteException e) {
            Slog.w(TAG, "Failed to get the extension of " + service, e);
            return null;
        }
        mVibratorBinder = binder;
        mExtension = extension;
        if (extension == null && !mLoggedMissing) {
            mLoggedMissing = true;
            Slog.i(TAG, service + " has no amplitude control, effects play at their strength");
        } else if (extension != null) {
            Slog.i(TAG, "Amplitude control of " + service + " connected");
        }
        return extension;
    }
}
