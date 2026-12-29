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

import static android.util.TypedValue.TYPE_INT_COLOR_ARGB8;

import android.content.om.FabricatedOverlay;
import android.graphics.Color;

import com.android.systemui.monet.ColorScheme;

import java.util.Map;

/**
 * The pure black variant of the dark theme, written by {@link ThemeOverlayController} into the
 * dynamic color overlay of the framework when {@code Settings.Secure.PURE_BLACK_THEME_ENABLED}
 * is on.
 *
 * <p>Only dark colors change, so the light theme, and switching between light and dark, stay as
 * they are. The surfaces come from the scheme's own neutral palette, so the few containers that
 * are not black keep the hue of the wallpaper or of the chosen color. Accent and text colors are
 * untouched.
 *
 * <p>The notification shade draws translucent layers over a blur of what is behind it. Those
 * layers keep the density of the standard dark theme, so the blur shows through as much as it
 * does there, but they are neutral black instead of tinted, and the grey layer under them is
 * black too: over a dark wallpaper the shade is black, and what is behind it shows only as the
 * soft blurred light it shows in the standard dark theme. Without blur the panel is opaque
 * black. Notifications and tiles keep a dark glass fill of the same density as before, one step
 * lighter than black, so that they keep standing out on the black panel; on the lock screen,
 * over the wallpaper, they look as before.
 */
final class PureBlackTheme {

    /** Neutral tones of the dark surface roles: black backgrounds, containers just above. */
    private static final Map<String, Integer> SURFACE_TONES = Map.of(
            "background", 0,
            "surface", 0,
            "surface_dim", 0,
            "surface_container_lowest", 0,
            "surface_container_low", 0,
            "surface_container", 0,
            "surface_container_high", 6,
            "surface_container_highest", 10,
            "surface_bright", 12);

    /**
     * Glass fill of notifications, tiles and the controls of the shade and the lock screen. The
     * opacity is a little above the standard 54% so that, over a bright wallpaper, the fill is as
     * dark as the standard one.
     */
    private static final int GLASS_FILL_TONE = 12;
    private static final float GLASS_FILL_ALPHA = 0.58f;

    /**
     * The two layers of the shade panel over the blur, black at the 32% of each standard layer,
     * so that the blur shows through as much as in the standard dark theme.
     */
    private static final float SHADE_PANEL_LAYER_ALPHA = 0.32f;
    /**
     * Layer under the shade panel in the classic shade, and the dim around the panel of the dual
     * shade; neutral grey at 40% by default.
     */
    private static final float SHADE_SCRIM_ALPHA = 0.40f;

    /** The shade colors of the framework have one value for both themes, or a night one. */
    private static final String NIGHT = "night";

    private PureBlackTheme() {}

    /**
     * Returns the pure black value of a dark dynamic color, given its standard value.
     *
     * @param name the color as in {@code android:color/system_<name>_dark}
     * @param standard the value of the color in the standard dark theme
     * @param dark the dark color scheme the standard value comes from
     */
    static int darkColor(String name, int standard, ColorScheme dark) {
        final Integer tone = SURFACE_TONES.get(name);
        if (tone != null) {
            return neutral(dark, tone);
        }
        switch (name) {
            case "surface_effect_0":
                // Dialogs, the power menu and the volume dialog over blur: same density, no tint.
                return standard & 0xff000000;
            case "surface_effect_1":
                return withAlpha(neutral(dark, GLASS_FILL_TONE), GLASS_FILL_ALPHA);
            default:
                return standard;
        }
    }

    /** Writes the shade colors, which are not part of the dynamic color set. */
    static void addShadeColors(FabricatedOverlay overlay) {
        // Over blur.
        set(overlay, "shade_panel_fg", shadePanelLayer(), NIGHT);
        set(overlay, "shade_panel_bg", shadePanelLayer(), NIGHT);
        set(overlay, "shade_panel_scrim", withAlpha(Color.BLACK, SHADE_SCRIM_ALPHA), NIGHT);
        // Without blur, and the scrim behind notifications (SystemUI sets its opacity).
        set(overlay, "shade_panel_fallback_dark", Color.BLACK, null);
        set(overlay, "shade_notification_scrim_base_dark", Color.BLACK, null);
    }

    /** Each of the two layers of the shade panel over the blur. */
    static int shadePanelLayer() {
        return withAlpha(Color.BLACK, SHADE_PANEL_LAYER_ALPHA);
    }

    private static void set(FabricatedOverlay overlay, String name, int argb, String config) {
        overlay.setResourceValue("android:color/" + name, TYPE_INT_COLOR_ARGB8, argb, config);
    }

    private static int neutral(ColorScheme scheme, int tone) {
        return scheme.getMaterialScheme().neutralPalette.tone(tone);
    }

    private static int withAlpha(int color, float alpha) {
        return (Math.round(alpha * 255) << 24) | (color & 0x00ffffff);
    }
}
