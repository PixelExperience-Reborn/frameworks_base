/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.display.color;

import static com.android.server.display.color.DisplayTransformManager.LEVEL_COLOR_MATRIX_DISPLAY_CALIBRATION;

import android.annotation.NonNull;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.ColorSpace;
import android.hardware.display.ColorDisplayManager;
import android.hardware.display.DisplayCalibration;
import android.opengl.Matrix;
import android.util.Slog;

import com.android.internal.R;
import com.android.internal.annotations.GuardedBy;
import com.android.internal.annotations.VisibleForTesting;

import java.io.PrintWriter;
import java.util.Arrays;

/**
 * The user's calibration of the display: white point, channel gains, hue and saturation.
 *
 * <p>It sits at the lowest color transform level, so it is the last transform before the panel
 * and also calibrates night display, accessibility transforms and everything else above it.
 */
final class DisplayCalibrationTintController extends TintController {

    /** Display gamma used when the color matrix works on encoded values. */
    private static final float ENCODING_GAMMA = 2.2f;

    private static final float IDENTITY_TOLERANCE = 1e-6f;

    private static final int NUM_VALUES_PER_PRIMARY = 3;
    private static final int NUM_DISPLAY_PRIMARIES_VALS = 4 * NUM_VALUES_PER_PRIMARY;

    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private final float[] mMatrix = new float[16];
    @GuardedBy("mLock")
    private boolean mIsIdentity = true;

    @GuardedBy("mLock")
    private boolean mNeedsLinear = true;
    @GuardedBy("mLock")
    private int[] mNativeColorModes = new int[0];
    @GuardedBy("mLock")
    private ColorSpace.Rgb mNativeColorSpace;
    @GuardedBy("mLock")
    private ColorSpace.Rgb mColorSpace = getSrgb();
    @GuardedBy("mLock")
    private int mColorMode = ColorDisplayManager.COLOR_MODE_NATURAL;

    @GuardedBy("mLock")
    private int mCct = DisplayCalibration.CCT_DEFAULT;
    @GuardedBy("mLock")
    private int mTint = DisplayCalibration.TINT_DEFAULT;
    @GuardedBy("mLock")
    private boolean mAdjustmentsEnabled;
    @GuardedBy("mLock")
    private final int[] mGains = {
            DisplayCalibration.GAIN_DEFAULT,
            DisplayCalibration.GAIN_DEFAULT,
            DisplayCalibration.GAIN_DEFAULT,
    };
    @GuardedBy("mLock")
    private int mHue = DisplayCalibration.HUE_DEFAULT;
    @GuardedBy("mLock")
    private int mSaturation = DisplayCalibration.SATURATION_DEFAULT;
    @GuardedBy("mLock")
    private boolean mBypassed;

    DisplayCalibrationTintController() {
        synchronized (mLock) {
            Matrix.setIdentityM(mMatrix, 0);
        }
    }

    @Override
    public void setUp(Context context, boolean needsLinear) {
        final Resources res = context.getResources();
        final int[] nativeModes = res.getIntArray(R.array.config_displayCalibrationNativeColorModes);
        final ColorSpace.Rgb nativeSpace = getColorSpaceFromResources(res);
        synchronized (mLock) {
            mNeedsLinear = needsLinear;
            mNativeColorModes = nativeModes != null ? nativeModes : new int[0];
            mNativeColorSpace = nativeSpace;
            updateColorSpaceLocked();
            computeMatrixLocked();
        }
    }

    /**
     * Sets the color mode the display is about to use, which decides the color space the
     * calibration is computed in. Call {@link #setUp} afterwards to recompute.
     */
    void setColorMode(int colorMode) {
        synchronized (mLock) {
            mColorMode = colorMode;
            updateColorSpaceLocked();
        }
    }

