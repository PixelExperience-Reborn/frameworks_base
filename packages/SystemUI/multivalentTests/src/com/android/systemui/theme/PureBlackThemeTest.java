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

package com.android.systemui.theme;

import static com.google.common.truth.Truth.assertThat;

import android.content.theming.ThemeStyle;
import android.graphics.Color;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.internal.graphics.ColorUtils;
import com.android.systemui.SysuiTestCase;
import com.android.systemui.monet.ColorScheme;

import org.junit.Test;
import org.junit.runner.RunWith;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class PureBlackThemeTest extends SysuiTestCase {

    private final ColorScheme mDark =
            new ColorScheme(0xffddc586, true /* isDark */, ThemeStyle.TONAL_SPOT, 0.0);

    @Test
    public void backgrounds_areBlack() {
        for (String name : new String[] {"background", "surface", "surface_dim",
                "surface_container_lowest", "surface_container_low", "surface_container"}) {
            assertThat(PureBlackTheme.darkColor(name, 0xff1d1910, mDark)).isEqualTo(Color.BLACK);
        }
    }

    @Test
    public void containers_stepUpFromBlack_inTheNeutralPalette() {
        final int high = PureBlackTheme.darkColor("surface_container_high", 0, mDark);
        final int highest = PureBlackTheme.darkColor("surface_container_highest", 0, mDark);
        final int bright = PureBlackTheme.darkColor("surface_bright", 0, mDark);

        assertThat(high).isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(6));
        assertThat(highest).isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(10));
        assertThat(bright).isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(12));
        assertThat(luminance(high)).isLessThan(luminance(highest));
        assertThat(luminance(highest)).isLessThan(luminance(bright));
    }

    @Test
    public void blurSurfaces_keepTranslucency() {
        // Same density as the tinted color, no tint.
        assertThat(PureBlackTheme.darkColor("surface_effect_0", 0x80312a1c, mDark))
                .isEqualTo(0x80000000);
        // Dark glass, one step above black.
        final int fill = PureBlackTheme.darkColor("surface_effect_1", 0x8a16130d, mDark);
        assertThat(Color.alpha(fill)).isEqualTo(148);
        assertThat(fill | 0xff000000)
                .isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(12));
    }

    @Test
    public void shadePanel_letsTheBlurThroughAsTheStandardDarkTheme() {
        final int layer = PureBlackTheme.shadePanelLayer();
        assertThat(layer & 0x00ffffff).isEqualTo(0);
        // The two standard layers of the shade panel over the blur are at 32% each.
        assertThat(Color.alpha(layer)).isEqualTo(Math.round(0.32f * 255));
        final int panel = ColorUtils.compositeColors(layer, layer);
        assertThat(Color.alpha(panel)).isLessThan(255);
        assertThat(panel & 0x00ffffff).isEqualTo(0);
    }

    @Test
    public void accentsAndText_areUntouched() {
        for (String name : new String[] {"primary", "on_surface", "primary_container",
                "surface_variant", "outline", "shade_active", "surface_effect_2"}) {
            assertThat(PureBlackTheme.darkColor(name, 0xff123456, mDark)).isEqualTo(0xff123456);
        }
    }

    private static float luminance(int color) {
        return Color.luminance(color);
    }
}
