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

import android.app.WallpaperColors;
import android.content.Context;
import android.content.om.FabricatedOverlay;
import android.graphics.Color;

import androidx.annotation.Nullable;

import com.android.internal.R;
import com.android.systemui.monet.ColorScheme;

import java.util.Map;

/**
 * The pure black variant of the dark theme, written by {@link ThemeOverlayController} into the
 * dynamic color overlay of the framework when {@code Settings.Secure.PURE_BLACK_THEME_ENABLED}
 * is on.
 *
 * <p>Only dark colors change, so the light theme, and switching between light and dark, stay as
 * they are. Pages are black. The containers, which apps use for cards, menus, sheets and bars, step
 * up from black in the order of the standard theme, so that each stays apart from the page and from
 * the others. They come from the scheme's own neutral palette and keep the hue of the wallpaper or
 * of the chosen color. Accent and text colors are untouched.
 *
 * <p>The pages of the system take the surface container as their background, a role that is also a
 * card in other apps. They use {@code page_background_dark} of the framework instead, which is
 * black here and the surface container in the standard theme. Code that has to know if this theme
 * is on checks that color, see {@link #isApplied}.
 *
 * <p>The notification shade, and the app drawer of the launcher, which takes the same colors,
 * draw neutral black layers over a blur of what is behind them. How much they hide follows the
 * brightness of the wallpaper (see {@link #shadeAlpha}): over a light wallpaper as over a dark
 * one the shade is black, and what is behind it shows only as soft blurred light, the brighter
 * parts of it more. Without blur the panel is opaque black. Notifications and tiles keep a dark
 * glass fill of the same density as before, one step lighter than black, so that they keep
 * standing out on the black panel; on the lock screen, over the wallpaper, they look as before.
 */
public final class PureBlackTheme {

    /**
     * Neutral tones of the dark surface roles: black backgrounds, containers just above. The steps
     * between the containers are wide enough to tell a card from the menu or sheet it lies on. The
     * bright surface, the cards of the settings pages, lies between the two highest ones, so that
     * both show on it.
     */
    private static final Map<String, Integer> SURFACE_TONES = Map.of(
            // Background of DeviceDefault settings pages and of apps with an older Material theme.
            "neutral1_900", 0,
            "background", 0,
            "surface", 0,
            "surface_dim", 0,
            "surface_container_lowest", 0,
            "surface_container_low", 6,
            "surface_container", 7,
            "surface_container_high", 11,
            "surface_container_highest", 14,
            "surface_bright", 12);

    /** Dialogs and popup menus of the DeviceDefault theme: their tone in the standard one. */
    private static final int FLOATING_TONE = 10;
    /** A disabled control on a page: darker than it in the standard theme, a card's tone here. */
    private static final int PAGE_INSET_TONE = 12;

    /**
     * Glass fill of notifications, tiles and the controls of the shade and the lock screen. The
     * opacity is a little above the standard 54% so that, over a bright wallpaper, the fill is as
     * dark as the standard one.
     */
    private static final int GLASS_FILL_TONE = 12;
    private static final float GLASS_FILL_ALPHA = 0.58f;

    /**
     * How much of what is behind the shade its black layers hide over the blur, in all. Between
     * these bounds it is set so that the average of the wallpaper keeps {@link #BACKDROP_LEVEL}
     * of its brightness: the lowest one, for a dark wallpaper, still lets its brighter parts
     * glow through the blur, and the highest one keeps a white wallpaper from turning the shade
     * grey. The standard dark theme hides about 72%, which over a light wallpaper reads as grey.
     */
    private static final float SHADE_ALPHA_MIN = 0.85f;
    private static final float SHADE_ALPHA_MAX = 0.96f;
    /** Until the colors of the wallpaper are known. */
    private static final float SHADE_ALPHA_DEFAULT = 0.90f;
    /** Brightness, from 0 to 1, that the average of the wallpaper keeps through the shade. */
    private static final float BACKDROP_LEVEL = 0.035f;
    /**
     * The scrim under the shade panel is also the scrim of the launcher around its app drawer,
     * whose sheet takes the two layers of the panel. The scrim alone keeps this many times the
     * light the whole panel keeps, so that the drawer still reads as a sheet while what is
     * around it, behind the status bar, is as dark.
     */
    private static final float SCRIM_LIGHT_RATIO = 1.6f;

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