    /** Sets the user's calibration, already read from settings. Values are clamped. */
    void setCalibration(int cct, int tint, boolean adjustmentsEnabled, int red, int green,
            int blue, int hue, int saturation) {
        synchronized (mLock) {
            mCct = DisplayCalibration.clampCct(cct);
            mTint = DisplayCalibration.clampTint(tint);
            mAdjustmentsEnabled = adjustmentsEnabled;
            mGains[0] = DisplayCalibration.clampGain(red);
            mGains[1] = DisplayCalibration.clampGain(green);
            mGains[2] = DisplayCalibration.clampGain(blue);
            mHue = DisplayCalibration.clampHue(hue);
            mSaturation = DisplayCalibration.clampSaturation(saturation);
            computeMatrixLocked();
        }
    }

    /** Temporarily shows the display without the calibration, for comparison. */
    void setBypassed(boolean bypassed) {
        synchronized (mLock) {
            mBypassed = bypassed;
        }
    }

    boolean isBypassed() {
        synchronized (mLock) {
            return mBypassed;
        }
    }

    /** Not used: the calibration is set as a whole with {@link #setCalibration}. */
    @Override
    public void setMatrix(int value) {
    }

    /**
     * Returns the matrix to apply, or {@code null} when the calibration is neutral or bypassed,
     * so that the level is removed and adds no work to composition.
     */
    @Override
    public float[] getMatrix() {
        synchronized (mLock) {
            if (mBypassed || mIsIdentity) {
                return null;
            }
            return Arrays.copyOf(mMatrix, mMatrix.length);
        }
    }

    @Override
    public int getLevel() {
        return LEVEL_COLOR_MATRIX_DISPLAY_CALIBRATION;
    }

    @Override
    public boolean isAvailable(Context context) {
        return true;
    }

    @Override
    public void dump(PrintWriter pw) {
        synchronized (mLock) {
            pw.println("    mColorMode = " + mColorMode);
            pw.println("    mColorSpace = " + mColorSpace.getName());
            pw.println("    mNeedsLinear = " + mNeedsLinear);
            pw.println("    mNativeColorModes = " + Arrays.toString(mNativeColorModes));
            pw.println("    mCct = " + mCct);
            pw.println("    mTint = " + mTint);
            pw.println("    mAdjustmentsEnabled = " + mAdjustmentsEnabled);
            pw.println("    mGains = " + Arrays.toString(mGains));
            pw.println("    mHue = " + mHue);
            pw.println("    mSaturation = " + mSaturation);
            pw.println("    mBypassed = " + mBypassed);
            pw.println("    mMatrix = " + (mIsIdentity ? "identity" : matrixToString(mMatrix, 4)));
        }
    }

    @GuardedBy("mLock")
    private void updateColorSpaceLocked() {
        boolean isNative = false;
        for (int mode : mNativeColorModes) {
            if (mode == mColorMode) {
                isNative = true;
                break;
            }
        }
        mColorSpace = isNative && mNativeColorSpace != null ? mNativeColorSpace : getSrgb();
    }

