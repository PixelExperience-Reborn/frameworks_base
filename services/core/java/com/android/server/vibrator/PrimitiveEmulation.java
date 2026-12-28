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

package com.android.server.vibrator;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.res.Resources;
import android.hardware.vibrator.IVibrator;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorInfo;
import android.util.IndentingPrintWriter;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseIntArray;

import com.android.internal.annotations.VisibleForTesting;

import java.util.Locale;
import java.util.Map;

/**
 * Composition primitives played with the predefined effects of a vibrator whose HAL has no
 * composition support, as config_vibratorPrimitiveEmulation lists them.
 *
 * <p>Apps, the haptic feedback of the framework and the haptics library of SystemUI check
 * {@link VibratorInfo#isPrimitiveSupported} and fall back to raw waveforms or to nothing at all
 * when the vibrator has no primitives. A vibrator HAL may still have predefined effects tuned for
 * its motor (short waveforms with their own braking). With an emulation table the vibrator is
 * shown to apps with the listed primitives, at the duration of the effect each one plays, and
 * {@link PrimitiveEmulationAdapter} replaces the primitives of a vibration with those effects.
 *
 * <p>Each item of the table is {@code <primitive>:<effect>:<duration ms>}: the primitive by its
 * name in {@link VibrationEffect.Composition} without the prefix ({@code click}, {@code low_tick}),
 * the effect by its name in {@link VibrationEffect} without the prefix ({@code tick},
 * {@code heavy_click}) or by its id, and the duration of that effect on the device. The table has
 * no effect on a vibrator that composes primitives itself, and an item has none on a vibrator that
 * does not support its effect.
 */
final class PrimitiveEmulation {
    private static final String TAG = "PrimitiveEmulation";

    private static final Map<String, Integer> PRIMITIVES = Map.of(
            "click", VibrationEffect.Composition.PRIMITIVE_CLICK,
            "thud", VibrationEffect.Composition.PRIMITIVE_THUD,
            "spin", VibrationEffect.Composition.PRIMITIVE_SPIN,
            "quick_rise", VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
            "slow_rise", VibrationEffect.Composition.PRIMITIVE_SLOW_RISE,
            "quick_fall", VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
            "tick", VibrationEffect.Composition.PRIMITIVE_TICK,
            "low_tick", VibrationEffect.Composition.PRIMITIVE_LOW_TICK);

    private static final Map<String, Integer> EFFECTS = Map.of(
            "click", VibrationEffect.EFFECT_CLICK,
            "double_click", VibrationEffect.EFFECT_DOUBLE_CLICK,
            "tick", VibrationEffect.EFFECT_TICK,
            "thud", VibrationEffect.EFFECT_THUD,
            "pop", VibrationEffect.EFFECT_POP,
            "heavy_click", VibrationEffect.EFFECT_HEAVY_CLICK,
            "texture_tick", VibrationEffect.EFFECT_TEXTURE_TICK);

    /** The predefined effect that plays a primitive, and how long it plays. */
    static final class Entry {
        private final int mEffectId;
        private final int mDurationMillis;

        Entry(int effectId, int durationMillis) {
            mEffectId = effectId;
            mDurationMillis = durationMillis;
        }

        int effectId() {
            return mEffectId;
        }

        int durationMillis() {
            return mDurationMillis;
        }
    }

    static final PrimitiveEmulation NONE = new PrimitiveEmulation(new SparseArray<>());

    private final SparseArray<Entry> mEntries;

    /** The info shown for each vibrator, with the HAL info it was made from. */
    private final SparseArray<VibratorInfo> mHalInfos = new SparseArray<>();
    private final SparseArray<VibratorInfo> mShownInfos = new SparseArray<>();

    private PrimitiveEmulation(SparseArray<Entry> entries) {
        mEntries = entries;
    }

    static PrimitiveEmulation fromResources(@Nullable Resources resources) {
        if (resources == null) {
            return NONE;
        }
        try {
            return parse(resources.getStringArray(
                    com.android.internal.R.array.config_vibratorPrimitiveEmulation));
        } catch (Resources.NotFoundException e) {
            return NONE;
        }
    }

