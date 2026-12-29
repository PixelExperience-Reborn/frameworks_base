/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.biometrics.domain.interactor

import android.hardware.biometrics.AuthenticateOptions
import android.hardware.biometrics.IBiometricContextListener
import android.hardware.biometrics.IBiometricContextListener.FoldState
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.coroutines.collectLastValue
import com.android.systemui.deviceentry.domain.interactor.deviceUnlockedInteractor
import com.android.systemui.display.data.repository.DeviceStateRepository
import com.android.systemui.display.data.repository.fakeDeviceStateRepository
import com.android.systemui.flags.DisableSceneContainer
import com.android.systemui.flags.EnableSceneContainer
import com.android.systemui.keyguard.data.repository.FakeKeyguardTransitionRepository
import com.android.systemui.keyguard.data.repository.fakeKeyguardTransitionRepository
import com.android.systemui.keyguard.domain.interactor.biometricUnlockInteractor
import com.android.systemui.keyguard.domain.interactor.keyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.BiometricUnlockSource
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.keyguard.shared.model.TransitionState
import com.android.systemui.keyguard.shared.model.TransitionStep
import com.android.systemui.kosmos.testScope
import com.android.systemui.power.data.repository.fakePowerRepository
import com.android.systemui.power.domain.interactor.powerInteractor
import com.android.systemui.power.shared.model.ScreenPowerState
import com.android.systemui.scene.domain.interactor.sceneInteractor
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.statusbar.phone.BiometricUnlockController
import com.android.systemui.testKosmos
import com.android.systemui.user.data.repository.fakeUserRepository
import com.android.systemui.util.settings.data.repository.userAwareSecureSettingsRepository
import com.android.systemui.util.settings.fakeSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.junit.MockitoJUnit

@SmallTest
@RunWith(AndroidJUnit4::class)
class LogContextInteractorImplTest : SysuiTestCase() {
    @JvmField @Rule var mockitoRule = MockitoJUnit.rule()

    private val kosmos = testKosmos()
    private val testScope = kosmos.testScope
    private val deviceStateRepository = kosmos.fakeDeviceStateRepository
    private val udfpsOverlayInteractor = kosmos.udfpsOverlayInteractor
    private val keyguardTransitionRepository = kosmos.fakeKeyguardTransitionRepository
    private val powerRepository = kosmos.fakePowerRepository

    private lateinit var interactor: LogContextInteractorImpl

    @Before
    fun setup() {
        context.orCreateTestableResources.apply {
            addOverride(com.android.internal.R.bool.config_screen_off_udfps_enabled, true)
            addOverride(com.android.internal.R.bool.config_screen_off_udfps_default_on, false)
        }
        powerRepository.setScreenPowerState(ScreenPowerState.SCREEN_ON)
        interactor =
            LogContextInteractorImpl(
                applicationScope = testScope.backgroundScope,
                deviceStateRepository = deviceStateRepository,
                keyguardTransitionInteractor = kosmos.keyguardTransitionInteractor,
                udfpsOverlayInteractor = udfpsOverlayInteractor,
                sceneInteractor = { kosmos.sceneInteractor },
                powerInteractor = kosmos.powerInteractor,
                secureSettingsRepository = kosmos.userAwareSecureSettingsRepository,
                resources = context.resources,
            )
    }

