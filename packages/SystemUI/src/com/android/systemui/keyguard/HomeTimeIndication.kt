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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.icu.text.TimeZoneNames
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateFormat
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.res.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor

/**
 * The time at home for the lock screen while the user is away: "Home 14:05 · Moscow".
 *
 * The home time zone is the one the user picks in Settings > System > Date & time > Home time zone
 * ([Settings.Global.HOME_TIME_ZONE_ID]). The message is there only while that zone shows another
 * time than the device's own zone, and names the day when it is another day at home.
 * [onMessageChange] runs on the main thread whenever the message may change: every minute, when the
 * time, the time zone, the locale or the home time zone changes.
 */
class HomeTimeIndication(
    private val context: Context,
    private val broadcastDispatcher: BroadcastDispatcher,
    private val mainExecutor: Executor,
    private val onMessageChange: Runnable,
) {
    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onMessageChange.run()
            }
        }

    private val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                homeZoneId = readHomeZoneId()
                onMessageChange.run()
            }
        }

    private var homeZoneId: String? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        homeZoneId = readHomeZoneId()
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.HOME_TIME_ZONE_ID),
            /* notifyForDescendants= */ false,
            observer,
        )
        broadcastDispatcher.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_LOCALE_CHANGED)
            },
            mainExecutor,
        )
    }

    fun stop() {
        if (!started) return
        started = false
        context.contentResolver.unregisterContentObserver(observer)
        broadcastDispatcher.unregisterReceiver(receiver)
    }

    /** The message, or null while no home time zone is set or it shows the time of this place. */
    fun getMessage(): CharSequence? = getMessage(System.currentTimeMillis())

    fun getMessage(nowMillis: Long): CharSequence? {
        val id = homeZoneId ?: return null
        val home = TimeZone.getTimeZone(id)
        // An unknown ID gives GMT: not a home time zone the user picked.
        if (home.id != id) return null
        val here = TimeZone.getDefault()
        if (home.getOffset(nowMillis) == here.getOffset(nowMillis)) return null

        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val skeleton =
            (if (isSameDay(home, here, nowMillis)) "" else "EEE") +
                (if (DateFormat.is24HourFormat(context)) "Hm" else "hma")
        val time =
            SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
                .apply { timeZone = home }
                .format(Date(nowMillis))
        return context.getString(R.string.pe_home_time_indication, time, placeName(home, locale))
    }

    private fun readHomeZoneId(): String? =
        Settings.Global.getString(context.contentResolver, Settings.Global.HOME_TIME_ZONE_ID)
            ?.takeUnless { TextUtils.isEmpty(it) }

    private fun isSameDay(home: TimeZone, here: TimeZone, nowMillis: Long): Boolean {
        val atHome = Calendar.getInstance(home).apply { timeInMillis = nowMillis }
        val atHere = Calendar.getInstance(here).apply { timeInMillis = nowMillis }
        return atHome.get(Calendar.YEAR) == atHere.get(Calendar.YEAR) &&
            atHome.get(Calendar.DAY_OF_YEAR) == atHere.get(Calendar.DAY_OF_YEAR)
    }

    /** The city of the zone ("Moscow"), or its name when it has none ("GMT+03:00"). */
    private fun placeName(zone: TimeZone, locale: Locale): String {
        val canonical = android.icu.util.TimeZone.getCanonicalID(zone.id) ?: zone.id
        return TimeZoneNames.getInstance(locale).getExemplarLocationName(canonical)
            ?: zone.getDisplayName(zone.inDaylightTime(Date()), TimeZone.LONG, locale)
    }
}
