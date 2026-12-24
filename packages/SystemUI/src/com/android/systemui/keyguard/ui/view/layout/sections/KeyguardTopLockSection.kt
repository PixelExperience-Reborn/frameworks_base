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

package com.android.systemui.keyguard.ui.view.layout.sections

import android.content.Context
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.binder.KeyguardTopLockViewBinder
import com.android.systemui.keyguard.ui.view.KeyguardTopLockView
import com.android.systemui.keyguard.ui.viewmodel.KeyguardTopLockViewModel
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.statusbar.ui.SystemBarUtilsProxy
import dagger.Lazy
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle

/**
 * The padlock at the top of the lock screen, centered under the status bar, on devices that set
 * config_keyguardLockIconOnTop. Elsewhere this section adds nothing.
 */
class KeyguardTopLockSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    @Application private val applicationScope: CoroutineScope,
    private val viewModel: Lazy<KeyguardTopLockViewModel>,
    private val falsingManager: Lazy<FalsingManager>,
    private val systemBarUtils: SystemBarUtilsProxy,
) : KeyguardSection() {
    private val viewId = R.id.keyguard_top_lock_icon_view
    private val isEnabled = context.resources.getBoolean(R.bool.config_keyguardLockIconOnTop)
    private var disposableHandle: DisposableHandle? = null

    override fun addViews(constraintLayout: ConstraintLayout) {
        if (!isEnabled) return
        constraintLayout.addView(KeyguardTopLockView(context).apply { id = viewId })
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        if (!isEnabled) return
        constraintLayout.findViewById<KeyguardTopLockView?>(viewId)?.let {
            disposableHandle?.dispose()
            disposableHandle =
                KeyguardTopLockViewBinder.bind(
                    applicationScope,
                    it,
                    viewModel.get(),
                    falsingManager.get(),
                )
        }
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        if (!isEnabled) return
        val res = context.resources
        val width = res.getDimensionPixelSize(R.dimen.keyguard_top_lock_icon_width)
        val height = res.getDimensionPixelSize(R.dimen.keyguard_top_lock_icon_height)
        // Put the top of the padlock glyph (not of its drawable, which leaves room above the
        // glyph for the shackle) a small gap below the status bar, measured as the clocks
        // measure it (KeyguardClockViewModel).
        val glyphTop =
            systemBarUtils.getStatusBarHeaderHeightKeyguard() +
                res.getDimensionPixelSize(R.dimen.keyguard_top_lock_glyph_margin_top)
        val topMargin =
            max(0, glyphTop - (height * KeyguardTopLockView.GLYPH_TOP_FRACTION).roundToInt())
        constraintSet.apply {
            constrainWidth(viewId, width)
            constrainHeight(viewId, height)
            connect(viewId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            connect(viewId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            connect(viewId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, topMargin)
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        if (!isEnabled) return
        disposableHandle?.dispose()
        disposableHandle = null
        constraintLayout.removeView(viewId)
    }
}
