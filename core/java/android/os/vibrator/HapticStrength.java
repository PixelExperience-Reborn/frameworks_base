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

package android.os.vibrator;

import android.annotation.NonNull;
import android.os.Vibrator;

/**
 * The strength the user set for the vibrations of a kind, in percent of the strongest vibration
 * the device plays, in steps of {@link #STEP} from {@link #MIN} to {@link #MAX}.
 *
 * <p>It refines the intensity of the same kind ({@link Vibrator#VIBRATION_INTENSITY_LOW} to
 * {@link Vibrator#VIBRATION_INTENSITY_HIGH}), which stays the setting the rest of the system reads:
 * each percent belongs to one intensity, and the percent is kept in a setting of its own, named
 * after the intensity setting by {@link #settingKey(String)}. A percent that does not belong to
 * the current intensity, because something else changed the intensity, gives way to the percent
 * of that intensity ({@link #resolve(int, int)}).
 *
 * @hide
 */
public final class HapticStrength {
    /** The weakest strength that can be set. */
    public static final int MIN = 40;
    /** The strongest strength, the full strength of the vibrator. */
    public static final int MAX = 100;
    /** The steps between two strengths. */
    public static final int STEP = 5;

    /** The strengths of the intensities: what the device played for them before percents. */
    public static final int LOW = 40;
    public static final int MEDIUM = 70;
    public static final int HIGH = 100;

    private static final String KEY_SUFFIX = "_percent";

    private HapticStrength() {}

    /** The setting that holds the strength refining the intensity setting {@code intensityKey}. */
    @NonNull
    public static String settingKey(@NonNull String intensityKey) {
        return intensityKey + KEY_SUFFIX;
    }

    /** The strength of an intensity, or 0 for {@link Vibrator#VIBRATION_INTENSITY_OFF}. */
    public static int percentOf(int intensity) {
        return switch (intensity) {
            case Vibrator.VIBRATION_INTENSITY_LOW -> LOW;
            case Vibrator.VIBRATION_INTENSITY_MEDIUM -> MEDIUM;
            case Vibrator.VIBRATION_INTENSITY_HIGH -> HIGH;
            default -> 0;
        };
    }

    /** The intensity a strength belongs to; 0 or less is off. */
    public static int intensityOf(int percent) {
        if (percent <= 0) {
            return Vibrator.VIBRATION_INTENSITY_OFF;
        }
        if (percent < (LOW + MEDIUM) / 2) {
            return Vibrator.VIBRATION_INTENSITY_LOW;
        }
        return percent < (MEDIUM + HIGH) / 2
                ? Vibrator.VIBRATION_INTENSITY_MEDIUM
                : Vibrator.VIBRATION_INTENSITY_HIGH;
    }

    /** Whether {@code percent} is a strength that can be set. */
    public static boolean isValid(int percent) {
        return percent >= MIN && percent <= MAX && (percent - MIN) % STEP == 0;
    }

    /**
     * The strength vibrations play with: the stored strength when it belongs to the intensity,
     * else the strength of the intensity, and 0 when the intensity is off.
     */
    public static int resolve(int storedPercent, int intensity) {
        if (intensity == Vibrator.VIBRATION_INTENSITY_OFF) {
            return 0;
        }
        if (isValid(storedPercent) && intensityOf(storedPercent) == intensity) {
            return storedPercent;
        }
        return percentOf(intensity);
    }

    /** The number of strengths that can be set: the positions of a slider after "off". */
    public static int steps() {
        return (MAX - MIN) / STEP + 1;
    }

    /** The strength at a slider position, from 1 to {@link #steps()}; 0 is off. */
    public static int percentAt(int position) {
        if (position <= 0) {
            return 0;
        }
        return Math.min(MAX, MIN + (position - 1) * STEP);
    }

    /** The slider position of a strength; 0 is off. */
    public static int positionOf(int percent) {
        if (percent <= 0) {
            return 0;
        }
        int clamped = Math.max(MIN, Math.min(MAX, percent));
        return (clamped - MIN + STEP / 2) / STEP + 1;
    }
}
