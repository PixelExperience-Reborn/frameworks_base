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

package com.android.systemui.keyguard

import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.broadcast.BroadcastDispatcher
import com.google.common.truth.Truth.assertThat
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeTimeIndicationTest : SysuiTestCase() {

    private lateinit var defaultZone: TimeZone
    private lateinit var underTest: HomeTimeIndication

    @Before
    fun setUp() {
        defaultZone = TimeZone.getDefault()
        underTest = HomeTimeIndication(context, mock<BroadcastDispatcher>(), { it.run() }, {})
    }

    @After
    fun tearDown() {
        underTest.stop()
        TimeZone.setDefault(defaultZone)
        Settings.Global.putString(context.contentResolver, Settings.Global.HOME_TIME_ZONE_ID, null)
    }

    @Test
    fun noHomeTimeZone_noMessage() {
        startAt(here = "Asia/Tokyo", home = null)

        assertThat(underTest.getMessage(NOW)).isNull()
    }

    @Test
    fun homeTimeZoneWithTheSameTime_noMessage() {
        startAt(here = "Europe/Moscow", home = "Europe/Moscow")

        assertThat(underTest.getMessage(NOW)).isNull()
    }

    @Test
    fun unknownHomeTimeZone_noMessage() {
        startAt(here = "Asia/Tokyo", home = "Not/AZone")

        assertThat(underTest.getMessage(NOW)).isNull()
    }

    @Test
    fun homeTimeZoneWithAnotherTime_showHomeTimeAndPlace() {
        startAt(here = "Asia/Tokyo", home = "Europe/Moscow")

        val message = underTest.getMessage(NOW)?.toString()

        assertThat(message).isNotNull()
        assertThat(message).containsMatch("15:00|3:00")
        assertThat(message).contains("Moscow")
    }

    @Test
    fun anotherDayAtHome_showTheDay() {
        // 2026-12-22 02:00 here, Monday 2026-12-21 15:00 at home.
        startAt(here = "Pacific/Kiritimati", home = "Europe/Moscow")

        assertThat(underTest.getMessage(NOW)?.toString()).contains("Mon")
    }

    private fun startAt(here: String, home: String?) {
        TimeZone.setDefault(TimeZone.getTimeZone(here))
        Settings.Global.putString(context.contentResolver, Settings.Global.HOME_TIME_ZONE_ID, home)
        underTest.start()
    }

    private companion object {
        // 2026-12-21 12:00 UTC.
        const val NOW = 1_797_854_400_000L
    }
}