    @Test
    fun isAodChanges() =
        testScope.runTest {
            val isAod = collectLastValue(interactor.isAod)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OFF)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DREAMING)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(isAod()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.ALTERNATE_BOUNCER)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.PRIMARY_BOUNCER)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.GONE)
            assertThat(isAod()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OCCLUDED)
            assertThat(isAod()).isFalse()
        }

    @Test
    fun isAwakeChanges() =
        testScope.runTest {
            val isAwake = collectLastValue(interactor.isAwake)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OFF)
            assertThat(isAwake()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            assertThat(isAwake()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DREAMING)
            assertThat(isAwake()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(isAwake()).isFalse()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.ALTERNATE_BOUNCER)
            assertThat(isAwake()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.PRIMARY_BOUNCER)
            assertThat(isAwake()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            assertThat(isAwake()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.GONE)
            assertThat(isAwake()).isTrue()

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OCCLUDED)
            assertThat(isAwake()).isTrue()
        }

    @Test
    @EnableSceneContainer
    fun displayStateChanges_withSceneContainer() =
        testScope.runTest {
            val displayState = collectLastValue(interactor.displayState)

            kosmos.sceneInteractor.snapToScene(Scenes.Lockscreen, "test")
            keyguardTransitionRepository.startTransitionTo(KeyguardState.OFF)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_NO_UI)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_AOD)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.ALTERNATE_BOUNCER)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_NO_UI)

            kosmos.sceneInteractor.snapToScene(Scenes.Dream, "test")
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_SCREENSAVER)

            kosmos.sceneInteractor.snapToScene(Scenes.Communal, "test")
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            kosmos.sceneInteractor.snapToScene(Scenes.Occluded, "test")
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            // Unlock the device.
            val isDeviceUnlocked by
                collectLastValue(
                    kosmos.deviceUnlockedInteractor.deviceUnlockStatus.map { it.isUnlocked }
                )
            kosmos.biometricUnlockInteractor.setBiometricUnlockState(
                unlockStateInt = BiometricUnlockController.MODE_DISMISS,
                biometricUnlockSource = BiometricUnlockSource.FINGERPRINT_SENSOR,
                userId = 0,
            )
            runCurrent()
            assertThat(isDeviceUnlocked).isTrue()
            kosmos.sceneInteractor.snapToScene(Scenes.Gone, "")

            keyguardTransitionRepository.startTransitionTo(KeyguardState.UNDEFINED)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_UNKNOWN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.UNDEFINED)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_UNKNOWN)

            // Relock the device
            kosmos.sceneInteractor.snapToScene(Scenes.Lockscreen, "")
            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_AOD)
        }

    @Test
    @DisableSceneContainer
    fun displayStateChanges_withoutSceneContainer() =
        testScope.runTest {
            val displayState = collectLastValue(interactor.displayState)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OFF)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_NO_UI)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_NO_UI)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DREAMING)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_SCREENSAVER)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_AOD)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.ALTERNATE_BOUNCER)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.PRIMARY_BOUNCER)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.GONE)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_UNKNOWN)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OCCLUDED)
            assertThat(displayState()).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)
        }

    @Test
    fun isHardwareIgnoringTouchesChanges() =
        testScope.runTest {
            val isHardwareIgnoringTouches by collectLastValue(interactor.isHardwareIgnoringTouches)
            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)

            udfpsOverlayInteractor.setHandleTouches(true)
            assertThat(isHardwareIgnoringTouches).isFalse()

            udfpsOverlayInteractor.setHandleTouches(false)
            assertThat(isHardwareIgnoringTouches).isTrue()
        }

    @Test
    fun isHardwareIgnoringTouches_screenOff_followsScreenOffUnlockSetting() =
        testScope.runTest {
            val isHardwareIgnoringTouches by collectLastValue(interactor.isHardwareIgnoringTouches)
            udfpsOverlayInteractor.setHandleTouches(false)

            // The display is dozing, but still on: a finger may unlock as with the AOD.
            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            assertThat(isHardwareIgnoringTouches).isFalse()

            // Fully off with "Unlock with screen off" off: the HAL must not unlock.
            powerRepository.setScreenPowerState(ScreenPowerState.SCREEN_OFF)
            assertThat(isHardwareIgnoringTouches).isTrue()

            setScreenOffUnlock(enabled = true)
            assertThat(isHardwareIgnoringTouches).isFalse()

            setScreenOffUnlock(enabled = false)
            assertThat(isHardwareIgnoringTouches).isTrue()

            // The always-on display turned off (e.g. in a pocket) is the same.
            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            assertThat(isHardwareIgnoringTouches).isTrue()

            powerRepository.setScreenPowerState(ScreenPowerState.SCREEN_TURNING_ON)
            assertThat(isHardwareIgnoringTouches).isFalse()

            // On the lock screen only the UDFPS overlay decides.
            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            assertThat(isHardwareIgnoringTouches).isTrue()
            udfpsOverlayInteractor.setHandleTouches(true)
            assertThat(isHardwareIgnoringTouches).isFalse()
        }

    @Test
    fun isHardwareIgnoringTouches_screenOff_unsetSettingUsesDefault() =
        testScope.runTest {
            context.orCreateTestableResources.addOverride(
                com.android.internal.R.bool.config_screen_off_udfps_default_on,
                true,
            )
            val underTest =
                LogContextInteractorImpl(
                    applicationScope = testScope.backgroundScope,
                    deviceStateRepository = deviceStateRepository,
                    keyguardTransitionInteractor = kosmos.keyguardTransitionInteractor,
                    udfpsOverlayInteractor = udfpsOverlayInteractor,
                    sceneInteractor = { kosmos.sceneInteractor },
                    powerInteractor = kosmos.powerInteractor,
                    secureSettingsRepository = kosmos.userAwareSecureSettingsRepository,
                    resources = context.resources,
                )
            val isHardwareIgnoringTouches by collectLastValue(underTest.isHardwareIgnoringTouches)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.DOZING)
            powerRepository.setScreenPowerState(ScreenPowerState.SCREEN_OFF)
            assertThat(isHardwareIgnoringTouches).isFalse()

            setScreenOffUnlock(enabled = false)
            assertThat(isHardwareIgnoringTouches).isTrue()
        }

    @Test
    fun isHardwareIgnoringTouches_screenOff_withoutScreenOffUnlockSupport() =
        testScope.runTest {
            context.orCreateTestableResources.addOverride(
                com.android.internal.R.bool.config_screen_off_udfps_enabled,
                false,
            )
            val underTest =
                LogContextInteractorImpl(
                    applicationScope = testScope.backgroundScope,
                    deviceStateRepository = deviceStateRepository,
                    keyguardTransitionInteractor = kosmos.keyguardTransitionInteractor,
                    udfpsOverlayInteractor = udfpsOverlayInteractor,
                    sceneInteractor = { kosmos.sceneInteractor },
                    powerInteractor = kosmos.powerInteractor,
                    secureSettingsRepository = kosmos.userAwareSecureSettingsRepository,
                    resources = context.resources,
                )
            val isHardwareIgnoringTouches by collectLastValue(underTest.isHardwareIgnoringTouches)
            setScreenOffUnlock(enabled = true)

            keyguardTransitionRepository.startTransitionTo(KeyguardState.OFF)
            powerRepository.setScreenPowerState(ScreenPowerState.SCREEN_OFF)
            assertThat(isHardwareIgnoringTouches).isTrue()
        }

    private fun setScreenOffUnlock(enabled: Boolean) {
        kosmos.fakeSettings.putIntForUser(
            Settings.Secure.SCREEN_OFF_UNLOCK_UDFPS_ENABLED,
            if (enabled) 1 else 0,
            kosmos.fakeUserRepository.getSelectedUserInfo().id,
        )
        testScope.runCurrent()
    }

    @Test
    fun foldStateChanges() =
        testScope.runTest {
            val foldState by collectLastValue(interactor.foldState)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.HALF_FOLDED)
            assertThat(foldState).isEqualTo(FoldState.HALF_OPENED)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.CONCURRENT_DISPLAY)
            assertThat(foldState).isEqualTo(FoldState.FULLY_OPENED)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.UNFOLDED)
            assertThat(foldState).isEqualTo(FoldState.FULLY_OPENED)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.FOLDED)
            assertThat(foldState).isEqualTo(FoldState.FULLY_CLOSED)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.REAR_DISPLAY)
            assertThat(foldState).isEqualTo(FoldState.FULLY_OPENED)

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.UNKNOWN)
            assertThat(foldState).isEqualTo(FoldState.UNKNOWN)
        }

    @Test
    fun contextSubscriberChanges() =
        testScope.runTest {
            deviceStateRepository.emit(DeviceStateRepository.DeviceState.FOLDED)
            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)

            var folded: Int? = null
            var displayState: Int? = null
            var ignoreTouches: Boolean? = null
            val job =
                interactor.addBiometricContextListener(
                    object : IBiometricContextListener.Stub() {
                        override fun onFoldChanged(foldState: Int) {
                            folded = foldState
                        }

                        override fun onDisplayStateChanged(newDisplayState: Int) {
                            displayState = newDisplayState
                        }

                        override fun onHardwareIgnoreTouchesChanged(newIgnoreTouches: Boolean) {
                            ignoreTouches = newIgnoreTouches
                        }
                    }
                )
            runCurrent()

            assertThat(folded).isEqualTo(FoldState.FULLY_CLOSED)
            assertThat(displayState).isEqualTo(AuthenticateOptions.DISPLAY_STATE_AOD)
            assertThat(ignoreTouches).isFalse()

            deviceStateRepository.emit(DeviceStateRepository.DeviceState.HALF_FOLDED)
            keyguardTransitionRepository.startTransitionTo(KeyguardState.LOCKSCREEN)
            runCurrent()

            assertThat(folded).isEqualTo(FoldState.HALF_OPENED)
            assertThat(displayState).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)

            udfpsOverlayInteractor.setHandleTouches(false)
            runCurrent()

            assertThat(ignoreTouches).isTrue()

            job.cancel()

            // stale updates should be ignored
            deviceStateRepository.emit(DeviceStateRepository.DeviceState.UNFOLDED)
            keyguardTransitionRepository.startTransitionTo(KeyguardState.AOD)
            runCurrent()

            assertThat(folded).isEqualTo(FoldState.HALF_OPENED)
            assertThat(displayState).isEqualTo(AuthenticateOptions.DISPLAY_STATE_LOCKSCREEN)
        }
}

private suspend fun FakeKeyguardTransitionRepository.startTransitionTo(newState: KeyguardState) =
    sendTransitionStep(TransitionStep(to = newState, transitionState = TransitionState.STARTED))
