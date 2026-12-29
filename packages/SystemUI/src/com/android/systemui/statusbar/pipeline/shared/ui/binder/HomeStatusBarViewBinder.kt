/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.systemui.statusbar.pipeline.shared.ui.binder

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.app.animation.Interpolators
import com.android.systemui.clock.ClockModernization
import com.android.systemui.display.dagger.SystemUIDisplaySubcomponent.PerDisplaySingleton
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.statusbar.chips.mediaprojection.domain.model.MediaProjectionStopDialogModel
import com.android.systemui.statusbar.events.shared.model.SystemEventAnimationState
import com.android.systemui.statusbar.events.shared.model.SystemEventAnimationState.AnimatingIn
import com.android.systemui.statusbar.events.shared.model.SystemEventAnimationState.AnimatingOut
import com.android.systemui.statusbar.events.shared.model.SystemEventAnimationState.RunningChipAnim
import com.android.systemui.statusbar.pipeline.shared.ui.model.VisibilityModel
import com.android.systemui.statusbar.pipeline.shared.ui.viewmodel.HomeStatusBarViewModel
import com.android.systemui.statusbar.policy.Clock
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

/**
 * Interface to assist with binding the [CollapsedStatusBarFragment] to [HomeStatusBarViewModel].
 * Used only to enable easy testing of [CollapsedStatusBarFragment].
 */
interface HomeStatusBarViewBinder {
    /**
     * Binds the view to the view-model. [listener] will be notified whenever an event that may
     * change the status bar visibility occurs.
     *
     * If non-null, chip animations control the animation of the system icon area to support the
     * chip animations.
     */
    fun bind(
        displayId: Int,
        view: View,
        viewModel: HomeStatusBarViewModel,
        systemEventChipAnimateIn: ((View) -> Unit)?,
        systemEventChipAnimateOut: ((View) -> Unit)?,
        listener: StatusBarVisibilityChangeListener?,
    )
}

