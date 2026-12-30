/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.ui.composable

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryGlyph
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class BatteryIndicatorSpecTest : SysuiTestCase() {
    private val percent = listOf(BatteryGlyph.Five, BatteryGlyph.Two)

    @Test
    fun ringAlone_isSquare() {
        val spec = BatteryIndicatorSpec(mark = null, hasRing = true, percent = emptyList())

        assertThat(spec.ringStart).isEqualTo(0f)
        assertThat(spec.width).isEqualTo(13f)
    }

    @Test
    fun mark_movesTheRing_andKeepsItsSize() {
        for (mark in listOf(BatteryGlyph.Bolt, BatteryGlyph.Plus, BatteryGlyph.Defend)) {
            val spec = BatteryIndicatorSpec(mark, hasRing = true, percent = emptyList())

            assertThat(spec.ringStart).isGreaterThan(spec.markWidth)
            assertThat(spec.width - spec.ringStart).isEqualTo(13f)
        }
    }

    @Test
    fun percent_isAfterTheRing() {
        val spec = BatteryIndicatorSpec(mark = null, hasRing = true, percent = percent)

        assertThat(spec.percentStart).isGreaterThan(13f)
        assertThat(spec.width).isEqualTo(spec.percentStart + spec.percentWidth)
    }

    @Test
    fun percentAlone_startsAtTheEdge() {
        val spec = BatteryIndicatorSpec(mark = null, hasRing = false, percent = percent)

        assertThat(spec.percentStart).isEqualTo(0f)
        assertThat(spec.width).isEqualTo(spec.percentWidth)
    }

    @Test
    fun percentAlone_isAfterTheMark() {
        val spec =
            BatteryIndicatorSpec(mark = BatteryGlyph.Bolt, hasRing = false, percent = percent)

        assertThat(spec.percentStart).isGreaterThan(spec.markWidth)
        assertThat(spec.width).isEqualTo(spec.percentStart + spec.percentWidth)
    }

    @Test
    fun markAlone_hasNoEmptySpace() {
        val spec =
            BatteryIndicatorSpec(BatteryGlyph.Question, hasRing = false, percent = emptyList())

        assertThat(spec.width).isEqualTo(spec.markWidth)
    }
}
