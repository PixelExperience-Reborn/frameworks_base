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

import android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WLAN
import android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WWAN
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_CROSS_SIM
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_LTE
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_NONE
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_NR
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.statusbar.pipeline.mobile.data.model.ImsVoiceNetwork
import com.android.systemui.statusbar.pipeline.mobile.data.repository.MobileVolteRepositoryImpl.Companion.cellularVoiceNetwork
import com.android.systemui.statusbar.pipeline.mobile.data.repository.MobileVolteRepositoryImpl.Companion.isEnabledIn
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class MobileVolteRepositoryImplTest : SysuiTestCase() {

    @Test
    fun cellularVoiceNetwork_lte_volte() {
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WWAN, REGISTRATION_TECH_LTE))
            .isEqualTo(ImsVoiceNetwork.Lte)
    }

    @Test
    fun cellularVoiceNetwork_nr_vonr() {
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WWAN, REGISTRATION_TECH_NR))
            .isEqualTo(ImsVoiceNetwork.Nr)
    }

    @Test
    fun cellularVoiceNetwork_wifiCalling_none() {
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WLAN, REGISTRATION_TECH_IWLAN))
            .isEqualTo(ImsVoiceNetwork.None)
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WLAN, REGISTRATION_TECH_LTE))
            .isEqualTo(ImsVoiceNetwork.None)
    }

    @Test
    fun cellularVoiceNetwork_otherTechnologies_none() {
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WWAN, REGISTRATION_TECH_CROSS_SIM))
            .isEqualTo(ImsVoiceNetwork.None)
        assertThat(cellularVoiceNetwork(TRANSPORT_TYPE_WWAN, REGISTRATION_TECH_NONE))
            .isEqualTo(ImsVoiceNetwork.None)
    }

    @Test
    fun isEnabledIn_hideList() {
        assertThat(isEnabledIn(null, enabledByDefault = true)).isTrue()
        assertThat(isEnabledIn(null, enabledByDefault = false)).isFalse()
        assertThat(isEnabledIn("", enabledByDefault = false)).isTrue()
        assertThat(isEnabledIn("rotate,headset", enabledByDefault = true)).isTrue()
        assertThat(isEnabledIn("rotate, volte", enabledByDefault = true)).isFalse()
    }
}
