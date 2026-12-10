/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package android.hardware.display;

import android.annotation.NonNull;
import android.annotation.Size;
import android.graphics.ColorSpace;

/**
 * Shared definition of the user display calibration applied by the color display service.
 *
 * <p>The white point is picked on the CIE daylight locus by its correlated color temperature
 * and moved off the locus by a tint: positive tint goes towards magenta, negative towards green,
 * along the normal of the locus in the CIE 1960 UCS. The calibration only ever scales the
 * channels down, so the brightest channel keeps full drive and nothing is clipped.
 *
 * <p>Per-channel gains, hue and saturation are corrections on top of the white point. They are
 * computed with the luminance weights of the color space the display composes in, so neutral
 * greys keep their luminance.
 *
 * @hide
 */
public final class DisplayCalibration {

    /** Warmest selectable white point, in Kelvin. */
    public static final int CCT_MIN = 5000;
    /** Coolest selectable white point, in Kelvin. */
    public static final int CCT_MAX = 9000;
    /** White point the display is calibrated to (D65). */
    public static final int CCT_DEFAULT = 6500;
    /** Granularity of the stored white point, in Kelvin. */
    public static final int CCT_STEP = 50;

    /** Strongest green tint. */
    public static final int TINT_MIN = -50;
    /** Strongest magenta tint. */
    public static final int TINT_MAX = 50;
    public static final int TINT_DEFAULT = 0;

    /** Lowest channel gain, in percent. */
    public static final int GAIN_MIN = 50;
    public static final int GAIN_MAX = 100;
    public static final int GAIN_DEFAULT = 100;

    /** Hue rotation limits, in degrees. Positive turns red towards yellow. */
    public static final int HUE_MIN = -30;
    public static final int HUE_MAX = 30;
    public static final int HUE_DEFAULT = 0;

    /** Saturation limits, in percent of the mode's own saturation. */
    public static final int SATURATION_MIN = 50;
    public static final int SATURATION_MAX = 150;
    public static final int SATURATION_DEFAULT = 100;

    /** Distance from the daylight locus in the CIE 1960 UCS per tint step. */
    private static final double DUV_PER_TINT = 0.0002;

    private DisplayCalibration() {
    }

    /** Clamps a white point to the selectable range and snaps it to {@link #CCT_STEP}. */
    public static int clampCct(int cct) {
        final int clamped = Math.max(CCT_MIN, Math.min(CCT_MAX, cct));
        return Math.round(clamped / (float) CCT_STEP) * CCT_STEP;
    }

    public static int clampTint(int tint) {
        return Math.max(TINT_MIN, Math.min(TINT_MAX, tint));
    }

    public static int clampGain(int gain) {
        return Math.max(GAIN_MIN, Math.min(GAIN_MAX, gain));
    }

    public static int clampHue(int hue) {
        return Math.max(HUE_MIN, Math.min(HUE_MAX, hue));
    }

    public static int clampSaturation(int saturation) {
        return Math.max(SATURATION_MIN, Math.min(SATURATION_MAX, saturation));
    }

    /** Converts a white point to mired, the perceptually even scale used by pickers. */
    public static float cctToMired(int cct) {
        return 1_000_000f / cct;
    }

    /** Converts mired back to a white point in the selectable range. */
    public static int miredToCct(float mired) {
        return clampCct(Math.round(1_000_000f / mired));
    }

    /**
     * Returns the CIE 1931 xy chromaticity of the white point for the given temperature and
     * tint, after clamping both to their ranges.
     */
    public static @NonNull @Size(2) float[] whitePointXy(int cct, int tint) {
        final double[] uv = whitePointUv(clampCct(cct), clampTint(tint));
        final double d = 2.0 * uv[0] - 8.0 * uv[1] + 4.0;
        return new float[] {(float) (3.0 * uv[0] / d), (float) (2.0 * uv[1] / d)};
    }

    /**
     * Returns the linear red, green and blue gains that move the display white from the
     * calibrated {@link #CCT_DEFAULT} to the given white point, for a display composing in
     * {@code space}. The largest gain is 1, and the default white point gives exactly 1, 1, 1.
     */
    public static @NonNull @Size(3) float[] whiteBalanceGains(int cct, int tint,
            @NonNull ColorSpace.Rgb space) {
        cct = clampCct(cct);
        tint = clampTint(tint);
        if (cct == CCT_DEFAULT && tint == TINT_DEFAULT) {
            return new float[] {1f, 1f, 1f};
        }
        final float[] xyzToRgb = space.getInverseTransform();
        final double[] target = mul3x3(xyzToRgb, uvToXyz(whitePointUv(cct, tint)));
        final double[] reference = mul3x3(xyzToRgb,
                uvToXyz(whitePointUv(CCT_DEFAULT, TINT_DEFAULT)));
        final double[] gains = new double[3];
        double max = 0;
        for (int i = 0; i < 3; i++) {
            gains[i] = target[i] / reference[i];
            max = Math.max(max, gains[i]);
        }
        final float[] result = new float[3];
        for (int i = 0; i < 3; i++) {
            result[i] = (float) Math.max(0, gains[i] / max);
        }
        return result;
    }

    /**
     * Returns the relative luminance weights of red, green and blue in {@code space}: the Y row
     * of its RGB to XYZ transform.
     */
    public static @NonNull @Size(3) float[] luminanceWeights(@NonNull ColorSpace.Rgb space) {
        final float[] t = space.getTransform();
        final float sum = t[1] + t[4] + t[7];
        return new float[] {t[1] / sum, t[4] / sum, t[7] / sum};
    }

    private static double[] whitePointUv(int cct, int tint) {
        final double[] uv = daylightUv(cct);
        if (tint == 0) {
            return uv;
        }
        // The normal of the locus, oriented towards magenta (below the locus in the UCS).
        final double[] ahead = daylightUv(cct * 1.01);
        final double tu = ahead[0] - uv[0];
        final double tv = ahead[1] - uv[1];
        final double length = Math.hypot(tu, tv);
        final double nu = -tv / length;
        final double nv = tu / length;
        final double duv = tint * DUV_PER_TINT;
        return new double[] {uv[0] + duv * nu, uv[1] + duv * nv};
    }

    /** CIE daylight locus, valid from 4000 K to 25000 K, in the CIE 1960 UCS. */
    private static double[] daylightUv(double cct) {
        final double t = cct;
        final double x;
        if (t <= 7000) {
            x = -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + 0.09911e3 / t + 0.244063;
        } else {
            x = -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + 0.24748e3 / t + 0.237040;
        }
        final double y = -3.0 * x * x + 2.870 * x - 0.275;
        final double d = -2.0 * x + 12.0 * y + 3.0;
        return new double[] {4.0 * x / d, 6.0 * y / d};
    }

    private static double[] uvToXyz(double[] uv) {
        final double d = 2.0 * uv[0] - 8.0 * uv[1] + 4.0;
        final double x = 3.0 * uv[0] / d;
        final double y = 2.0 * uv[1] / d;
        return new double[] {x / y, 1.0, (1.0 - x - y) / y};
    }

    /** Multiplies a column-major 3x3 matrix with a vector. */
    private static double[] mul3x3(float[] m, double[] v) {
        return new double[] {
                m[0] * v[0] + m[3] * v[1] + m[6] * v[2],
                m[1] * v[0] + m[4] * v[1] + m[7] * v[2],
                m[2] * v[0] + m[5] * v[1] + m[8] * v[2],
        };
    }
}
