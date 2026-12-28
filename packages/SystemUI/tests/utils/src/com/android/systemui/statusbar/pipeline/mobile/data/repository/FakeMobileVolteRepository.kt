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

package com.android.systemui.statusbar.pipeline.mobile.data.repository

import com.android.systemui.kosmos.Kosmos
import com.android.systemui.kosmos.Kosmos.Fixture
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** VoLTE state set by the test: no SIM has VoLTE and the icon is on until told otherwise. */
class FakeMobileVolteRepository : MobileVolteRepository {
    override val isIconEnabled = MutableStateFlow(true)

    private val volteActive = mutableMapOf<Int, MutableStateFlow<Boolean>>()

    fun setVolteActive(subId: Int, isActive: Boolean) {
        activeFlow(subId).value = isActive
    }

    override fun isVolteActive(subId: Int): Flow<Boolean> = activeFlow(subId)

    private fun activeFlow(subId: Int) = volteActive.getOrPut(subId) { MutableStateFlow(false) }
}

val Kosmos.fakeMobileVolteRepository: FakeMobileVolteRepository by Fixture {
    FakeMobileVolteRepository()
}

val Kosmos.mobileVolteRepository: MobileVolteRepository by Fixture { fakeMobileVolteRepository }
