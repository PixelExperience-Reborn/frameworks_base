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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.WallpaperColors;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.om.FabricatedOverlay;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.theming.ThemeStyle;
import android.graphics.Color;
import android.util.TypedValue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.internal.R;
import com.android.internal.graphics.ColorUtils;
import com.android.systemui.SysuiTestCase;
import com.android.systemui.monet.ColorScheme;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.LinkedHashMap;
import java.util.Map;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class PureBlackThemeTest extends SysuiTestCase {

    private final ColorScheme mDark =
            new ColorScheme(0xffddc586, true /* isDark */, ThemeStyle.TONAL_SPOT, 0.0);

    @Test
    public void backgrounds_areBlack() {
        for (String name : new String[] {"neutral1_900", "background", "surface", "surface_dim",
                "surface_container_lowest"}) {
            assertThat(PureBlackTheme.darkColor(name, 0xff1d1910, mDark)).isEqualTo(Color.BLACK);
        }
    }

    @Test
    public void containers_stepUpFromBlack_inTheNeutralPalette() {
        final Map<String, Integer> tones = new LinkedHashMap<>();
        tones.put("surface_container_low", 6);
        tones.put("surface_container", 7);
        tones.put("surface_container_high", 11);
        tones.put("surface_container_highest", 14);

        float previous = luminance(PureBlackTheme.darkColor("surface", 0, mDark));
        for (Map.Entry<String, Integer> entry : tones.entrySet()) {
            final int color = PureBlackTheme.darkColor(entry.getKey(), 0, mDark);
            assertThat(color)
                    .isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(entry.getValue()));
            // Each stays apart from the page and from the one below it.
            assertThat(luminance(color)).isGreaterThan(previous);
            previous = luminance(color);
        }
        assertThat(PureBlackTheme.darkColor("surface_bright", 0, mDark))
                .isEqualTo(mDark.getMaterialScheme().neutralPalette.tone(12));
    }

    @Test
    public void pages_areBlack_andWhatIsOnThem_isNot() {
        final FabricatedOverlay overlay = mock(FabricatedOverlay.class);
        PureBlackTheme.addPageColors(overlay, mDark);

        verifyColor(overlay, "page_background_dark", Color.BLACK);
        verifyColor(overlay, "page_inset_dark",
                mDark.getMaterialScheme().neutralPalette.tone(12));
        verifyColor(overlay, "background_floating_device_default_dark",
                mDark.getMaterialScheme().neutralPalette.tone(10));
    }

    @Test
    public void isApplied_onlyWithTheBlackPage_inTheDarkTheme() {
        assertThat(PureBlackTheme.isApplied(context(Color.BLACK, true))).isTrue();
        assertThat(PureBlackTheme.isApplied(context(Color.BLACK, false))).isFalse();
        assertThat(PureBlackTheme.isApplied(context(0xff1f1f23, true))).isFalse();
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
    public void shadePanel_isBlack_andHidesTheShadeAlpha() {
        final int layer = PureBlackTheme.shadePanelLayer();
        for (float shadeAlpha : new float[] {0.85f, 0.9f, 0.96f}) {
            final int scrim = PureBlackTheme.shadeScrim(shadeAlpha);
            // As ShadeColors composes the classic shade panel over the blur.
            final int panel = ColorUtils.compositeColors(
                    ColorUtils.compositeColors(layer, layer), scrim);
            assertThat(panel & 0x00ffffff).isEqualTo(0);
            assertThat(scrim & 0x00ffffff).isEqualTo(0);
            assertThat((float) Color.alpha(panel)).isWithin(1.5f).of(shadeAlpha * 255);
            // Translucent, so the blur shows through.
            assertThat(Color.alpha(panel)).isLessThan(255);
            // Around the launcher's app drawer, which takes the two layers, it is as dark.
            assertThat((float) (255 - Color.alpha(scrim)))
                    .isWithin(2f).of(1.6f * (255 - Color.alpha(panel)));
        }
    }

    @Test
    public void shadeAlpha_followsTheBrightnessOfTheWallpaper() {
        final float dark = PureBlackTheme.shadeAlpha(wallpaper(0xff101010));
        final float grey = PureBlackTheme.shadeAlpha(wallpaper(0xff808080));
        final float white = PureBlackTheme.shadeAlpha(wallpaper(0xffffffff));

        assertThat(dark).isEqualTo(0.85f);
        assertThat(grey).isEqualTo(0.93f);
        assertThat(white).isEqualTo(0.96f);
        // Until the colors of the wallpaper are known.
        assertThat(PureBlackTheme.shadeAlpha(null)).isEqualTo(0.9f);
    }

    @Test
    public void shadeAlpha_weighsTheColorsOfTheWallpaper_byHowMuchTheyCover() {
        final WallpaperColors mostlyDark = new WallpaperColors(
                Map.of(0xff101010, 90, 0xffffffff, 10), 0 /* colorHints */);
        final WallpaperColors mostlyLight = new WallpaperColors(
                Map.of(0xff101010, 10, 0xffffffff, 90), 0 /* colorHints */);

        assertThat(PureBlackTheme.shadeAlpha(mostlyDark))
                .isLessThan(PureBlackTheme.shadeAlpha(mostlyLight));
    }

    @Test
    public void accentsAndText_areUntouched() {
        for (String name : new String[] {"primary", "on_surface", "primary_container",
                "surface_variant", "outline", "shade_active", "surface_effect_2"}) {
            assertThat(PureBlackTheme.darkColor(name, 0xff123456, mDark)).isEqualTo(0xff123456);
        }
    }

    private static void verifyColor(FabricatedOverlay overlay, String name, int color) {
        verify(overlay).setResourceValue("android:color/" + name,
                TypedValue.TYPE_INT_COLOR_ARGB8, color, null);
    }

    private static Context context(int pageColor, boolean night) {
        final Configuration config = new Configuration();
        config.uiMode = night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        final Resources resources = mock(Resources.class);
        when(resources.getConfiguration()).thenReturn(config);
        when(resources.getColor(eq(R.color.page_background_dark), any())).thenReturn(pageColor);
        return new ContextWrapper(null) {
            @Override
            public Resources getResources() {
                return resources;
            }

            @Override
            public Resources.Theme getTheme() {
                return null;
            }
        };
    }

    private static WallpaperColors wallpaper(int color) {
        return new WallpaperColors(Color.valueOf(color), null, null);
    }

    private static float luminance(int color) {
        return Color.luminance(color);
    }
}
