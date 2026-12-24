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

package com.android.systemui.keyguard.ui.binder

import androidx.core.view.isInvisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.systemui.keyguard.ui.view.KeyguardTopLockView
import com.android.systemui.keyguard.ui.viewmodel.KeyguardTopLockViewModel
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.plugins.FalsingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle

/** Binds the padlock at the top of the lock screen to its view model. */
object KeyguardTopLockViewBinder {
    private const val TAG = "KeyguardTopLockViewBinder"

    @JvmStatic
    fun bind(
        applicationScope: CoroutineScope,
        view: KeyguardTopLockView,
        viewModel: KeyguardTopLockViewModel,
        falsingManager: FalsingManager,
    ): DisposableHandle {
        var unlocked = false
        view.setOnClickListener {
            if (falsingManager.isFalseTap(FalsingManager.LOW_PENALTY)) return@setOnClickListener
            if (unlocked) {
                applicationScope.launch("$TAG#onUnlockedIconClicked") {
                    viewModel.onUnlockedIconClicked()
                }
            } else {
                viewModel.onLockedIconClicked()
            }
        }
        return view.repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                launch("$TAG#viewModel.isUnlocked") {
                    viewModel.isUnlocked.collect {
                        unlocked = it
                        // Animate only what can be seen: a padlock that opens while hidden (on
                        // the always-on display, say) is simply open when it shows.
                        view.setUnlocked(it, animate = view.isShown && view.alpha > 0f)
                    }
                }
                launch("$TAG#viewModel.alpha") {
                    viewModel.alpha.collect {
                        view.alpha = it
                        // Not tappable while faded out.
                        view.isInvisible = it == 0f
                    }
                }
                launch("$TAG#viewModel.isScanning") {
                    viewModel.isScanning.collect { view.setScanning(it) }
                }
                launch("$TAG#viewModel.faceNotRecognized") {
                    viewModel.faceNotRecognized.collect { if (view.isShown) view.shake() }
                }
                launch("$TAG#viewModel.color") {
                    viewModel.color.collect { view.setIconColor(it) }
                }
            }
        }
    }
}
