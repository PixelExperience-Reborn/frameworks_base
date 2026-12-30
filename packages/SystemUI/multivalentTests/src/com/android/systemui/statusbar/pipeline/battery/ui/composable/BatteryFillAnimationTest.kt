/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.ui.composable

import androidx.compose.runtime.BroadcastFrameClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.statusbar.pipeline.battery.shared.model.BatteryChargeModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@SmallTest
@RunWith(AndroidJUnit4::class)
class BatteryFillAnimationTest : SysuiTestCase() {
    private val clock = BroadcastFrameClock()
    private val charge = MutableStateFlow(BatteryChargeModel(level = null, isCharging = false))
    private val underTest = BatteryFillAnimation()
    private var timeMillis = 0L

    @Test
    fun chargerAlreadyConnected_doesNotAnimate() = runFillTest {
        set(level = 52, isCharging = true)

        assertThat(shown()).isEqualTo(52f)
    }

    @Test
    fun chargerConnected_fillsFromEmptyOnce() = runFillTest {
        set(level = 52, isCharging = false)
        set(level = 52, isCharging = true)

        assertThat(shown()).isEqualTo(0f)

        frame(0)
        frame(400)
        val middle = shown()
        assertThat(middle).isGreaterThan(26f)
        assertThat(middle).isLessThan(52f)

        frame(400)
        assertThat(underTest.isRunning).isFalse()
        assertThat(shown()).isEqualTo(52f)
        assertThat(clock.hasAwaiters).isFalse()
    }

    @Test
    fun levelUpWhileFilling_keepsGoing() = runFillTest {
        set(level = 52, isCharging = false)
        set(level = 52, isCharging = true)
        frame(0)
        frame(400)
        val before = shown()

        set(level = 53, isCharging = true)

        assertThat(shown()).isAtLeast(before)

        frame(400)
        assertThat(shown()).isEqualTo(53f)
    }

    @Test
    fun levelUpOnCharger_growsFromPreviousLevel() = runFillTest {
        set(level = 52, isCharging = true)
        set(level = 53, isCharging = true)

        assertThat(shown()).isEqualTo(52f)

        frame(0)
        frame(400)
        assertThat(shown()).isEqualTo(53f)
        assertThat(clock.hasAwaiters).isFalse()
    }

    @Test
    fun discharging_doesNotAnimate() = runFillTest {
        set(level = 52, isCharging = false)
        set(level = 51, isCharging = false)

        assertThat(shown()).isEqualTo(51f)
        assertThat(clock.hasAwaiters).isFalse()
    }

    @Test
    fun chargerDisconnectedWhileFilling_showsLevelAtOnce() = runFillTest {
        set(level = 52, isCharging = false)
        set(level = 52, isCharging = true)
        frame(0)
        frame(100)

        set(level = 52, isCharging = false)

        assertThat(shown()).isEqualTo(52f)
        assertThat(clock.hasAwaiters).isFalse()
    }

    private fun runFillTest(block: TestScope.() -> Unit) = runTest {
        backgroundScope.launch(clock) { underTest.follow(charge) }
        runCurrent()
        block()
    }

    private fun shown() = underTest.valueFor(checkNotNull(charge.value.level)) { it.toFloat() }

    private fun TestScope.set(level: Int, isCharging: Boolean) {
        charge.value = BatteryChargeModel(level, isCharging)
        runCurrent()
    }

    private fun TestScope.frame(afterMillis: Long) {
        timeMillis += afterMillis
        clock.sendFrame(timeMillis * 1_000_000)
        runCurrent()
    }
}
