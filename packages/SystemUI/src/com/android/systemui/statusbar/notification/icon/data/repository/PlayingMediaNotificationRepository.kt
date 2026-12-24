/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.notification.icon.data.repository

import android.app.Notification
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.icon.domain.interactor.ActiveNotificationIconModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The media notifications whose players are playing, for the status bar.
 *
 * While the media controls show players in the shade, media notifications never reach the
 * notification list (the media coordinator filters them out), so the status bar would never show
 * their icons. The media coordinator reports them here once their icons are inflated; this follows
 * the playback state of each one's media session and keeps the icons of those playing, newest
 * first.
 *
 * Main thread only: the notification pipeline calls in on it, and the sessions call back on it.
 */
@SysUISingleton
class PlayingMediaNotificationRepository
@Inject
constructor(@Application private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val players = LinkedHashMap<String, Player>()
    private val _icons = MutableStateFlow<List<ActiveNotificationIconModel>>(emptyList())

    /** The icons of the media notifications that are playing, newest first. */
    val icons: StateFlow<List<ActiveNotificationIconModel>> = _icons.asStateFlow()

    /** A media notification, whose icons are inflated, was added or updated. */
    fun onMediaEntryChanged(entry: NotificationEntry) {
        val token =
            entry.sbn.notification.extras.getParcelable(
                Notification.EXTRA_MEDIA_SESSION,
                MediaSession.Token::class.java,
            )
        val player = players[entry.key]
        if (player == null || player.token != token) {
            player?.release()
            players[entry.key] = Player(entry, token)
        } else {
            player.entry = entry
        }
        publish()
    }

    /** A media notification was removed, or is no longer a media notification. */
    fun onMediaEntryRemoved(key: String) {
        players.remove(key)?.let {
            it.release()
            publish()
        }
    }

    private fun publish() {
        _icons.value =
            players.values.filter { it.playing }.mapNotNull { it.iconModel() }.asReversed()
    }

    private inner class Player(var entry: NotificationEntry, val token: MediaSession.Token?) :
        MediaController.Callback() {
        private val controller = token?.let { MediaController(context, it) }

        var playing = false
            private set

        init {
            controller?.let {
                it.registerCallback(this, mainHandler)
                playing = it.playbackState.isPlaying()
            }
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            setPlaying(state.isPlaying())
        }

        override fun onSessionDestroyed() {
            setPlaying(false)
        }

        private fun setPlaying(now: Boolean) {
            if (playing != now) {
                playing = now
                // A callback may arrive after the notification went away.
                if (players[entry.key] === this) {
                    publish()
                }
            }
        }

        fun release() {
            controller?.unregisterCallback(this)
        }

        fun iconModel(): ActiveNotificationIconModel? {
            val icons = entry.icons
            val statusBarIcon = icons.statusBarIcon?.sourceIcon ?: return null
            return ActiveNotificationIconModel(
                notifKey = entry.key,
                groupKey = entry.sbn.groupKey,
                shelfIcon = icons.shelfIcon?.sourceIcon,
                statusBarIcon = statusBarIcon,
                aodIcon = icons.aodIcon?.sourceIcon,
                isAmbient = false,
            )
        }
    }

    private fun PlaybackState?.isPlaying() = this?.isActive == true
}
