/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.accessibility.hearingaid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.os.UserHandle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.MainThread
import com.android.settingslib.Utils
import com.android.settingslib.bluetooth.BluetoothUtils
import com.android.settingslib.bluetooth.CachedBluetoothDevice
import com.android.systemui.CoreStartable
import com.android.systemui.Flags
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.bluetooth.data.repository.BluetoothRepository
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Monitor hearing devices status and show notifications. */
@SysUISingleton
class HearingDeviceNotification
@Inject
constructor(
    private val context: Context,
    private val bluetoothRepository: BluetoothRepository,
    private val broadcastDispatcher: BroadcastDispatcher,
    private val notificationManager: NotificationManager,
    private val dismissController: HearingDeviceNotificationDismissController,
    @Main private val mainExecutor: Executor,
    @Application private val applicationScope: CoroutineScope,
    private val audioManager: AudioManager,
) : CoreStartable, CachedBluetoothDevice.Callback {

    private val trackedDevices = mutableSetOf<CachedBluetoothDevice>()

    override fun start() {
        if (!Flags.hearingDeviceStatusNotification()) {
            Log.d(TAG, "Hearing device status notification flag is disabled, not starting.")
            return
        }
        createNotificationChannel()

        applicationScope.launch {
            val dismissalFlow =
                broadcastDispatcher
                    .broadcastFlow(
                        IntentFilter(ACTION_DISMISS_NOTIFICATION),
                        UserHandle.ALL,
                        Context.RECEIVER_NOT_EXPORTED,
                    ) { intent, _ ->
                        intent
                    }
                    .onEach { intent ->
                        intent.getStringExtra(KEY_BLUETOOTH_ADDRESS)?.let {
                            dismissController.dismissNotification(it)
                        }
                    }

            // The card shows the volume of the hearing device and has buttons for it.
            val controlFlow =
                broadcastDispatcher
                    .broadcastFlow(
                        IntentFilter().apply {
                            addAction(ACTION_VOLUME_DOWN)
                            addAction(ACTION_VOLUME_UP)
                            addAction(ACTION_TOGGLE_MUTE)
                        },
                        UserHandle.ALL,
                        Context.RECEIVER_NOT_EXPORTED,
                    ) { intent, _ ->
                        intent
                    }
                    .onEach { intent -> onControl(intent.action) }
            // Media volume changes only matter while the card is shown.
            val volumeFlow =
                broadcastDispatcher
                    .broadcastFlow(
                        IntentFilter().apply {
                            addAction(AudioManager.VOLUME_CHANGED_ACTION)
                            addAction(AudioManager.STREAM_MUTE_CHANGED_ACTION)
                        }
                    ) { intent, _ ->
                        intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1)
                    }
                    .filter { stream ->
                        stream == AudioManager.STREAM_MUSIC && trackedDevices.isNotEmpty()
                    }

            merge(dismissalFlow, controlFlow, volumeFlow, bluetoothRepository.connectedDevices)
                .collect { checkConnectedDevices(bluetoothRepository.connectedDevices.value) }
        }
    }

    override fun onDeviceAttributesChanged() {
        checkConnectedDevices(bluetoothRepository.connectedDevices.value)
    }

    @MainThread
    private fun checkConnectedDevices(devices: List<CachedBluetoothDevice>) {
        val targetDevice = findTargetHearingDevice(devices)
        if (targetDevice != null) {
            updateTrackedDevices(targetDevice)
            updateNotification(targetDevice)
        } else {
            clearTrackedDevices()
            cancelNotification()
        }
    }

    private fun findTargetHearingDevice(
        devices: List<CachedBluetoothDevice>
    ): CachedBluetoothDevice? {
        val hearingDevices = devices.filter { it.isHearingDevice }
        // Prefer the active device, otherwise take the first connected hearing device.
        return hearingDevices.firstOrNull {
            it.isActiveDevice(BluetoothProfile.HEARING_AID) ||
                it.isActiveDevice(BluetoothProfile.LE_AUDIO)
        } ?: hearingDevices.firstOrNull()
    }

    private fun updateTrackedDevices(targetDevice: CachedBluetoothDevice) {
        val currentDevices = buildSet {
            add(targetDevice)
            targetDevice.subDevice?.let { add(it) }
            addAll(targetDevice.memberDevice)
        }
        val devicesToRemove = trackedDevices - currentDevices
        val devicesToAdd = currentDevices - trackedDevices
        devicesToRemove.forEach { device ->
            device.unregisterCallback(this)
            trackedDevices.remove(device)
            dismissController.removeDevice(device.address)
        }
        devicesToAdd.forEach { device ->
            device.registerCallback(mainExecutor, this)
            trackedDevices.add(device)
        }
    }

    private fun clearTrackedDevices() {
        trackedDevices.forEach { it.unregisterCallback(this) }
        trackedDevices.clear()
        dismissController.reset()
    }

    private fun updateNotification(device: CachedBluetoothDevice) {
        if (
            isValidHearingDevice(device) &&
                dismissController.updateAndCheckNotification(device.address, device.batteryLevel)
        ) {
            postNotification(device)
        } else {
            cancelNotification()
        }
    }

    private fun isValidHearingDevice(device: CachedBluetoothDevice): Boolean {
        return device.isConnected &&
            device.batteryLevel != BluetoothDevice.BATTERY_LEVEL_UNKNOWN &&
            !isFastPairDevice(device)
    }

    private fun postNotification(device: CachedBluetoothDevice) {
        val title = device.name
        val summary =
            context.getString(
                R.string.pe_hearing_device_card_summary,
                getBatteryMessage(device),
                getStatusMessage(device),
            )
        val builder =
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(com.android.internal.R.drawable.ic_bt_hearing_aid)
                .setContentTitle(title)
                .setContentText(summary)
                .setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(buildCard(device, title, summary, expanded = false))
                .setCustomBigContentView(buildCard(device, title, summary, expanded = true))
                // Hearing device use is health information: the lock screen shows the card in
                // full unless the user hides sensitive notification content.
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_SYSTEM)
                .setOnlyAlertOnce(true)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(false)
                .setOngoing(true)
                .setAutoCancel(false)
                .setDeleteIntent(getDeletePendingIntent(device))
                .addExtras(
                    Bundle().apply {
                        putString(
                            Notification.EXTRA_SUBSTITUTE_APP_NAME,
                            context.getString(com.android.internal.R.string.android_system_label),
                        )
                    }
                )

        getDeviceDetailsPendingIntent(device)?.let { builder.setContentIntent(it) }

        val notification =
            builder.build().apply {
                flags = flags or (Notification.FLAG_NO_CLEAR or Notification.FLAG_ONGOING_EVENT)
            }
        notificationManager.notify(TAG, NOTIFICATION_ID, notification)
    }

    /**
     * The card: the device name, the battery of each side and its status, then, while the hearing
     * device plays the audio, its volume with a mute button and the settings, quieter and louder
     * buttons. The volume is that of the media stream, which the hearing device follows while it
     * is the active audio device (ASHA and LE Audio volume control).
     */
    private fun buildCard(
        device: CachedBluetoothDevice,
        title: String,
        summary: String,
        expanded: Boolean,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.pe_hearing_device_card)
        views.setTextViewText(R.id.pe_hearing_device_card_title, title)
        views.setTextViewText(R.id.pe_hearing_device_card_summary, summary)

        val controls = expanded && isActiveHearingDevice(device)
        val controlsVisibility = if (controls) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.pe_hearing_device_card_volume, controlsVisibility)
        views.setViewVisibility(R.id.pe_hearing_device_card_buttons, controlsVisibility)
        if (!controls) return views

        val stream = AudioManager.STREAM_MUSIC
        val min = audioManager.getStreamMinVolume(stream)
        val max = audioManager.getStreamMaxVolume(stream)
        val muted = audioManager.isStreamMute(stream)
        val level = if (muted) min else audioManager.getStreamVolume(stream)
        views.setProgressBar(R.id.pe_hearing_device_card_level, max - min, level - min, false)
        views.setImageViewResource(
            R.id.pe_hearing_device_card_mute,
            if (muted) R.drawable.ic_volume_off else com.android.internal.R.drawable.ic_audio_vol,
        )
        val muteLabel =
            if (muted) R.string.pe_hearing_device_card_unmute
            else R.string.pe_hearing_device_card_mute
        views.setContentDescription(R.id.pe_hearing_device_card_mute, context.getString(muteLabel))
        mapOf(
                R.id.pe_hearing_device_card_mute to ACTION_TOGGLE_MUTE,
                R.id.pe_hearing_device_card_down to ACTION_VOLUME_DOWN,
                R.id.pe_hearing_device_card_up to ACTION_VOLUME_UP,
            )
            .forEach { (id, action) -> views.setOnClickPendingIntent(id, controlIntent(action)) }
        getDeviceDetailsPendingIntent(device)?.let {
            views.setOnClickPendingIntent(R.id.pe_hearing_device_card_settings, it)
        }
        return views
    }

    private fun isActiveHearingDevice(device: CachedBluetoothDevice): Boolean =
        device.isActiveDevice(BluetoothProfile.HEARING_AID) ||
            device.isActiveDevice(BluetoothProfile.LE_AUDIO)

    private fun controlIntent(action: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            action.hashCode(),
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** A button of the card; the volume change broadcast then updates the card. */
    private fun onControl(action: String?) {
        val device = findTargetHearingDevice(bluetoothRepository.connectedDevices.value)
        // Only while the hearing device plays the audio: the media volume is its volume then.
        if (device == null || !isActiveHearingDevice(device)) return
        val direction =
            when (action) {
                ACTION_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                ACTION_VOLUME_UP -> AudioManager.ADJUST_RAISE
                ACTION_TOGGLE_MUTE -> AudioManager.ADJUST_TOGGLE_MUTE
                else -> return
            }
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
    }

    private fun cancelNotification() {
        notificationManager.cancel(TAG, NOTIFICATION_ID)
    }

    private fun createNotificationChannel() {
        val channel =
            NotificationChannel(
                    CHANNEL_ID,
                    context.getString(
                        R.string.accessibility_hearing_device_notification_channel_name
                    ),
                    NotificationManager.IMPORTANCE_HIGH,
                )
                .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE }
        // NotificationManager.createNotificationChannel will only create a new channel if it's not
        // already present. Repeated calls with the same CHANNEL_ID are ignored.
        notificationManager.createNotificationChannel(channel)
    }

    private fun getDeviceDetailsPendingIntent(device: CachedBluetoothDevice): PendingIntent? {
        val intent =
            Intent(ACTION_BLUETOOTH_DEVICE_DETAILS).apply {
                putExtra(
                    EXTRA_SHOW_FRAGMENT_ARGUMENTS,
                    Bundle().apply { putString(KEY_BLUETOOTH_ADDRESS, device.address) },
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

        return PendingIntent.getActivityAsUser(
            context,
            device.address.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            null,
            UserHandle.CURRENT,
        )
    }

    private fun getDeletePendingIntent(device: CachedBluetoothDevice): PendingIntent {
        val intent =
            Intent(ACTION_DISMISS_NOTIFICATION).apply {
                setPackage(context.packageName)
                putExtra(KEY_BLUETOOTH_ADDRESS, device.address)
            }
        return PendingIntent.getBroadcast(
            context,
            device.address.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun getBatteryMessage(device: CachedBluetoothDevice): String {
        device.batteryLevelsInfo?.let { info ->
            val leftLevel = info.leftBatteryLevel
            val rightLevel = info.rightBatteryLevel
            val isLeftValid = leftLevel != BluetoothDevice.BATTERY_LEVEL_UNKNOWN
            val isRightValid = rightLevel != BluetoothDevice.BATTERY_LEVEL_UNKNOWN

            when {
                isLeftValid && isRightValid ->
                    return context.getString(
                        R.string.accessibility_hearing_device_left_right_battery_level,
                        Utils.formatPercentage(leftLevel),
                        Utils.formatPercentage(rightLevel),
                    )
                isLeftValid ->
                    return context.getString(
                        R.string.accessibility_hearing_device_left_battery_level,
                        Utils.formatPercentage(leftLevel),
                    )
                isRightValid ->
                    return context.getString(
                        R.string.accessibility_hearing_device_right_battery_level,
                        Utils.formatPercentage(rightLevel),
                    )
            }
        }

        // Fallback to single battery level if no valid left/right levels
        return context.getString(
            R.string.accessibility_hearing_device_battery_level,
            Utils.formatPercentage(device.batteryLevel),
        )
    }

    private fun getStatusMessage(device: CachedBluetoothDevice): String {
        return if (isActiveHearingDevice(device)) {
            context.getString(R.string.quick_settings_hearing_devices_connected)
        } else {
            context.getString(R.string.quick_settings_bluetooth_device_connected)
        }
    }

    private fun isFastPairDevice(device: CachedBluetoothDevice): Boolean {
        return BluetoothUtils.getBooleanMetaData(
            device.device,
            BluetoothDevice.METADATA_IS_UNTETHERED_HEADSET,
        )
    }

    companion object {
        private const val TAG = "HearingDeviceNotification"
        private const val CHANNEL_ID = "hearing_device_status"
        private const val NOTIFICATION_ID = 101
        private const val EXTRA_SHOW_FRAGMENT_ARGUMENTS = ":settings:show_fragment_args"
        private const val ACTION_BLUETOOTH_DEVICE_DETAILS =
            "com.android.settings.BLUETOOTH_DEVICE_DETAIL_SETTINGS"
        private const val KEY_BLUETOOTH_ADDRESS = "device_address"
        private const val ACTION_DISMISS_NOTIFICATION =
            "com.android.systemui.accessibility.hearingaid.DISMISS_NOTIFICATION"
        private const val ACTION_VOLUME_DOWN =
            "com.android.systemui.accessibility.hearingaid.VOLUME_DOWN"
        private const val ACTION_VOLUME_UP =
            "com.android.systemui.accessibility.hearingaid.VOLUME_UP"
        private const val ACTION_TOGGLE_MUTE =
            "com.android.systemui.accessibility.hearingaid.TOGGLE_MUTE"
    }
}
