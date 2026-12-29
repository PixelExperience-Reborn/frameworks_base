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

import android.hardware.display.AmbientDisplayConfiguration
import android.os.PowerManager
import android.provider.Settings.Secure.DOZE_DOUBLE_TAP_GESTURE
import android.provider.Settings.Secure.DOZE_TAP_SCREEN_GESTURE
import android.provider.Settings.Secure.DOUBLE_TAP_TO_WAKE
import android.testing.TestableLooper.RunWithLooper
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.dock.DockManager
import com.android.systemui.dump.DumpManager
import com.android.systemui.keyguard.domain.interactor.DozeInteractor
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.power.data.repository.FakePowerRepository
import com.android.systemui.power.domain.interactor.PowerInteractorFactory
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.phone.ScreenOffAnimationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.tuner.TunerService
import com.android.systemui.tuner.TunerService.Tunable
import com.android.systemui.util.mockito.eq
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.MockitoAnnotations
import org.mockito.Mockito.`when` as whenever

@RunWith(AndroidJUnit4::class)
@RunWithLooper(setAsMainLooper = true)
@SmallTest
class PulsingGestureListenerTest : SysuiTestCase() {
    @Mock
    private lateinit var dockManager: DockManager
    @Mock
    private lateinit var falsingManager: FalsingManager
    @Mock
    private lateinit var ambientDisplayConfiguration: AmbientDisplayConfiguration
    @Mock
    private lateinit var tunerService: TunerService
    @Mock
    private lateinit var dumpManager: DumpManager
    @Mock
    private lateinit var statusBarStateController: StatusBarStateController
    @Mock
    private lateinit var shadeLogger: ShadeLogger
    @Mock
    private lateinit var userTracker: UserTracker
    @Mock
    private lateinit var dozeInteractor: DozeInteractor
    @Mock
    private lateinit var screenOffAnimationController: ScreenOffAnimationController
    @Mock
    private lateinit var keyguardStateController: KeyguardStateController

    private lateinit var powerRepository: FakePowerRepository
    private lateinit var tunableCaptor: ArgumentCaptor<Tunable>
    private lateinit var underTest: PulsingGestureListener

    @Before
    fun setUp() {
        MockitoAnnotations.initMocks(this)

        powerRepository = FakePowerRepository()

        underTest = PulsingGestureListener(
                falsingManager,
                dockManager,
                PowerInteractorFactory.create(
                    repository = powerRepository,
                    statusBarStateController = statusBarStateController,
                    screenOffAnimationController = screenOffAnimationController,
                ).powerInteractor,
                ambientDisplayConfiguration,
                statusBarStateController,
                shadeLogger,
                dozeInteractor,
                keyguardStateController,
                userTracker,
                tunerService,
                dumpManager
        )
        whenever(dockManager.isDocked).thenReturn(false)
        whenever(screenOffAnimationController.allowWakeUpIfDozing()).thenReturn(true)
        whenever(keyguardStateController.isShowing).thenReturn(true)
    }

