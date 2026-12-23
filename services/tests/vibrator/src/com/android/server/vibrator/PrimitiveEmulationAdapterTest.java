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

import static android.os.VibrationEffect.Composition.DELAY_TYPE_PAUSE;
import static android.os.VibrationEffect.Composition.DELAY_TYPE_RELATIVE_START_OFFSET;
import static android.os.VibrationEffect.Composition.PRIMITIVE_CLICK;
import static android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK;
import static android.os.VibrationEffect.Composition.PRIMITIVE_NOOP;
import static android.os.VibrationEffect.Composition.PRIMITIVE_QUICK_RISE;
import static android.os.VibrationEffect.Composition.PRIMITIVE_SPIN;
import static android.os.VibrationEffect.Composition.PRIMITIVE_THUD;
import static android.os.VibrationEffect.Composition.PRIMITIVE_TICK;
import static android.os.VibrationEffect.EFFECT_CLICK;
import static android.os.VibrationEffect.EFFECT_HEAVY_CLICK;
import static android.os.VibrationEffect.EFFECT_POP;
import static android.os.VibrationEffect.EFFECT_STRENGTH_LIGHT;
import static android.os.VibrationEffect.EFFECT_STRENGTH_MEDIUM;
import static android.os.VibrationEffect.EFFECT_STRENGTH_STRONG;
import static android.os.VibrationEffect.EFFECT_THUD;
import static android.os.VibrationEffect.EFFECT_TICK;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.hardware.vibrator.IVibrator;
import android.os.VibratorInfo;
import android.os.vibrator.PrebakedSegment;
import android.os.vibrator.PrimitiveSegment;
import android.os.vibrator.StepSegment;
import android.os.vibrator.VibrationEffectSegment;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class PrimitiveEmulationAdapterTest {
    private static final PrimitiveEmulation EMULATION = PrimitiveEmulation.parse(new String[] {
            "click:click:15",
            "tick:tick:12",
            "low_tick:tick:12",
            "thud:thud:10",
            "quick_rise:heavy_click:10",
            "spin:pop:28",
    });

    /** A vibrator with predefined effects and no composition, without POP. */
    private static final VibratorInfo PREBAKED_INFO = new VibratorInfo.Builder(1)
            .setCapabilities(IVibrator.CAP_AMPLITUDE_CONTROL | IVibrator.CAP_PERFORM_CALLBACK)
            .setSupportedEffects(EFFECT_CLICK, EFFECT_TICK, EFFECT_THUD, EFFECT_HEAVY_CLICK)
            .build();

    private static final VibratorInfo COMPOSE_INFO = new VibratorInfo.Builder(1)
            .setCapabilities(IVibrator.CAP_COMPOSE_EFFECTS)
            .setSupportedEffects(EFFECT_CLICK, EFFECT_TICK)
            .setSupportedPrimitive(PRIMITIVE_CLICK, 20)
            .build();

    private final PrimitiveEmulationAdapter mAdapter = new PrimitiveEmulationAdapter(EMULATION);

    @Test
    public void parse_ignoresInvalidItems() {
        PrimitiveEmulation emulation = PrimitiveEmulation.parse(new String[] {
                "click:click", "unknown:click:10", "tick:unknown:10", "thud:thud:0", "spin:4:28"});
        VibratorInfo info = new VibratorInfo.Builder(1).setSupportedEffects(4).build();

        assertTrue(emulation.appliesTo(info));
        VibratorInfo shown = emulation.getShownInfo(info);
        assertTrue(shown.isPrimitiveSupported(PRIMITIVE_SPIN));
        assertFalse(shown.isPrimitiveSupported(PRIMITIVE_CLICK));
        assertFalse(shown.isPrimitiveSupported(PRIMITIVE_TICK));
        assertFalse(shown.isPrimitiveSupported(PRIMITIVE_THUD));
        assertSame(PrimitiveEmulation.NONE, PrimitiveEmulation.parse(new String[0]));
        assertSame(PrimitiveEmulation.NONE, PrimitiveEmulation.parse(null));
    }

    @Test
    public void shownInfo_addsSupportedEmulatedPrimitives() {
        VibratorInfo shown = EMULATION.getShownInfo(PREBAKED_INFO);

        assertTrue(shown.hasCapability(IVibrator.CAP_COMPOSE_EFFECTS));
        assertTrue(shown.hasCapability(IVibrator.CAP_AMPLITUDE_CONTROL));
        assertEquals(15, shown.getPrimitiveDuration(PRIMITIVE_CLICK));
        assertEquals(12, shown.getPrimitiveDuration(PRIMITIVE_TICK));
        assertEquals(12, shown.getPrimitiveDuration(PRIMITIVE_LOW_TICK));
        assertEquals(10, shown.getPrimitiveDuration(PRIMITIVE_QUICK_RISE));
        assertTrue(shown.isPrimitiveSupported(PRIMITIVE_NOOP));
        // POP is not supported by the vibrator, so SPIN is not emulated.
        assertFalse(shown.isPrimitiveSupported(PRIMITIVE_SPIN));
        assertEquals(PREBAKED_INFO.isEffectSupported(EFFECT_THUD),
                shown.isEffectSupported(EFFECT_THUD));
        assertEquals(PREBAKED_INFO.isEffectSupported(EFFECT_POP),
                shown.isEffectSupported(EFFECT_POP));
        assertSame(shown, EMULATION.getShownInfo(PREBAKED_INFO));
    }

    @Test
    public void shownInfo_vibratorWithComposition_unchanged() {
        assertFalse(EMULATION.appliesTo(COMPOSE_INFO));
        assertSame(COMPOSE_INFO, EMULATION.getShownInfo(COMPOSE_INFO));
        assertSame(PREBAKED_INFO, PrimitiveEmulation.NONE.getShownInfo(PREBAKED_INFO));
    }

    @Test
    public void adapt_vibratorWithComposition_keepsSegments() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0)));
        List<VibrationEffectSegment> original = new ArrayList<>(segments);

        assertEquals(-1, mAdapter.adaptToVibrator(COMPOSE_INFO, segments, -1));
        assertEquals(original, segments);
    }

    @Test
    public void adapt_replacesPrimitivesWithEffectsAndPauses() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0),
                new PrimitiveSegment(PRIMITIVE_CLICK, 0.5f, 52, DELAY_TYPE_PAUSE),
                new StepSegment(1f, 20),
                new PrimitiveSegment(PRIMITIVE_TICK, 0.36f, 0)));

        assertEquals(-1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, -1));

        assertEquals(Arrays.asList(
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_STRONG),
                new StepSegment(0, 52),
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_MEDIUM),
                new StepSegment(1f, 20),
                new PrebakedSegment(EFFECT_TICK, false, EFFECT_STRENGTH_LIGHT)), segments);
    }

    @Test
    public void adapt_relativeDelays_useEmulatedDurations() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0, DELAY_TYPE_RELATIVE_START_OFFSET),
                new PrimitiveSegment(PRIMITIVE_TICK, 1f, 40, DELAY_TYPE_RELATIVE_START_OFFSET)));

        assertEquals(-1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, -1));

        assertEquals(Arrays.asList(
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_STRONG),
                new StepSegment(0, 25),
                new PrebakedSegment(EFFECT_TICK, false, EFFECT_STRENGTH_STRONG)), segments);
    }

    @Test
    public void adapt_textureOfSameEffect_playsOneEffect() {
        List<VibrationEffectSegment> segments = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            segments.add(new PrimitiveSegment(PRIMITIVE_LOW_TICK, 0.3f, 0));
        }
        segments.add(new PrimitiveSegment(PRIMITIVE_TICK, 0.5f, 0));

        assertEquals(-1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, -1));

        // The tick right after the low ticks plays the same effect: it makes it stronger.
        assertEquals(Arrays.asList(
                new PrebakedSegment(EFFECT_TICK, false, EFFECT_STRENGTH_MEDIUM)), segments);
    }

    @Test
    public void adapt_softPrimitivesUnderStrongOne_becomePauses() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_QUICK_RISE, 0.25f, 0),
                new PrimitiveSegment(PRIMITIVE_TICK, 1f, 50),
                new PrimitiveSegment(PRIMITIVE_THUD, 0f, 0)));

        assertEquals(-1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, -1));

        assertEquals(Arrays.asList(
                new StepSegment(0, 10),
                new StepSegment(0, 50),
                new PrebakedSegment(EFFECT_TICK, false, EFFECT_STRENGTH_STRONG),
                new StepSegment(0, 10)), segments);
    }

    @Test
    public void adapt_primitiveNotEmulated_keptForValidator() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_SPIN, 1f, 0),
                new PrimitiveSegment(PRIMITIVE_NOOP, 1f, 30),
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0)));

        assertEquals(-1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, -1));

        assertEquals(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_SPIN, 1f, 0),
                new StepSegment(0, 30),
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_STRONG)), segments);
    }

    @Test
    public void adapt_repeatingComposition_movesRepeatIndex() {
        List<VibrationEffectSegment> segments = new ArrayList<>(Arrays.asList(
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0),
                new PrimitiveSegment(PRIMITIVE_CLICK, 1f, 0),
                new PrimitiveSegment(PRIMITIVE_TICK, 0.6f, 100),
                new PrimitiveSegment(PRIMITIVE_TICK, 0.6f, 0)));

        assertEquals(1, mAdapter.adaptToVibrator(PREBAKED_INFO, segments, 1));

        // The repeating part starts its own effect, and the two clicks are not merged across it.
        assertEquals(Arrays.asList(
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_STRONG),
                new PrebakedSegment(EFFECT_CLICK, false, EFFECT_STRENGTH_STRONG),
                new StepSegment(0, 100),
                new PrebakedSegment(EFFECT_TICK, false, EFFECT_STRENGTH_MEDIUM)), segments);
    }

    @Test
    public void scaleToEffectStrength_thresholds() {
        assertEquals(EFFECT_STRENGTH_LIGHT, PrimitiveEmulationAdapter.scaleToEffectStrength(0.1f));
        assertEquals(EFFECT_STRENGTH_LIGHT, PrimitiveEmulationAdapter.scaleToEffectStrength(0.39f));
        assertEquals(EFFECT_STRENGTH_MEDIUM, PrimitiveEmulationAdapter.scaleToEffectStrength(0.4f));
        assertEquals(EFFECT_STRENGTH_MEDIUM, PrimitiveEmulationAdapter.scaleToEffectStrength(0.7f));
        assertEquals(EFFECT_STRENGTH_STRONG, PrimitiveEmulationAdapter.scaleToEffectStrength(0.75f));
        assertEquals(EFFECT_STRENGTH_STRONG, PrimitiveEmulationAdapter.scaleToEffectStrength(1f));
    }
}
