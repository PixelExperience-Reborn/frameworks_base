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

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.AccessNetworkConstants
import android.telephony.SubscriptionManager
import android.telephony.ims.ImsException
import android.telephony.ims.ImsManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.ImsRegistrationAttributes
import android.telephony.ims.ImsStateCallback
import android.telephony.ims.RegistrationManager
import android.telephony.ims.feature.MmTelFeature.MmTelCapabilities
import android.telephony.ims.stub.ImsRegistrationImplBase
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.statusbar.pipeline.mobile.data.model.ImsVoiceNetwork
import com.android.systemui.statusbar.phone.ui.StatusBarIconController
import com.android.systemui.tuner.TunerService
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * IMS voice (VoLTE or VoNR) of each SIM, and whether the user wants its icon in the status bar.
 *
 * The icon is turned off from Settings > Status bar icons, which puts [SLOT] into
 * [StatusBarIconController.ICON_HIDE_LIST] like every other system icon.
 */
interface MobileVolteRepository {
    /** False while [SLOT] is in the status bar icon hide list. */
    val isIconEnabled: StateFlow<Boolean>

    /**
     * The mobile network [subId] places its calls over IMS on: LTE (VoLTE) or NR (VoNR) while IMS
     * is registered there with the MmTel voice capability available, [ImsVoiceNetwork.None]
     * otherwise, Wi-Fi calling included. Emits [ImsVoiceNetwork.None] at once.
     */
    fun imsVoiceNetwork(subId: Int): Flow<ImsVoiceNetwork>

    companion object {
        /** The slot name Settings writes into the hide list. */
        const val SLOT = "volte"
    }
}

@SysUISingleton
class MobileVolteRepositoryImpl
@Inject
constructor(
    private val context: Context,
    tunerService: TunerService,
    @Background private val bgExecutor: DelayableExecutor,
    @Application scope: CoroutineScope,
) : MobileVolteRepository {

    private val enabledByDefault: Boolean =
        MobileVolteRepository.SLOT !in
            context.resources.getStringArray(R.array.config_statusBarIconsToExclude)

    override val isIconEnabled: StateFlow<Boolean> =
        conflatedCallbackFlow {
                val tunable =
                    object : TunerService.Tunable {
                        override fun onTuningChanged(key: String, newHideList: String?) {
                            if (key != StatusBarIconController.ICON_HIDE_LIST) {
                                return
                            }
                            trySend(isEnabledIn(newHideList, enabledByDefault))
                        }
                    }
                tunerService.addTunable(tunable, StatusBarIconController.ICON_HIDE_LIST)

                awaitClose { tunerService.removeTunable(tunable) }
            }
            .stateIn(scope, SharingStarted.WhileSubscribed(), enabledByDefault)

    @SuppressLint("MissingPermission") // SystemUI holds READ_PRIVILEGED_PHONE_STATE.
    override fun imsVoiceNetwork(subId: Int): Flow<ImsVoiceNetwork> {
        if (!SubscriptionManager.isValidSubscriptionId(subId)) {
            return flowOf(ImsVoiceNetwork.None)
        }
        val imsManager =
            context.getSystemService(ImsManager::class.java) ?: return flowOf(ImsVoiceNetwork.None)
        return conflatedCallbackFlow {
                trySend(ImsVoiceNetwork.None)
                val tracker =
                    ImsVoiceTracker(imsManager.getImsMmTelManager(subId), subId, bgExecutor) {
                        trySend(it)
                    }
                bgExecutor.execute(tracker::start)

                awaitClose { bgExecutor.execute(tracker::stop) }
            }
            .distinctUntilChanged()
    }

    companion object {
        /** Whether [MobileVolteRepository.SLOT] is shown for this hide list setting. */
        @VisibleForTesting
        internal fun isEnabledIn(hideList: String?, enabledByDefault: Boolean): Boolean =
            hideList?.split(",")?.none { it.trim() == MobileVolteRepository.SLOT }
                ?: enabledByDefault

        /** The mobile network of an IMS registration: LTE (VoLTE) or NR (VoNR), never Wi-Fi. */
        @VisibleForTesting
        internal fun cellularVoiceNetwork(transportType: Int, technology: Int): ImsVoiceNetwork =
            when {
                transportType != AccessNetworkConstants.TRANSPORT_TYPE_WWAN -> ImsVoiceNetwork.None
                technology == ImsRegistrationImplBase.REGISTRATION_TECH_LTE -> ImsVoiceNetwork.Lte
                technology == ImsRegistrationImplBase.REGISTRATION_TECH_NR -> ImsVoiceNetwork.Nr
                else -> ImsVoiceNetwork.None
            }
    }
}

/**
 * Follows the IMS service of one subscription. Every method and callback runs on [executor], a
 * single background thread, so the fields need no locking.
 */
