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

package com.android.systemui.keyguard.ui.viewmodel

import android.content.Context
import com.android.settingslib.Utils
import com.android.systemui.common.ui.domain.interactor.ConfigurationInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryBiometricSettingsInteractor
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryFaceAuthInteractor
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryFaceAuthStatusInteractor
import com.android.systemui.deviceentry.shared.model.FailedFaceAuthenticationStatus
import com.android.systemui.keyguard.domain.interactor.KeyguardTopLockInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Models the padlock at the top of the lock screen (see [KeyguardTopLockInteractor]): closed while
 * the device is locked, open once it can be entered without the bouncer (face unlock, trust
 * agents). It breathes while face unlock looks for a face and shakes when the face is not
 * recognized. It shows only on the lock screen itself: not on the always-on display, the bouncer
 * or over apps.
 *
 * As the face unlock view of the stock firmware, it is part of face unlock: it shows only while
 * face unlock can enter the device, that is with a face enrolled and face unlock on for the lock
 * screen, while the user is not asked for the PIN, pattern or password (after a restart, for
 * example) and face unlock is not locked out after failed attempts. Without face unlock the lock
 * screen has no padlock, as in the stock firmware.
 */
@SysUISingleton
class KeyguardTopLockViewModel
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    @ShadeDisplayAware configurationInteractor: ConfigurationInteractor,
    keyguardTopLockInteractor: KeyguardTopLockInteractor,
    transitionInteractor: KeyguardTransitionInteractor,
    private val deviceEntryIconViewModel: DeviceEntryIconViewModel,
    private val faceAuthInteractor: DeviceEntryFaceAuthInteractor,
    faceAuthStatusInteractor: DeviceEntryFaceAuthStatusInteractor,
    biometricSettingsInteractor: DeviceEntryBiometricSettingsInteractor,
) {
    /** Whether the padlock shows at the top of the lock screen at all. */
    val isEnabled: Boolean = keyguardTopLockInteractor.isEnabled

    /** Whether the padlock is open: the device can be entered without the bouncer. */
    val isUnlocked: Flow<Boolean> = deviceEntryIconViewModel.isUnlocked.distinctUntilChanged()

    /** Whether face unlock can enter the device now, which the padlock is part of. */
    private val isFaceUnlockAvailable: Flow<Boolean> =
        combine(
                biometricSettingsInteractor.faceAuthCurrentlyAllowed,
                faceAuthInteractor.isLockedOut,
            ) { allowed, lockedOut ->
                allowed && !lockedOut
            }
            .distinctUntilChanged()

    /**
     * Opacity of the padlock: shown on the lock screen while face unlock is available, hidden
     * everywhere else.
     */
    val alpha: Flow<Float> =
        combine(
                transitionInteractor.transitionValue(KeyguardState.LOCKSCREEN),
                isFaceUnlockAvailable,
            ) { lockscreen, faceUnlockAvailable ->
                if (faceUnlockAvailable) lockscreen else 0f
            }
            .distinctUntilChanged()

    /** Whether face unlock is looking for a face while the padlock is still closed. */
    val isScanning: Flow<Boolean> =
        combine(faceAuthStatusInteractor.isAuthRunning, isUnlocked) { running, unlocked ->
                running && !unlocked
            }
            .distinctUntilChanged()

    /** Emits each time face unlock saw a face but did not recognize it. */
    val faceNotRecognized: Flow<Unit> =
        faceAuthInteractor.authenticationStatus
            .filterIsInstance<FailedFaceAuthenticationStatus>()
            .map {}

    /** Color of the padlock: the lock screen text color for the current wallpaper. */
    val color: Flow<Int> =
        configurationInteractor.onAnyConfigurationChange
            .map { iconColor() }
            .onStart { emit(iconColor()) }
            .distinctUntilChanged()

    /** The open padlock was tapped: enter the device, as a tap on the unlocked icon does. */
    suspend fun onUnlockedIconClicked() {
        deviceEntryIconViewModel.onUserInteraction()
    }

    /** The closed padlock was tapped: look for a face again, as a tap on the lock screen does. */
    fun onLockedIconClicked() {
        faceAuthInteractor.onNotificationPanelClicked()
    }

    private fun iconColor(): Int = Utils.getColorAttrDefaultColor(context, R.attr.wallpaperTextColor)
}