@PerDisplaySingleton
class HomeStatusBarViewBinderImpl @Inject constructor() : HomeStatusBarViewBinder {
    override fun bind(
        displayId: Int,
        view: View,
        viewModel: HomeStatusBarViewModel,
        systemEventChipAnimateIn: ((View) -> Unit)?,
        systemEventChipAnimateOut: ((View) -> Unit)?,
        listener: StatusBarVisibilityChangeListener?,
    ) {
        // Set some top-level views to gone before we get started
        val systemInfoView = view.requireViewById<View>(R.id.status_bar_end_side_content)
        val clockView = view.requireViewById<Clock>(R.id.clock)
        val clockRoom = ClockRoom(clockView)
        val notificationIconsArea = view.requireViewById<View>(R.id.notificationIcons)

        // GONE because this shouldn't take space in the layout
        systemInfoView.hideInitially()
        clockView.hideInitially()
        notificationIconsArea.hideInitially()

        view.repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                listener?.let { listener ->
                    launch {
                        viewModel.isTransitioningFromLockscreenToOccluded.collect {
                            listener.onStatusBarVisibilityMaybeChanged()
                        }
                    }
                }

                listener?.let { listener ->
                    launch {
                        viewModel.transitionFromLockscreenToDreamStartedEvent.collect {
                            listener.onTransitionFromLockscreenToDreamStarted()
                        }
                    }
                }

                val lightsOutView: View = view.requireViewById(R.id.notification_lights_out)
                launch {
                    viewModel.areNotificationsLightsOut.collect { show ->
                        animateLightsOutView(lightsOutView, show)
                    }
                }

                if (com.android.media.projection.flags.Flags.showStopDialogPostCallEnd()) {
                    launch {
                        viewModel.mediaProjectionStopDialogDueToCallEndedState.collect { stopDialog
                            ->
                            if (stopDialog is MediaProjectionStopDialogModel.Shown) {
                                stopDialog.createAndShowDialog()
                            }
                        }
                    }
                }

                if (SceneContainerFlag.isEnabled) {
                    listener?.let { listener ->
                        launch {
                            viewModel.isHomeStatusBarAllowed.collect {
                                listener.onIsHomeStatusBarAllowedBySceneChanged(it)
                            }
                        }
                    }
                }

                // TODO(b/393445203): figure out the best story for this stub view. This crashes
                // if we move it up to the top of [bind]
                val operatorNameView = view.requireViewById<View>(R.id.operator_name_frame)
                operatorNameView.isVisible = false

                StatusBarOperatorNameViewBinder.bind(
                    operatorNameView,
                    viewModel.operatorNameViewModel,
                    viewModel.areaTint,
                )
                launch {
                    viewModel.shouldShowOperatorNameView.collect { operatorNameView.isVisible = it }
                }

                if (!ClockModernization.isEnabled) {
                    launch { viewModel.isClockVisible.collect { clockView.adjustVisibility(it) } }
                    launch { viewModel.clockRoom.collect { clockRoom.adjust(it) } }
                }

                launch {
                    viewModel.isNotificationIconContainerVisible.collect {
                        notificationIconsArea.adjustVisibility(it)
                    }
                }

                launch {
                    viewModel.systemInfoCombinedVis.collect { (baseVis, animState) ->
                        // Broadly speaking, the baseVis controls the view.visibility, and
                        // the animation state uses only alpha to achieve its effect. This
                        // means that we can always modify the visibility, and if we're
                        // animating we can use the animState to handle it. If we are not
                        // animating, then we can use the baseVis default animation
                        if (animState.isAnimatingChip()) {
                            // Just apply the visibility of the view, but don't animate
                            systemInfoView.visibility = baseVis.visibility
                            // Now apply the animation state, with its animator
                            when (animState) {
                                AnimatingIn -> {
                                    systemEventChipAnimateIn?.invoke(systemInfoView)
                                }
                                AnimatingOut -> {
                                    systemEventChipAnimateOut?.invoke(systemInfoView)
                                }
                                else -> {
                                    // Nothing to do here
                                }
                            }
                        } else {
                            systemInfoView.adjustVisibility(baseVis)
                        }
                    }
                }
            }
        }
    }

    private fun SystemEventAnimationState.isAnimatingChip() =
        when (this) {
            AnimatingIn,
            AnimatingOut,
            RunningChipAnim -> true
            else -> false
        }

    private fun animateLightsOutView(view: View, visible: Boolean) {
        view.animate().cancel()

        val alpha = if (visible) 1f else 0f
        val duration = if (visible) 750L else 250L
        val visibility = if (visible) View.VISIBLE else View.GONE

        if (visible) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
        }

        view
            .animate()
            .alpha(alpha)
            .setDuration(duration)
            .setListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.alpha = alpha
                        view.visibility = visibility
                        // Unset the listener, otherwise this may persist for
                        // another view property animation
                        view.animate().setListener(null)
                    }
                }
            )
            .start()
    }

    private fun View.adjustVisibility(model: VisibilityModel) {
        if (model.visibility == View.VISIBLE) {
            this.show(model.shouldAnimateChange)
        } else {
            this.hide(model.visibility, model.shouldAnimateChange)
        }
    }

    /**
     * Hide the view for initialization, but skip if it's already hidden and does not cancel
     * animations.
     */
    private fun View.hideInitially(state: Int = View.INVISIBLE) {
        if (visibility == View.INVISIBLE || visibility == View.GONE) {
            return
        }
        alpha = 0f
        visibility = state
    }

    /**
     * PixelExperience-Reborn: the room of the status bar clock (see
     * [HomeStatusBarViewModel.clockRoom]). The clock gives its room up by its width, from full to
     * none and back, so what follows it (activity chips, notification icons) slides to the start of
     * the status bar and back with it. The clock stays laid out, zero wide, so the views that read
     * its bounds (the room left to the chips, the sampling of the wallpaper under the status bar)
     * keep a true place.
     */
    private class ClockRoom(private val clock: Clock) {
        private var animator: ValueAnimator? = null
        private var target = 1f

        fun adjust(model: VisibilityModel) {
            val fraction = if (model.visibility == View.VISIBLE) 1f else 0f
            if (fraction == target && (animator != null || clock.widthFraction == fraction)) {
                return
            }
            target = fraction
            animator?.cancel()
            animator = null

            val start = clock.widthFraction
            if (start == fraction) return
            // Animate only what can be seen: a status bar that is hidden changes at once
            val shown = (clock.parent as? View)?.isShown == true && clock.isLaidOut
            if (!model.shouldAnimateChange || !shown) {
                clock.widthFraction = fraction
                return
            }
            animator =
                ValueAnimator.ofFloat(start, fraction).apply {
                    duration = (ROOM_DURATION * abs(fraction - start)).roundToLong()
                    interpolator = Interpolators.EMPHASIZED
                    // When it goes, the clock starts to fade before what follows slides over it
                    startDelay = if (fraction < start) ROOM_GIVE_UP_DELAY else 0L
                    addUpdateListener { clock.widthFraction = it.animatedValue as Float }
                    addListener(
                        object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                if (animator === animation) animator = null
                            }
                        }
                    )
                    start()
                }
        }
    }

    // See CollapsedStatusBarFragment#hide.
    private fun View.hide(state: Int = View.INVISIBLE, shouldAnimateChange: Boolean) {
        animate().cancel()

        if (
            (visibility == View.INVISIBLE && state == View.INVISIBLE) ||
                (visibility == View.GONE && state == View.GONE)
        ) {
            return
        }
        val isAlreadyHidden = visibility == View.INVISIBLE || visibility == View.GONE
        if (!shouldAnimateChange || isAlreadyHidden) {
            alpha = 0f
            visibility = state
            return
        }

        animate()
            .alpha(0f)
            .setDuration(FADE_OUT_DURATION.toLong())
            .setStartDelay(0)
            .setInterpolator(Interpolators.ALPHA_OUT)
            .withEndAction { visibility = state }
    }

    // See CollapsedStatusBarFragment#show.
    private fun View.show(shouldAnimateChange: Boolean) {
        animate().cancel()
        if (visibility == View.VISIBLE && alpha >= 1f) {
            return
        }
        visibility = View.VISIBLE
        if (!shouldAnimateChange) {
            alpha = 1f
            return
        }
        animate()
            .alpha(1f)
            .setDuration(FADE_IN_DURATION.toLong())
            .setInterpolator(Interpolators.ALPHA_IN)
            .setStartDelay(FADE_IN_DELAY.toLong())
            // We need to clean up any pending end action from animateHide if we call both hide and
            // show in the same frame before the animation actually gets started.
            // cancel() doesn't really remove the end action.
            .withEndAction(null)

        // TODO(b/364360986): Synchronize the motion with the Keyguard fading if necessary.
    }

    companion object {
        /** Animation durations for status bar. Used to be defined in the fragment */
        const val FADE_IN_DURATION = 320
        const val FADE_OUT_DURATION = 160
        const val FADE_IN_DELAY = 50

        /** PixelExperience-Reborn: the clock gives up or takes back its room (see [ClockRoom]) */
        const val ROOM_DURATION = 350L
        const val ROOM_GIVE_UP_DELAY = 50L
    }
}

/** Listener for various events that may affect the status bar's visibility. */
interface StatusBarVisibilityChangeListener {
    /**
     * Called when the status bar visibility might have changed due to the device moving to a
     * different state.
     */
    fun onStatusBarVisibilityMaybeChanged()

    /** Called when a transition from lockscreen to dream has started. */
    fun onTransitionFromLockscreenToDreamStarted()

    /**
     * Called when the scene state has changed such that the home status bar is newly allowed or no
     * longer allowed. See [HomeStatusBarViewModel.isHomeStatusBarAllowed].
     */
    fun onIsHomeStatusBarAllowedBySceneChanged(isHomeStatusBarAllowedByScene: Boolean)
}
