/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.shared.ui

import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class BatteryIndicatorColorsTest : SysuiTestCase() {
    @Test
    fun darkBackground_ringHasTheColorOfTheBattery() {
        for (battery in
            listOf(
                BatteryColors.DarkTheme.Default,
                BatteryColors.DarkTheme.Charging,
                BatteryColors.DarkTheme.PowerSave,
                BatteryColors.DarkTheme.Error,
            )) {
            assertThat(BatteryIndicatorColors.of(battery).ring).isEqualTo(battery.fill)
        }
    }

    @Test
    fun ringTrack_isTheColorOfTheRing_fainter() {
        for (colors in BatteryIndicatorColors.entries) {
            assertThat(colors.ringTrack.copy(alpha = 1f)).isEqualTo(colors.ring)
            assertThat(colors.ringTrack.alpha).isLessThan(0.5f)
        }
    }

    @Test
    fun digitsAndMark_areWhiteOrBlack_whateverTheStateIs() {
        val dark =
            listOf(
                BatteryColors.DarkTheme.Default,
                BatteryColors.DarkTheme.Charging,
                BatteryColors.DarkTheme.PowerSave,
                BatteryColors.DarkTheme.Error,
            )
        val light =
            listOf(
                BatteryColors.LightTheme.Default,
                BatteryColors.LightTheme.Charging,
                BatteryColors.LightTheme.PowerSave,
                BatteryColors.LightTheme.Error,
            )

        assertThat(dark.map { BatteryIndicatorColors.of(it).content }.distinct())
            .containsExactly(Color.White)
        assertThat(light.map { BatteryIndicatorColors.of(it).content }.distinct())
            .containsExactly(Color.Black)
    }
}
