/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.shared.model

/**
 * PixelExperience: what the battery level is shown as. Chosen in Settings (System > Status bar >
 * Status bar icons > Battery); [settingValue] is the value of the setting, shared with that page.
 */
enum class BatteryIconStyle(val settingValue: Int) {
    /** The battery of the system, the default */
    Battery(0),
    /** A ring that empties as the level goes down */
    Ring(1),
    /** No icon, only the digits and a percent sign */
    PercentOnly(2);

    companion object {
        /** An unknown value, such as one of a newer version, is the default look */
        fun fromSetting(value: Int): BatteryIconStyle =
            entries.firstOrNull { it.settingValue == value } ?: Battery
    }
}

/** PixelExperience: where the level is written in digits */
enum class BatteryPercentPlacement {
    None,
    /** Inside of the icon, without a percent sign */
    Inside,
    /** After the icon, with a percent sign */
    Beside,
}

/**
 * PixelExperience: the level and the charging state together, to tell a change of one from the
 * other
 */
data class BatteryChargeModel(val level: Int?, val isCharging: Boolean)
