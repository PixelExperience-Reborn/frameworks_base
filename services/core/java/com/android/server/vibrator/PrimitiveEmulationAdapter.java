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

import android.os.VibrationEffect;
import android.os.VibratorInfo;
import android.os.vibrator.PrebakedSegment;
import android.os.vibrator.PrimitiveSegment;
import android.os.vibrator.StepSegment;
import android.os.vibrator.VibrationEffectSegment;

import com.android.internal.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.List;

/**
 * Replaces the primitives of a vibration with the predefined effects that play them on a vibrator
 * whose HAL cannot compose primitives (see {@link PrimitiveEmulation}).
 *
 * <p>On a device that emulates primitives, the user settings leave the scale of each primitive as
 * the app set it (see {@link VibrationScaler}): it becomes the strength of the effect relative to
 * the vibration ({@link PrebakedSegment#getRelativeScale()}), and the strength the user set for
 * the usage of the vibration sets the amplitude of the effect when it plays
 * ({@link PerformPrebakedVibratorStep}). The scale also picks the strength of the effect, which
 * the HAL plays at its own tuned levels where it has no amplitude control.
 *
 * <p>The timing of the composition is kept: the delay before a primitive becomes a pause, and a
 * primitive that is not played becomes a pause as long as its effect. Two exceptions keep the
 * short tuned effects from turning into a buzz or into a stronger effect than intended:
 * <ul>
 *     <li>A primitive that starts right after the same effect (no delay) adds to it instead of
 *     playing it again; it may make it stronger. A run of soft ticks played as one texture plays
 *     one tick.
 *     <li>A primitive far softer than the strongest one of the vibration is not played: an accent
 *     of 0.1 under a tick of 0.6 would otherwise play a whole effect of its own.
 * </ul>
 */
final class PrimitiveEmulationAdapter implements VibrationSegmentsAdapter {
    /** Lowest scale that plays the effect at medium strength, and at strong strength. */
    @VisibleForTesting
    static final float MEDIUM_STRENGTH_SCALE = 0.4f;
    @VisibleForTesting
    static final float STRONG_STRENGTH_SCALE = 0.75f;
    /** Primitives under this share of the strongest primitive of the vibration are not played. */
    @VisibleForTesting
    static final float RELATIVE_SCALE_FLOOR = 0.35f;

    private final PrimitiveEmulation mEmulation;
    private final PrimitiveDelayAdapter mDelayAdapter = new PrimitiveDelayAdapter();

    PrimitiveEmulationAdapter(PrimitiveEmulation emulation) {
        mEmulation = emulation;
    }

    @Override
    public int adaptToVibrator(VibratorInfo info, List<VibrationEffectSegment> segments,
            int repeatIndex) {
        if (!mEmulation.appliesTo(info) || !hasPrimitives(segments)) {
            return repeatIndex;
        }
        // Delays relative to the start of the previous primitive become pauses, measured with the
        // durations of the effects that play the primitives.
        repeatIndex = mDelayAdapter.adaptToVibrator(
                mEmulation.getShownInfo(info), segments, repeatIndex);

        float maxScale = 0;
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i) instanceof PrimitiveSegment primitive) {
                maxScale = Math.max(maxScale, primitive.getScale());
            }
        }
        float scaleFloor = maxScale * RELATIVE_SCALE_FLOOR;

        List<VibrationEffectSegment> adapted = new ArrayList<>(segments.size() + 4);
        int adaptedRepeatIndex = -1;
        // The last effect added, which a primitive right after it adds to; -1 when there is none.
        int lastEffectIndex = -1;
        for (int i = 0; i < segments.size(); i++) {
            if (i == repeatIndex) {
                adaptedRepeatIndex = adapted.size();
                lastEffectIndex = -1;
            }
            VibrationEffectSegment segment = segments.get(i);
            if (!(segment instanceof PrimitiveSegment primitive)) {
                adapted.add(segment);
                lastEffectIndex = -1;
                continue;
            }
            int primitiveId = primitive.getPrimitiveId();
            PrimitiveEmulation.Entry entry = mEmulation.getEntry(info, primitiveId);
            if (entry == null && primitiveId != VibrationEffect.Composition.PRIMITIVE_NOOP) {
                // Not emulated: left for the validator, which rejects the vibration as before.
                adapted.add(segment);
                lastEffectIndex = -1;
                continue;
            }
            int pause = primitive.getDelay();
            float scale = primitive.getScale();
            if (entry == null || scale <= 0 || scale < scaleFloor) {
                addPause(adapted, pause + (entry == null ? 0 : entry.durationMillis()));
                lastEffectIndex = -1;
                continue;
            }
            int strength = scaleToEffectStrength(scale);
            if (pause == 0 && lastEffectIndex >= 0
                    && adapted.get(lastEffectIndex) instanceof PrebakedSegment last
                    && last.getEffectId() == entry.effectId()) {
                if (strength > last.getEffectStrength() || scale > last.getRelativeScale()) {
                    adapted.set(lastEffectIndex, last
                            .applyEffectStrength(Math.max(strength, last.getEffectStrength()))
                            .applyRelativeScale(Math.max(scale, last.getRelativeScale())));
                }
                continue;
            }
            addPause(adapted, pause);
            // The scale of the primitive is kept as the strength of the effect relative to the
            // vibration, which sets its amplitude where the vibrator service has amplitude
            // control (see VibratorExtension).
            adapted.add(new PrebakedSegment(entry.effectId(), /* shouldFallback= */ false,
                    strength).applyRelativeScale(scale));
            lastEffectIndex = adapted.size() - 1;
        }

        segments.clear();
        segments.addAll(adapted);
        // A repeating part left with nothing to play does not repeat.
        return adaptedRepeatIndex < adapted.size() ? adaptedRepeatIndex : -1;
    }

    @VisibleForTesting
    static int scaleToEffectStrength(float scale) {
        if (scale >= STRONG_STRENGTH_SCALE) {
            return VibrationEffect.EFFECT_STRENGTH_STRONG;
        }
        return scale >= MEDIUM_STRENGTH_SCALE
                ? VibrationEffect.EFFECT_STRENGTH_MEDIUM
                : VibrationEffect.EFFECT_STRENGTH_LIGHT;
    }

    private static void addPause(List<VibrationEffectSegment> segments, int durationMillis) {
        if (durationMillis > 0) {
            segments.add(new StepSegment(/* amplitude= */ 0, durationMillis));
        }
    }

    private static boolean hasPrimitives(List<VibrationEffectSegment> segments) {
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i) instanceof PrimitiveSegment) {
                return true;
            }
        }
        return false;
    }
}
