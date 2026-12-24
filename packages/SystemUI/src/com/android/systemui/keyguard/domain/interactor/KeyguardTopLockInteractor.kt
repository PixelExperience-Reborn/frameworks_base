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

package com.android.systemui.keyguard.domain.interactor

import android.content.res.Resources
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.res.R
import javax.inject.Inject

/**
 * Where the lock screen shows its padlock: at the top, centered under the status bar, on devices
 * that set [R.bool.config_keyguardLockIconOnTop], or at the device entry spot near the bottom of
 * the screen (the default).
 */
@SysUISingleton
class KeyguardTopLockInteractor @Inject constructor(@Main resources: Resources) {
    /** Whether the padlock shows at the top of the lock screen. */
    val isEnabled: Boolean = resources.getBoolean(R.bool.config_keyguardLockIconOnTop)
}