    @GuardedBy("mLock")
    private void computeMatrixLocked() {
        final float[] whiteBalance =
                DisplayCalibration.whiteBalanceGains(mCct, mTint, mColorSpace);
        final float[] gains = new float[3];
        for (int i = 0; i < 3; i++) {
            final float channel = mAdjustmentsEnabled ? mGains[i] / 100f : 1f;
            gains[i] = encode(whiteBalance[i] * channel);
        }

        // Row-major 3x3: corrections first, then the white point.
        float[] m = diagonal(gains);
        if (mAdjustmentsEnabled) {
            final float[] weights = DisplayCalibration.luminanceWeights(mColorSpace);
            m = multiply(m, multiply(saturation(weights, mSaturation / 100f),
                    hueRotation(weights, (float) Math.toRadians(mHue))));
        }

        boolean identity = true;
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                final float value = m[row * 3 + col];
                if (Float.isNaN(value) || Float.isInfinite(value)) {
                    Slog.e(ColorDisplayService.TAG, "Invalid display calibration matrix");
                    Matrix.setIdentityM(mMatrix, 0);
                    mIsIdentity = true;
                    return;
                }
                if (Math.abs(value - (row == col ? 1f : 0f)) > IDENTITY_TOLERANCE) {
                    identity = false;
                }
            }
        }

        Matrix.setIdentityM(mMatrix, 0);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                // The display transform is column-major and multiplies column vectors.
                mMatrix[col * 4 + row] = m[row * 3 + col];
            }
        }
        mIsIdentity = identity;
    }

    /** Converts a linear gain to a gain on encoded values when the matrix is not linear. */
    @GuardedBy("mLock")
    private float encode(float linearGain) {
        return mNeedsLinear ? linearGain : (float) Math.pow(linearGain, 1.0 / ENCODING_GAMMA);
    }

    private static float[] diagonal(float[] d) {
        return new float[] {
                d[0], 0f, 0f,
                0f, d[1], 0f,
                0f, 0f, d[2],
        };
    }

    /** Scales chroma around the grey of equal luminance. */
    @VisibleForTesting
    static float[] saturation(float[] w, float s) {
        final float[] m = new float[9];
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                m[row * 3 + col] = (1f - s) * w[col] + (row == col ? s : 0f);
            }
        }
        return m;
    }

    /**
     * Rotates hue in the luma / color difference plane built on the luminance weights, which
     * keeps the luminance of every color and leaves greys untouched.
     */
    @VisibleForTesting
    static float[] hueRotation(float[] w, float radians) {
        final float kb = 2f * (1f - w[2]);
        final float kr = 2f * (1f - w[0]);
        // RGB -> Y, Cb, Cr
        final float[] toYcc = {
                w[0], w[1], w[2],
                -w[0] / kb, -w[1] / kb, (1f - w[2]) / kb,
                (1f - w[0]) / kr, -w[1] / kr, -w[2] / kr,
        };
        final float cos = (float) Math.cos(radians);
        final float sin = (float) Math.sin(radians);
        final float[] rotate = {
                1f, 0f, 0f,
                0f, cos, -sin,
                0f, sin, cos,
        };
        return multiply(invert(toYcc), multiply(rotate, toYcc));
    }

    private static float[] multiply(float[] a, float[] b) {
        final float[] r = new float[9];
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                float sum = 0f;
                for (int k = 0; k < 3; k++) {
                    sum += a[row * 3 + k] * b[k * 3 + col];
                }
                r[row * 3 + col] = sum;
            }
        }
        return r;
    }

    private static float[] invert(float[] m) {
        final float a = m[0], b = m[1], c = m[2];
        final float d = m[3], e = m[4], f = m[5];
        final float g = m[6], h = m[7], i = m[8];
        final float ca = e * i - f * h;
        final float cb = -(d * i - f * g);
        final float cc = d * h - e * g;
        final float det = a * ca + b * cb + c * cc;
        return new float[] {
                ca / det, -(b * i - c * h) / det, (b * f - c * e) / det,
                cb / det, (a * i - c * g) / det, -(a * f - c * d) / det,
                cc / det, -(a * h - b * g) / det, (a * e - b * d) / det,
        };
    }

    private static ColorSpace.Rgb getSrgb() {
        return (ColorSpace.Rgb) ColorSpace.get(ColorSpace.Named.SRGB);
    }

    /**
     * Reads the panel's native primaries, the same ones display white balance uses, or returns
     * {@code null} if they are malformed.
     */
    private static ColorSpace.Rgb getColorSpaceFromResources(@NonNull Resources res) {
        final String[] values =
                res.getStringArray(R.array.config_displayWhiteBalanceDisplayPrimaries);
        if (values == null || values.length != NUM_DISPLAY_PRIMARIES_VALS) {
            Slog.e(ColorDisplayService.TAG, "Malformed display primaries for calibration");
            return null;
        }
        try {
            final float[] rgb = new float[NUM_DISPLAY_PRIMARIES_VALS - NUM_VALUES_PER_PRIMARY];
            final float[] white = new float[NUM_VALUES_PER_PRIMARY];
            for (int i = 0; i < rgb.length; i++) {
                rgb[i] = Float.parseFloat(values[i]);
            }
            for (int i = 0; i < white.length; i++) {
                white[i] = Float.parseFloat(values[rgb.length + i]);
            }
            return new ColorSpace.Rgb("Display native primaries", rgb, white, ENCODING_GAMMA);
        } catch (IllegalArgumentException e) {
            Slog.e(ColorDisplayService.TAG, "Malformed display primaries for calibration", e);
            return null;
        }
    }
}
