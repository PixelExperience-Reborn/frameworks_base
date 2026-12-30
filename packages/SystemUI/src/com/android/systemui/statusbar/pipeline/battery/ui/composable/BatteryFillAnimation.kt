/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.ui.composable

import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.util.lerp
import com.android.systemui.statusbar.pipeline.battery.shared.model.BatteryChargeModel
import com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * PixelExperience: shows that a charger was connected. The icon fills once from empty to the level,
 * and each percent gained on the charger grows into place. Nothing runs the rest of the time: an
 * endless animation would keep the status bar drawing for as long as the phone charges.
 *
 * The level itself is always read from the view model. This only says how much of the way to it is
 * drawn, so with no animation the icon is exactly at the level.
 */
@Stable
class BatteryFillAnimation {
    private var startLevel by mutableIntStateOf(0)
    private var progress by mutableFloatStateOf(1f)

    val isRunning: Boolean
        get() = progress < 1f

    /** What to draw for [level]: [sizeOf] it, or a value on the way there */
    fun valueFor(level: Int, sizeOf: (Int) -> Float): Float =
        if (isRunning) lerp(sizeOf(startLevel), sizeOf(level), progress) else sizeOf(level)

    /** Follows [charge] until cancelled */
    suspend fun follow(charge: Flow<BatteryChargeModel>) = coroutineScope {
        var previous: BatteryChargeModel? = null
        var animation: Job? = null

        fun start(from: Int, durationMillis: Int) {
            animation?.cancel()
            startLevel = from
            progress = 0f
            animation = launch {
                animate(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = tween(durationMillis, easing = EaseOutCubic),
                ) { value, _ ->
                    progress = value
                }
            }
        }

        charge.collect { current ->
            val before = previous
            previous = current
            when {
                // The first values are what the icon starts with, not a change to show
                before?.level == null || current.level == null || !current.isCharging -> {
                    animation?.cancel()
                    progress = 1f
                }
                !before.isCharging -> start(from = 0, durationMillis = CONNECTED_MS)
                // A percent gained while the icon fills only moves the end of that animation
                current.level > before.level && !isRunning ->
                    start(from = before.level, durationMillis = LEVEL_UP_MS)
            }
        }
    }

    private companion object {
        const val CONNECTED_MS = 800
        const val LEVEL_UP_MS = 400
    }
}

@Composable
fun rememberBatteryFillAnimation(viewModel: BatteryViewModel): BatteryFillAnimation {
    val animation = remember(viewModel) { BatteryFillAnimation() }
    LaunchedEffect(viewModel, animation) { animation.follow(viewModel.charge) }
    return animation
}