    @VisibleForTesting
    static PrimitiveEmulation parse(@Nullable String[] items) {
        if (items == null || items.length == 0) {
            return NONE;
        }
        SparseArray<Entry> entries = new SparseArray<>();
        for (String item : items) {
            String[] parts = item.trim().toLowerCase(Locale.ROOT).split(":");
            Integer primitiveId = parts.length == 3 ? PRIMITIVES.get(parts[0].trim()) : null;
            int effectId = parts.length == 3 ? parseEffect(parts[1].trim()) : -1;
            int duration = parts.length == 3 ? parseInt(parts[2].trim()) : -1;
            if (primitiveId == null || effectId < 0 || duration <= 0) {
                Slog.w(TAG, "Ignoring invalid primitive emulation \"" + item + "\"");
                continue;
            }
            entries.put(primitiveId, new Entry(effectId, duration));
        }
        return entries.size() == 0 ? NONE : new PrimitiveEmulation(entries);
    }

    private static int parseEffect(String name) {
        Integer effectId = EFFECTS.get(name);
        return effectId != null ? effectId : parseInt(name);
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Whether the device plays composition primitives with predefined effects. Their scale is
     * then the strength of each effect relative to the strength the user set for the vibration,
     * which applies to it when it plays (see {@link PerformPrebakedVibratorStep}).
     */
    boolean isConfigured() {
        return mEntries.size() > 0;
    }

    /** Whether the primitives of vibrations for a vibrator with this HAL info are emulated. */
    boolean appliesTo(@NonNull VibratorInfo halInfo) {
        if (mEntries.size() == 0 || halInfo.hasCapability(IVibrator.CAP_COMPOSE_EFFECTS)) {
            return false;
        }
        for (int i = 0; i < mEntries.size(); i++) {
            if (isEffectSupported(halInfo, mEntries.valueAt(i).effectId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The effect that plays the primitive on a vibrator with this HAL info, or {@code null} if the
     * primitive is not emulated there.
     */
    @Nullable
    Entry getEntry(@NonNull VibratorInfo halInfo, int primitiveId) {
        Entry entry = mEntries.get(primitiveId);
        return entry != null && isEffectSupported(halInfo, entry.effectId()) ? entry : null;
    }

    /**
     * The info apps are given for a vibrator with this HAL info: with the emulated primitives where
     * they apply, else the HAL info itself.
     */
    @NonNull
    VibratorInfo getShownInfo(@NonNull VibratorInfo halInfo) {
        if (!appliesTo(halInfo)) {
            return halInfo;
        }
        synchronized (mShownInfos) {
            int id = halInfo.getId();
            if (mHalInfos.get(id) == halInfo) {
                return mShownInfos.get(id);
            }
            SparseIntArray primitives = halInfo.getSupportedPrimitives();
            primitives.put(VibrationEffect.Composition.PRIMITIVE_NOOP, 0);
            for (int i = 0; i < mEntries.size(); i++) {
                Entry entry = mEntries.valueAt(i);
                if (isEffectSupported(halInfo, entry.effectId())) {
                    primitives.put(mEntries.keyAt(i), entry.durationMillis());
                }
            }
            VibratorInfo shown = new VibratorInfo(id,
                    halInfo.getCapabilities() | IVibrator.CAP_COMPOSE_EFFECTS,
                    halInfo.getSupportedEffects(), primitives,
                    /* primitiveDelayMax= */ 0, /* compositionSizeMax= */ 0,
                    halInfo.getQFactor(), halInfo.getFrequencyProfileLegacy(),
                    halInfo.getFrequencyProfile(), halInfo.getMaxEnvelopeEffectSize(),
                    halInfo.getMinEnvelopeEffectControlPointDurationMillis(),
                    halInfo.getMaxEnvelopeEffectControlPointDurationMillis());
            mHalInfos.put(id, halInfo);
            mShownInfos.put(id, shown);
            return shown;
        }
    }

    private static boolean isEffectSupported(VibratorInfo info, int effectId) {
        return info.isEffectSupported(effectId) == Vibrator.VIBRATION_EFFECT_SUPPORT_YES;
    }

    void dump(IndentingPrintWriter pw) {
        StringBuilder sb = new StringBuilder("primitiveEmulation = {");
        for (int i = 0; i < mEntries.size(); i++) {
            Entry entry = mEntries.valueAt(i);
            sb.append(i == 0 ? "" : ", ")
                    .append(VibrationEffect.Composition.primitiveToString(mEntries.keyAt(i)))
                    .append("=").append(VibrationEffect.effectIdToString(entry.effectId()))
                    .append("/").append(entry.durationMillis()).append("ms");
        }
        pw.println(sb.append("}"));
    }
}
