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

package com.android.systemui.biometrics.ui.binder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.systemui.CoreStartable
import com.android.systemui.biometrics.Utils
import com.android.systemui.biometrics.domain.interactor.UdfpsOverlayInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.DozeStateModel
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.keyguard.shared.model.isPulsing
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.DozeParameters
import dagger.Lazy
import javax.inject.Inject
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The ring of the under-display fingerprint sensor with the screen off.
 *
 * With the always-on display off, the screen of a dozing device is off. When the sensor unlocks the
 * device from there (screen-off fingerprint unlock), the display dozes in low power instead (see
 * [DozeParameters.getUdfpsRingWhileOff]) and this window shows a faint ring where to touch, alone
 * over the black of the lock screen. It goes as soon as the device leaves that doze: it wakes up,
 * is unlocked, or a notification pulses (the lock screen then shows the ring around its fingerprint
 * icon, see DeviceEntryIconView).
 */
@SysUISingleton
class UdfpsDozeRingViewBinder
@Inject
constructor(
    @Application private val applicationScope: CoroutineScope,
    @Application private val applicationContext: Context,
    private val keyguardTransitionInteractor: Lazy<KeyguardTransitionInteractor>,
    private val keyguardInteractor: Lazy<KeyguardInteractor>,
    private val udfpsOverlayInteractor: Lazy<UdfpsOverlayInteractor>,
    private val dozeParameters: Lazy<DozeParameters>,
    private val windowManager: Lazy<WindowManager>,
) : CoreStartable {

    private var ringView: SensorRingView? = null

    @Suppress("DEPRECATION")
    override fun start() {
        if (!applicationContext.resources.getBoolean(R.bool.config_udfpsSensorRing)) return
        applicationScope.launch {
            combine(
                    keyguardTransitionInteractor.get().startedKeyguardTransitionStep,
                    keyguardTransitionInteractor.get().finishedKeyguardState,
                    keyguardInteractor.get().dozeTransitionModel,
                    udfpsOverlayInteractor.get().udfpsOverlayParams,
                ) { started, finished, doze, params ->
                    // Once the lock screen has gone to sleep, until it starts to leave
                    val screenOffDoze =
                        started.to == KeyguardState.DOZING &&
                            finished == KeyguardState.DOZING &&
                            doze.to != DozeStateModel.DOZE_REQUEST_PULSE &&
                            !doze.to.isPulsing()
                    if (
                        screenOffDoze &&
                            !params.sensorBounds.isEmpty &&
                            dozeParameters.get().getUdfpsRingWhileOff()
                    ) {
                        Rect(params.sensorBounds)
                    } else {
                        null
                    }
                }
                .distinctUntilChanged()
                .collect { sensorBounds ->
                    if (sensorBounds != null) show(sensorBounds) else hide()
                }
        }
    }

    private fun show(sensorBounds: Rect) {
        val view = ringView ?: SensorRingView(applicationContext)
        // A static ring would always light the same pixels while the device sleeps: it moves by
        // a pixel or two every time it shows
        val shift = view.margin
        view.offsetX = Random.nextInt(-shift, shift + 1)
        view.offsetY = Random.nextInt(-shift, shift + 1)
        val params = layoutParams(sensorBounds, view.margin)
        if (ringView == null) {
            Log.d(TAG, "Showing the ring of the sensor at $sensorBounds")
            windowManager.get().addView(view, params)
            ringView = view
        } else {
            windowManager.get().updateViewLayout(view, params)
            view.invalidate()
        }
    }

    private fun hide() {
        val view = ringView ?: return
        Log.d(TAG, "Hiding the ring of the sensor")
        windowManager.get().removeViewImmediate(view)
        ringView = null
    }

    private fun layoutParams(sensorBounds: Rect, margin: Int) =
        WindowManager.LayoutParams(
                sensorBounds.width() + 2 * margin,
                sensorBounds.height() + 2 * margin,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                // Touches go through, to the sensor
                Utils.FINGERPRINT_OVERLAY_LAYOUT_PARAM_FLAGS or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                title = TAG
                gravity = Gravity.TOP or Gravity.LEFT
                x = sensorBounds.left - margin
                y = sensorBounds.top - margin
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                privateFlags =
                    WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowManager.LayoutParams.PRIVATE_FLAG_EXCLUDE_FROM_SCREEN_MAGNIFICATION
                // Avoid announcing window title.
                accessibilityTitle = " "
            }

    /** A faint ring on the edge of the sensor, in a window [margin] wider on every side. */
    private class SensorRingView(context: Context) : View(context) {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = context.resources.getDimension(R.dimen.udfps_sensor_ring_width)
                color = context.getColor(R.color.udfps_sensor_ring_doze_color)
            }

        val margin = paint.strokeWidth.roundToInt().coerceAtLeast(1)
        var offsetX = 0
        var offsetY = 0

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val radius = (min(width, height) - 2 * margin - paint.strokeWidth) / 2f
            if (radius <= 0f) return
            canvas.drawCircle(width / 2f + offsetX, height / 2f + offsetY, radius, paint)
        }
    }

    private companion object {
        const val TAG = "UdfpsDozeRing"
    }
}