@SuppressLint("MissingPermission")
private class ImsVoiceTracker(
    private val mmTel: ImsMmTelManager,
    private val subId: Int,
    private val executor: DelayableExecutor,
    private val onChanged: (ImsVoiceNetwork) -> Unit,
) {
    private var stopped = false
    private var listeningToService = false
    private var listeningToFeature = false
    private var registeredOver = ImsVoiceNetwork.None
    private var voiceCapable = false
    private var cancelRetry: Runnable? = null

    private val stateCallback =
        object : ImsStateCallback() {
            override fun onAvailable() {
                listenToFeature()
            }

            override fun onUnavailable(reason: Int) {
                stopListeningToFeature()
            }

            override fun onError() {
                // The phone process restarted and dropped this callback: listen again shortly.
                listeningToService = false
                stopListeningToFeature()
                retryLater()
            }
        }

    private val registrationCallback =
        object : RegistrationManager.RegistrationCallback() {
            override fun onRegistered(attributes: ImsRegistrationAttributes) {
                registeredOver =
                    MobileVolteRepositoryImpl.cellularVoiceNetwork(
                        attributes.transportType,
                        attributes.registrationTechnology,
                    )
                publish()
            }

            override fun onRegistering(attributes: ImsRegistrationAttributes) {
                registeredOver = ImsVoiceNetwork.None
                publish()
            }

            override fun onUnregistered(info: ImsReasonInfo) {
                registeredOver = ImsVoiceNetwork.None
                publish()
            }
        }

    private val capabilityCallback =
        object : ImsMmTelManager.CapabilityCallback() {
            override fun onCapabilitiesStatusChanged(capabilities: MmTelCapabilities) {
                voiceCapable = capabilities.isCapable(MmTelCapabilities.CAPABILITY_TYPE_VOICE)
                publish()
            }
        }

    fun start() {
        listenToService()
    }

    fun stop() {
        stopped = true
        cancelRetry?.run()
        cancelRetry = null
        stopListeningToFeature()
        if (listeningToService) {
            listeningToService = false
            try {
                mmTel.unregisterImsStateCallback(stateCallback)
            } catch (e: RuntimeException) {
                Log.w(TAG, "sub $subId: unregisterImsStateCallback failed", e)
            }
        }
    }

    private fun listenToService() {
        if (stopped || listeningToService) {
            return
        }
        try {
            mmTel.registerImsStateCallback(executor, stateCallback)
            listeningToService = true
        } catch (e: ImsException) {
            // Only a phone process that is not up yet is worth waiting for; a subscription
            // without IMS support simply has no VoLTE.
            if (e.code == ImsException.CODE_ERROR_SERVICE_UNAVAILABLE) {
                retryLater()
            } else {
                Log.i(TAG, "sub $subId: no IMS state (${e.code})")
            }
        }
    }

    private fun listenToFeature() {
        if (stopped || listeningToFeature) {
            return
        }
        try {
            mmTel.registerImsRegistrationCallback(executor, registrationCallback)
        } catch (e: ImsException) {
            Log.w(TAG, "sub $subId: registration callback not registered (${e.code})")
            return
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "sub $subId: subscription is no longer active", e)
            return
        }
        try {
            mmTel.registerMmTelCapabilityCallback(executor, capabilityCallback)
        } catch (e: Exception) {
            // ImsException, or IllegalArgumentException for a subscription that just went away.
            Log.w(TAG, "sub $subId: capability callback not registered", e)
            unregisterQuietly { mmTel.unregisterImsRegistrationCallback(registrationCallback) }
            return
        }
        listeningToFeature = true
    }

    private fun stopListeningToFeature() {
        if (listeningToFeature) {
            listeningToFeature = false
            unregisterQuietly { mmTel.unregisterImsRegistrationCallback(registrationCallback) }
            unregisterQuietly { mmTel.unregisterMmTelCapabilityCallback(capabilityCallback) }
        }
        registeredOver = ImsVoiceNetwork.None
        voiceCapable = false
        publish()
    }

    private fun retryLater() {
        if (stopped || cancelRetry != null) {
            return
        }
        cancelRetry =
            executor.executeDelayed(
                {
                    cancelRetry = null
                    listenToService()
                },
                RETRY_DELAY_MS,
            )
    }

    private inline fun unregisterQuietly(unregister: () -> Unit) {
        try {
            unregister()
        } catch (e: RuntimeException) {
            // The phone process is gone and its side of the callback with it.
            Log.w(TAG, "sub $subId: unregister failed", e)
        }
    }

    private fun publish() {
        onChanged(if (voiceCapable) registeredOver else ImsVoiceNetwork.None)
    }

    private companion object {
        const val TAG = "MobileVolteRepo"
        const val RETRY_DELAY_MS = 5_000L
    }
}
