/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.systemui.shade

import android.graphics.Point
import android.hardware.display.AmbientDisplayConfiguration
import android.os.PowerManager
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import com.android.systemui.Dumpable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dock.DockManager
import com.android.systemui.dump.DumpManager
import com.android.systemui.keyguard.domain.interactor.DozeInteractor
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.FalsingManager.LOW_PENALTY
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.tuner.TunerService
import com.android.systemui.tuner.TunerService.Tunable
import java.io.PrintWriter
import javax.inject.Inject

/**
 * If tap and/or double tap to wake is enabled, this gestureListener will wake the display on
 * tap/double tap when the device is pulsing (AoD2) or transitioning to AoD. Taps are gated by the
 * proximity sensor and falsing manager.
 *
 * Touches go through the [NotificationShadeWindowViewController] when the device is dozing but the
 * screen is still ON and not in the true AoD display state. When the device is in the true AoD
 * display state, wake-ups are handled by [com.android.systemui.doze.DozeSensors].
 *
 * PE: double tap to wake of the touchscreen ([Settings.Secure.DOUBLE_TAP_TO_WAKE]) also wakes the
 * display here. A touch controller without a doze tap sensor only reports its wake gesture while
 * the panel is in low power; while dozing with the display still ON (the delay before the AoD
 * display state, pulses) the taps arrive here as plain touches.
 */
@SysUISingleton
class PulsingGestureListener
@Inject
constructor(
    private val falsingManager: FalsingManager,
    private val dockManager: DockManager,
    private val powerInteractor: PowerInteractor,
    private val ambientDisplayConfiguration: AmbientDisplayConfiguration,
    private val statusBarStateController: StatusBarStateController,
    private val shadeLogger: ShadeLogger,
    private val dozeInteractor: DozeInteractor,
    private val keyguardStateController: KeyguardStateController,
    userTracker: UserTracker,
    tunerService: TunerService,
    dumpManager: DumpManager
) : GestureDetector.SimpleOnGestureListener(), Dumpable {
    private var doubleTapEnabled = false
    private var singleTapEnabled = false
    private var tapToWakeEnabled = false

    init {
        val tunable = Tunable { key: String?, _: String? ->
            when (key) {
                Settings.Secure.DOZE_DOUBLE_TAP_GESTURE ->
                    doubleTapEnabled =
                        ambientDisplayConfiguration.doubleTapGestureEnabled(userTracker.userId)
                Settings.Secure.DOZE_TAP_SCREEN_GESTURE ->
                    singleTapEnabled =
                        ambientDisplayConfiguration.tapGestureEnabled(userTracker.userId)
            }
        }
        tunerService.addTunable(
            tunable,
            Settings.Secure.DOZE_DOUBLE_TAP_GESTURE,
            Settings.Secure.DOZE_TAP_SCREEN_GESTURE
        )
        tunerService.addTunable(
            Tunable { _: String?, value: String? -> tapToWakeEnabled = value?.toIntOrNull() == 1 },
            Settings.Secure.DOUBLE_TAP_TO_WAKE
        )

        dumpManager.registerDumpable(this)
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        return onSingleTapUp(e.x, e.y)
    }

    fun onSingleTapUp(x: Float, y: Float): Boolean {
        val isNotDocked = !dockManager.isDocked
        shadeLogger.logSingleTapUp(statusBarStateController.isDozing, singleTapEnabled, isNotDocked)
        if (statusBarStateController.isDozing && singleTapEnabled && isNotDocked) {
            val proximityIsNotNear = !falsingManager.isProximityNear
            val isNotAFalseTap = !falsingManager.isFalseTap(LOW_PENALTY)
            shadeLogger.logSingleTapUpFalsingState(proximityIsNotNear, isNotAFalseTap)
            if (proximityIsNotNear && isNotAFalseTap) {
                shadeLogger.d("Single tap handled, requesting centralSurfaces.wakeUpIfDozing")
                dozeInteractor.setLastTapToWakePosition(Point(x.toInt(), y.toInt()))
                powerInteractor.wakeUpIfDozing("PULSING_SINGLE_TAP", PowerManager.WAKE_REASON_TAP)
            }

            return true
        }

        if (statusBarStateController.isDozing && keyguardStateController.isShowing) {
            // PixelExperience-Reborn: a tap on the always-on display that wakes nothing, often
            // the first tap of a double tap, is classified as a tap. BrightLineFalsingManager
            // counts an unclassified gesture as false; a few of them pushed the false belief over
            // its thresholds, and later taps on the lock screen were rejected.
            falsingManager.isSimpleTap()
        }

        shadeLogger.d("onSingleTapUp event ignored")
        return false
    }

    /**
     * Receives [MotionEvent.ACTION_DOWN], [MotionEvent.ACTION_MOVE], and [MotionEvent.ACTION_UP]
     * motion events for a double tap.
     */
    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_UP) {
            return false
        }

        return onDoubleTapEvent()
    }

    fun onDoubleTapEvent(): Boolean {
        // React to the [MotionEvent.ACTION_UP] event after double tap is detected. Falsing
        // checks MUST be on the ACTION_UP event.
        // PixelExperience-Reborn: GestureDetector has already matched the two taps against the
        // system double tap slop and timeout. DoubleTapClassifier allows only 32dp between the
        // taps (made for tapping one notification twice) and rejected many real double taps.
        // The second touch must still be a tap, with the proximity sensor clear.
        if (
            statusBarStateController.isDozing &&
                (doubleTapEnabled || singleTapEnabled || tapToWakeEnabled) &&
                !falsingManager.isProximityNear &&
                isSecondTouchATap()
        ) {
            powerInteractor.wakeUpIfDozing("PULSING_DOUBLE_TAP", PowerManager.WAKE_REASON_TAP)
            return true
        }

        return false
    }

    /**
     * PixelExperience-Reborn: FalsingCollector records touches only while the keyguard is showing,
     * and BrightLineFalsingManager skips its checks otherwise (the AOSP isFalseDoubleTap() used
     * here did the same). The always-on display can come before the keyguard: for the lock delay
     * after the screen times out, or for a moment after the power button. isSimpleTap() has no
     * touches to look at then and rejected every double tap, so it is only asked while the keyguard
     * is showing. The proximity check above still applies.
     */
    private fun isSecondTouchATap(): Boolean =
        !keyguardStateController.isShowing || falsingManager.isSimpleTap()

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("singleTapEnabled=$singleTapEnabled")
        pw.println("doubleTapEnabled=$doubleTapEnabled")
        pw.println("tapToWakeEnabled=$tapToWakeEnabled")
        pw.println("isDocked=${dockManager.isDocked}")
        pw.println("isProxCovered=${falsingManager.isProximityNear}")
        pw.println("isKeyguardShowing=${keyguardStateController.isShowing}")
    }
}
