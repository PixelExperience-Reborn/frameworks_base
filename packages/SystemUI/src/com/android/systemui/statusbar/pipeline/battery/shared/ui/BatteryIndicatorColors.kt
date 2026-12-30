/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.shared.ui

import androidx.compose.ui.graphics.Color

/**
 * PixelExperience: colors of the ring, of the percent beside an icon and of the mark (charging,
 * battery saver) beside them. They follow the colors of the battery, so the states that color an
 * icon are the same for every look. Two things are different:
 * - the ring stays neutral on a charger, where the green bolt beside it shows the charging;
 * - on a light background the colors are darker. The battery has a dark body around its fill; a
 *   thin ring or a small mark of the same yellow or green could not be seen on white.
 */
enum class BatteryIndicatorColors(
    /** The digits, whatever the state is. Same as the other icons of the status bar */
    val content: Color,
    /** The part of the ring that shows the level */
    val ring: Color,
    /** The rest of the ring */
    val ringTrack: Color,
    /** The mark beside the icon */
    val mark: Color,
) {
    DarkDefault(Color.White, Color.White, Color.White.copy(alpha = 0.3f), Color.White),
    DarkCharging(Color.White, Color.White, Color.White.copy(alpha = 0.3f), Color(0xFF18CC47)),
    DarkError(Color.White, Color(0xFFFF0E01), Color(0x59FF0E01), Color.White),
    DarkPowerSave(Color.White, Color(0xFFFFC917), Color(0x59FFC917), Color(0xFFFFC917)),
    LightDefault(Color.Black, Color.Black, Color.Black.copy(alpha = 0.2f), Color.Black),
    LightCharging(Color.Black, Color.Black, Color.Black.copy(alpha = 0.2f), Color(0xFF0B8F33)),
    LightError(Color.Black, Color(0xFFD90F05), Color(0x40D90F05), Color.Black),
    LightPowerSave(Color.Black, Color(0xFFB58300), Color(0x40B58300), Color(0xFFB58300));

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
