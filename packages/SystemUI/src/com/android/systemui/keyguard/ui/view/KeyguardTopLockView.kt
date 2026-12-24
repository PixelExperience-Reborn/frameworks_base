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

package com.android.systemui.keyguard.ui.view

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.AnimatedStateListDrawable
import android.graphics.drawable.AnimatedVectorDrawable
import android.util.AttributeSet
import android.util.StateSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import com.android.app.animation.Interpolators
import com.android.systemui.res.R

/**
 * The padlock at the top of the lock screen. It uses the same padlock drawables and open / close
 * animations as the device entry icon, closed while the device is locked and open once it can be
 * entered without the bouncer. While face unlock looks for a face the padlock breathes (its
 * opacity eases down and up), and it shakes sideways when the face is not recognized.
 */
class KeyguardTopLockView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : ImageView(context, attrs) {

    private val padlock = AnimatedStateListDrawable()
    private var unlocked: Boolean? = null
    private var breathing: ValueAnimator? = null
    private var breathingEnd: ValueAnimator? = null
    private var shake: Animator? = null

    init {
        // Keyframes first, transitions after. AnimatedStateListDrawable keeps its transitions as
        // children without a state set, and looks for the keyframe of a state among all its
        // children in order: a state that matches no keyframe would reach a transition and
        // crash (null state set). The wildcard keyframe, the last one, matches every state, as
        // in DeviceEntryIconView.
        padlock.addState(STATE_LOCKED, context.getDrawable(R.drawable.ic_lock)!!, R.id.locked)
        padlock.addState(STATE_UNLOCKED, context.getDrawable(R.drawable.ic_unlocked)!!, R.id.unlocked)
        padlock.addState(
            StateSet.WILD_CARD,
            context.getDrawable(R.color.transparent)!!,
            R.id.no_icon,
        )
        padlock.addTransition(
            R.id.locked,
            R.id.unlocked,
            context.getDrawable(R.drawable.lock_to_unlock) as AnimatedVectorDrawable,
            /* reversible */ false,
        )
        padlock.addTransition(
            R.id.unlocked,
            R.id.locked,
            context.getDrawable(R.drawable.unlocked_to_locked) as AnimatedVectorDrawable,
            /* reversible */ false,
        )
        setImageDrawable(padlock)
        scaleType = ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        // With the drawable set, this refreshes its state: the closed padlock, without animation.
        setUnlocked(unlocked = false, animate = false)
    }

    /** Shows the padlock open or closed, animating the change if [animate]. */
    fun setUnlocked(unlocked: Boolean, animate: Boolean) {
        if (this.unlocked == unlocked) return
        this.unlocked = unlocked
        setImageState(if (unlocked) STATE_UNLOCKED else STATE_LOCKED, /* merge */ true)
        if (!animate) padlock.jumpToCurrentState()
        if (unlocked) setScanning(false)
        contentDescription =
            context.getString(
                if (unlocked) R.string.accessibility_unlock_button
                else R.string.accessibility_lock_icon
            )
    }

    /** Starts or stops the breathing that shows face unlock looking for a face. */
    fun setScanning(scanning: Boolean) {
        if (scanning == (breathing != null)) return
        breathing?.cancel()
        breathing = null
        breathingEnd?.cancel()
        breathingEnd = null
        if (scanning) {
            breathing =
                ValueAnimator.ofInt(imageAlpha, BREATHING_MIN_ALPHA).apply {
                    duration = BREATHING_DURATION_MS
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = Interpolators.FAST_OUT_SLOW_IN
                    addUpdateListener { imageAlpha = it.animatedValue as Int }
                    start()
                }
        } else if (imageAlpha != OPAQUE) {
            breathingEnd =
                ValueAnimator.ofInt(imageAlpha, OPAQUE).apply {
                    duration = BREATHING_END_DURATION_MS
                    interpolator = Interpolators.FAST_OUT_SLOW_IN
                    addUpdateListener { imageAlpha = it.animatedValue as Int }
                    start()
                }
        }
    }

    /** Shakes the padlock sideways: the face was not recognized. */
    fun shake() {
        shake?.cancel()
        val distance = resources.getDimension(R.dimen.keyguard_top_lock_shake_distance)
        shake =
            ObjectAnimator.ofPropertyValuesHolder(
                    this,
                    PropertyValuesHolder.ofFloat(
                        View.TRANSLATION_X,
                        0f,
                        -distance,
                        distance,
                        -distance * 0.66f,
                        distance * 0.66f,
                        -distance * 0.33f,
                        distance * 0.33f,
                        0f,
                    ),
                )
                .apply {
                    duration = SHAKE_DURATION_MS
                    interpolator = Interpolators.LINEAR
                    start()
                }
    }

    /** Colors the padlock. */
    fun setIconColor(color: Int) {
        imageTintList = ColorStateList.valueOf(color)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        breathing?.cancel()
        breathing = null
        breathingEnd?.cancel()
        breathingEnd = null
        shake?.cancel()
        shake = null
        imageAlpha = OPAQUE
        translationX = 0f
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (unlocked == true) {
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK,
                    context.getString(R.string.accessibility_enter_hint),
                )
            )
        }
    }

    companion object {
        private val STATE_LOCKED = intArrayOf(android.R.attr.state_first)
        private val STATE_UNLOCKED = intArrayOf(android.R.attr.state_last)

        /**
         * Top of the padlock glyph within the drawable, as a fraction of the drawable's height:
         * the 46x65 padlock drawables leave room above the glyph for the shackle's movement.
         */
        const val GLYPH_TOP_FRACTION = 15f / 65f

        private const val OPAQUE = 255
        private const val BREATHING_MIN_ALPHA = 96
        private const val BREATHING_DURATION_MS = 700L
        private const val BREATHING_END_DURATION_MS = 200L
        private const val SHAKE_DURATION_MS = 450L
    }
}
