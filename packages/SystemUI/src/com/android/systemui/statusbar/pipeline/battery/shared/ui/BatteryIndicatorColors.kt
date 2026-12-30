/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.shared.ui

import androidx.compose.ui.graphics.Color

/**
 * PixelExperience: colors of the ring, of the percent beside an icon and of the mark (charging,
 * battery saver) beside them. As on the battery, the state colors only what shows the level: the
 * ring is green on a charger, yellow in battery saver and red when low. The digits and the mark are
 * white or black, like the other icons around them.
 *
 * On a light background the colors of the ring are darker. The battery has a dark body around its
 * fill; a thin ring of the same yellow or green could not be seen on white.
 */
enum class BatteryIndicatorColors(
    /** The digits and the mark, whatever the state is. Same as the other icons of the status bar */
    val content: Color,
    /** The part of the ring that shows the level */
    val ring: Color,
    /** The rest of the ring */
    val ringTrack: Color,
) {
    DarkDefault(Color.White, Color.White, Color.White.copy(alpha = 0.3f)),
    DarkCharging(Color.White, Color(0xFF18CC47), Color(0x5918CC47)),
    DarkError(Color.White, Color(0xFFFF0E01), Color(0x59FF0E01)),
    DarkPowerSave(Color.White, Color(0xFFFFC917), Color(0x59FFC917)),
    LightDefault(Color.Black, Color.Black, Color.Black.copy(alpha = 0.2f)),
    LightCharging(Color.Black, Color(0xFF0B8F33), Color(0x400B8F33)),
    LightError(Color.Black, Color(0xFFD90F05), Color(0x40D90F05)),
    LightPowerSave(Color.Black, Color(0xFFB58300), Color(0x40B58300));

    companion object {
        /** The colors for the state and the background that [colors] of the battery are for */
        fun of(colors: BatteryColors): BatteryIndicatorColors =
            when (colors) {
                BatteryColors.DarkTheme.Default -> DarkDefault
                BatteryColors.DarkTheme.Charging -> DarkCharging
                BatteryColors.DarkTheme.Error -> DarkError
                BatteryColors.DarkTheme.PowerSave -> DarkPowerSave
                BatteryColors.LightTheme.Default -> LightDefault
                BatteryColors.LightTheme.Charging -> LightCharging
                BatteryColors.LightTheme.Error -> LightError
                BatteryColors.LightTheme.PowerSave -> LightPowerSave
            }
    }
}