    /** If the pure black theme is on and {@code context} is in the dark theme. */
    public static boolean isApplied(Context context) {
        return context.getResources().getConfiguration().isNightModeActive()
                && context.getColor(R.color.page_background_dark) == Color.BLACK;
    }

    /** Writes the colors of the pages, which are not part of the dynamic color set. */
    static void addPageColors(FabricatedOverlay overlay, ColorScheme dark) {
        set(overlay, "page_background_dark", Color.BLACK, null);
        set(overlay, "page_inset_dark", neutral(dark, PAGE_INSET_TONE), null);
        set(overlay, "background_floating_device_default_dark", neutral(dark, FLOATING_TONE), null);
    }

    /**
     * Writes the shade colors, which are not part of the dynamic color set.
     *
     * @param shadeAlpha how much of what is behind the shade it hides over the blur, see
     *     {@link #shadeAlpha}
     */
    static void addShadeColors(FabricatedOverlay overlay, float shadeAlpha) {
        // Over blur. The launcher reads the scrim from shade_panel_scrim_color, which
        // shade_panel_scrim points to; the two get the same value.
        final int layer = shadePanelLayer();
        final int scrim = shadeScrim(shadeAlpha);
        set(overlay, "shade_panel_fg", layer, NIGHT);
        set(overlay, "shade_panel_bg", layer, NIGHT);
        set(overlay, "shade_panel_scrim", scrim, NIGHT);
        set(overlay, "shade_panel_scrim_color", scrim, NIGHT);
        // Without blur, and the scrim behind notifications (SystemUI sets its opacity).
        set(overlay, "shade_panel_fallback_dark", Color.BLACK, null);
        set(overlay, "shade_notification_scrim_base_dark", Color.BLACK, null);
    }

    /**
     * Returns how much of what is behind the shade its black layers hide over the blur, from the
     * brightness of the wallpaper, rounded to a hundredth so that the overlay changes only with
     * a visible step.
     */
    static float shadeAlpha(@Nullable WallpaperColors colors) {
        final float brightness = colors == null ? Float.NaN : brightness(colors);
        float alpha = SHADE_ALPHA_DEFAULT;
        if (!Float.isNaN(brightness)) {
            alpha = brightness > BACKDROP_LEVEL ? 1f - BACKDROP_LEVEL / brightness : 0f;
            alpha = Math.max(SHADE_ALPHA_MIN, Math.min(SHADE_ALPHA_MAX, alpha));
        }
        return Math.round(alpha * 100f) / 100f;
    }

    /** Each of the two layers of the shade panel over the blur: the same for any wallpaper. */
    static int shadePanelLayer() {
        return withAlpha(Color.BLACK, 1f - (float) Math.sqrt(1f / SCRIM_LIGHT_RATIO));
    }

    /** The scrim under the shade panel, which with the two layers hides {@code shadeAlpha}. */
    static int shadeScrim(float shadeAlpha) {
        return withAlpha(Color.BLACK, 1f - (1f - shadeAlpha) * SCRIM_LIGHT_RATIO);
    }

    /**
     * Average brightness of the wallpaper, from 0 to 1, weighted by how much of it each of its
     * colors covers; the colors weigh the same when the wallpaper does not tell (a live one).
     * Brightness is taken on the encoded values, as the layers of the shade blend on them.
     */
    private static float brightness(WallpaperColors colors) {
        final Map<Integer, Integer> all = colors.getAllColors();
        double sum = 0;
        double weights = 0;
        boolean populated = false;
        for (Integer population : all.values()) {
            populated |= population != null && population > 0;
        }
        for (Map.Entry<Integer, Integer> entry : all.entrySet()) {
            final Integer population = entry.getValue();
            final double weight = populated
                    ? (population == null ? 0 : Math.max(0, population)) : 1;
            if (weight == 0) {
                continue;
            }
            final int color = entry.getKey();
            sum += weight * (0.2126 * Color.red(color) + 0.7152 * Color.green(color)
                    + 0.0722 * Color.blue(color)) / 255.0;
            weights += weight;
        }
        return weights > 0 ? (float) (sum / weights) : Float.NaN;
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