    @Test
    fun testGestureDetector_singleTapEnabled() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN tap is enabled, prox not covered
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isProximityNear).thenReturn(false)

        // GIVEN the falsing manager does NOT think the tap is a false tap
        whenever(falsingManager.isFalseTap(anyInt())).thenReturn(false)

        // WHEN there's a tap
        underTest.onSingleTapUp(upEv)

        // THEN wake up device if dozing
        assertThat(powerRepository.lastWakeWhy).isNotNull()
        assertThat(powerRepository.lastWakeReason).isEqualTo(PowerManager.WAKE_REASON_TAP)
    }

    @Test
    fun testGestureDetector_doubleTapEnabled() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN double tap is enabled, prox not covered
        whenever(ambientDisplayConfiguration.doubleTapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isProximityNear).thenReturn(false)

        // GIVEN the second touch is a tap
        whenever(falsingManager.isSimpleTap).thenReturn(true)

        // WHEN there's a double tap
        underTest.onDoubleTapEvent(upEv)

        // THEN wake up device if dozing
        assertThat(powerRepository.lastWakeWhy).isNotNull()
        assertThat(powerRepository.lastWakeReason).isEqualTo(PowerManager.WAKE_REASON_TAP)
    }

    @Test
    fun testGestureDetector_tapToWakeEnabled_wakesWhileDozing() {
        // PE: double tap to wake of the touchscreen, no doze tap sensor
        whenever(statusBarStateController.isDozing).thenReturn(true)
        updateSettings()
        updateTapToWake("1")
        whenever(falsingManager.isProximityNear).thenReturn(false)
        whenever(falsingManager.isSimpleTap).thenReturn(true)

        // WHEN there's a double tap
        underTest.onDoubleTapEvent(upEv)

        // THEN wake up device if dozing
        assertThat(powerRepository.lastWakeWhy).isNotNull()
        assertThat(powerRepository.lastWakeReason).isEqualTo(PowerManager.WAKE_REASON_TAP)
    }

    @Test
    fun testGestureDetector_tapToWakeDisabled_noWake() {
        whenever(statusBarStateController.isDozing).thenReturn(true)
        updateSettings()
        updateTapToWake("0")
        whenever(falsingManager.isProximityNear).thenReturn(false)
        whenever(falsingManager.isSimpleTap).thenReturn(true)

        // WHEN there's a double tap
        underTest.onDoubleTapEvent(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testGestureDetector_doubleTapEnabled_onDownEvent_noFalsingCheck() {
        // GIVEN tap is enabled
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)

        // WHEN there's a double tap on DOWN event
        underTest.onDoubleTapEvent(downEv)

        // THEN don't check the falsing manager, should only be checked on the UP event
        verify(falsingManager, never()).isFalseDoubleTap()
        verify(falsingManager, never()).isSimpleTap()
    }

    @Test
    fun testGestureDetector_singleTapEnabled_falsing() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN tap is enabled, prox not covered
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isProximityNear).thenReturn(false)

        // GIVEN the falsing manager thinks the tap is a false tap
        whenever(falsingManager.isFalseTap(anyInt())).thenReturn(true)

        // WHEN there's a tap
        underTest.onSingleTapUp(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testSingleTap_notDozing_noFalsingCheck() {
        whenever(statusBarStateController.isDozing).thenReturn(false)

        // GIVEN tap is enabled
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)
        // WHEN there's a tap
        underTest.onSingleTapUp(upEv)

        // THEN the falsing manager never gets a call (because the device wasn't dozing
        // during the tap)
        verify(falsingManager, never()).isFalseTap(anyInt())
    }

    @Test
    fun testDoubleTap_notDozing_noFalsingCheck() {
        whenever(statusBarStateController.isDozing).thenReturn(false)

        // GIVEN tap is enabled
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)
        // WHEN there's a tap
        underTest.onDoubleTapEvent(upEv)

        // THEN the falsing manager never gets a call (because the device wasn't dozing
        // during the tap)
        verify(falsingManager, never()).isFalseTap(anyInt())
    }

    @Test
    fun testGestureDetector_doubleTapEnabled_falsing() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN double tap is enabled, prox not covered
        whenever(ambientDisplayConfiguration.doubleTapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isProximityNear).thenReturn(false)

        // GIVEN the second touch is not a tap
        whenever(falsingManager.isSimpleTap).thenReturn(false)

        // WHEN there's a double tap ACTION_UP event
        underTest.onDoubleTapEvent(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testGestureDetector_singleTapEnabled_proxCovered() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN tap is enabled, not a false tap based on classifiers
        whenever(ambientDisplayConfiguration.tapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isFalseTap(anyInt())).thenReturn(false)

        // GIVEN prox is covered
        whenever(falsingManager.isProximityNear()).thenReturn(true)

        // WHEN there's a tap
        underTest.onSingleTapUp(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testGestureDetector_doubleTapEnabled_proxCovered() {
        whenever(statusBarStateController.isDozing).thenReturn(true)

        // GIVEN double tap is enabled, the second touch is a tap
        whenever(ambientDisplayConfiguration.doubleTapGestureEnabled(anyInt())).thenReturn(true)
        updateSettings()
        whenever(falsingManager.isSimpleTap).thenReturn(true)

        // GIVEN prox is covered
        whenever(falsingManager.isProximityNear()).thenReturn(true)

        // WHEN there's a tap
        underTest.onDoubleTapEvent(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testDoubleTap_wakesWithoutDoubleTapClassifier() {
        // PE: GestureDetector has matched the taps; DoubleTapClassifier's 32dp limit is not used
        whenever(statusBarStateController.isDozing).thenReturn(true)
        updateSettings()
        updateTapToWake("1")
        whenever(falsingManager.isProximityNear).thenReturn(false)
        whenever(falsingManager.isSimpleTap).thenReturn(true)

        // WHEN there's a double tap ACTION_UP event
        underTest.onDoubleTapEvent(upEv)

        // THEN wake up device, without asking DoubleTapClassifier
        assertThat(powerRepository.lastWakeReason).isEqualTo(PowerManager.WAKE_REASON_TAP)
        verify(falsingManager, never()).isFalseDoubleTap()
    }

    @Test
    fun testSingleTap_dozing_tapGestureDisabled_classifiedAsTap() {
        // PE: a tap that wakes nothing is not left unclassified (counted as false)
        whenever(statusBarStateController.isDozing).thenReturn(true)
        updateSettings()

        // WHEN there's a tap
        val handled = underTest.onSingleTapUp(upEv)

        // THEN it is classified as a tap, the device doesn't wake up
        assertThat(handled).isFalse()
        verify(falsingManager).isSimpleTap()
        verify(falsingManager, never()).isFalseTap(anyInt())
        assertThat(powerRepository.lastWakeWhy).isNull()
    }

    @Test
    fun testDoubleTap_keyguardNotShowingYet_wakesWithoutFalsingData() {
        // PE: the always-on display during the lock delay; touches are not collected for falsing
        whenever(statusBarStateController.isDozing).thenReturn(true)
        whenever(keyguardStateController.isShowing).thenReturn(false)
        updateSettings()
        updateTapToWake("1")
        whenever(falsingManager.isProximityNear).thenReturn(false)
        whenever(falsingManager.isSimpleTap).thenReturn(false)

        // WHEN there's a double tap ACTION_UP event
        underTest.onDoubleTapEvent(upEv)

        // THEN wake up device
        assertThat(powerRepository.lastWakeReason).isEqualTo(PowerManager.WAKE_REASON_TAP)
        verify(falsingManager, never()).isSimpleTap()
    }

    @Test
    fun testDoubleTap_keyguardNotShowingYet_proxCovered_noWake() {
        whenever(statusBarStateController.isDozing).thenReturn(true)
        whenever(keyguardStateController.isShowing).thenReturn(false)
        updateSettings()
        updateTapToWake("1")
        whenever(falsingManager.isProximityNear).thenReturn(true)

        // WHEN there's a double tap ACTION_UP event
        underTest.onDoubleTapEvent(upEv)

        // THEN the device doesn't wake up
        assertThat(powerRepository.lastWakeWhy).isNull()
        assertThat(powerRepository.lastWakeReason).isNull()
    }

    @Test
    fun testSingleTap_notDozing_notClassified() {
        whenever(statusBarStateController.isDozing).thenReturn(false)

        // WHEN there's a tap
        underTest.onSingleTapUp(upEv)

        // THEN the falsing manager never gets a call
        verify(falsingManager, never()).isSimpleTap()
    }

    fun updateSettings() {
        tunableCaptor = ArgumentCaptor.forClass(Tunable::class.java)
        verify(tunerService).addTunable(
                tunableCaptor.capture(),
                eq(DOZE_DOUBLE_TAP_GESTURE),
                eq(DOZE_TAP_SCREEN_GESTURE))
        tunableCaptor.value.onTuningChanged(DOZE_DOUBLE_TAP_GESTURE, "")
        tunableCaptor.value.onTuningChanged(DOZE_TAP_SCREEN_GESTURE, "")
    }

    private fun updateTapToWake(value: String?) {
        val tapToWakeCaptor = ArgumentCaptor.forClass(Tunable::class.java)
        verify(tunerService).addTunable(tapToWakeCaptor.capture(), eq(DOUBLE_TAP_TO_WAKE))
        tapToWakeCaptor.value.onTuningChanged(DOUBLE_TAP_TO_WAKE, value)
    }
}

private val downEv = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
private val upEv = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_UP, 0f, 0f, 0)
