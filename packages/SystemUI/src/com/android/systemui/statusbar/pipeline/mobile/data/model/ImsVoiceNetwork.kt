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

package com.android.systemui.statusbar.pipeline.mobile.data.model

import com.android.systemui.log.table.EnumDiffable

/** PE: the mobile network that carries the IMS voice calls of one SIM. */
enum class ImsVoiceNetwork : EnumDiffable<ImsVoiceNetwork> {
    /** No IMS voice over the mobile network: no IMS, or Wi-Fi calling only. */
    None,
    /** VoLTE: IMS voice over LTE, also while 5G non-standalone carries the data. */
    Lte,
    /** VoNR: IMS voice over 5G standalone. */
    Nr;

    override val columnName = "imsVoice"
    override val valueFetcher = { this.name }
}
