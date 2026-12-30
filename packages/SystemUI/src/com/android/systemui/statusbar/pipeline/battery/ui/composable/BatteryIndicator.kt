/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.pipeline.battery.ui.composable

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.fastForEach
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryFrame
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryGlyph
import com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryIndicatorColors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PixelExperience: where the parts of the indicator are, counted from its start side, on a canvas
 * as high as the battery ([BatteryFrame.innerHeight]). In this order: the [mark], the ring, the
 * [percent]. Every part is as high as the icons next to it: the ring takes the whole height, the
 * digits and the bolt are 12 high, like Wi-Fi.
 *
 * @param mark charging, battery saver and so on. It is beside the ring and the digits, never over
 *   them, so they stay whole
 * @param percent digits to write with a percent sign; empty for none
 * @param startPadding empty space before the first part
 */
@Immutable
data class BatteryIndicatorSpec(
    val mark: BatteryGlyph?,
    val hasRing: Boolean,
    val percent: List<BatteryGlyph>,
    val startPadding: Float = 0f,
) {
    val markWidth: Float = if (mark != null) mark.width * mark.markScale.width else 0f

    val ringStart: Float =
        startPadding + if (hasRing && mark != null) markWidth + MARK_TO_RING else 0f

    val percentStart: Float =
        when {
            hasRing -> ringStart + RING_DIAMETER + RING_TO_PERCENT
            mark != null -> startPadding + markWidth + MARK_TO_PERCENT
            else -> startPadding
        }

    val percentWidth: Float =
        percent.widthWithGaps() * PERCENT_DIGIT_SCALE.width + DIGITS_TO_SIGN + SIGN_WIDTH

    val width: Float =
        when {
            percent.isNotEmpty() -> percentStart + percentWidth
            hasRing -> ringStart + RING_DIAMETER
            else -> startPadding + markWidth
        }
}

/**
 * PixelExperience: every look of the battery level other than the battery itself: a ring, with or
 * without the level in digits, or the digits alone. It is colored in the same states as the
 * battery, see [BatteryIndicatorColors].
 *
 * Like the battery, it is as wide as it has to be for its height. The only valid way to use it is
 * by setting `Modifier.height()` and using `Modifier.wrapContentWidth()` together.
 *
 * @param ringLevelProvider the level shown by the ring, 0 to 100; null if there is none to show
 * @param ringGlyphs digits to write inside of the ring; empty for none
 */
@Composable
fun BatteryIndicator(
    spec: BatteryIndicatorSpec,
    ringLevelProvider: () -> Float?,
    ringGlyphs: List<BatteryGlyph>,
    colorsProvider: () -> BatteryIndicatorColors,
    modifier: Modifier,
    contentDescription: String? = null,
) {
    val semantics =
        if (contentDescription != null) {
            Modifier.semantics {
                this.contentDescription = contentDescription
                role = Role.Image
            }
        } else {
            Modifier
        }

    Canvas(
        modifier =
            modifier.then(semantics).layout { measurable, constraints ->
                // Scale the whole canvas to the given height, like the battery
                val height = constraints.maxHeight
                val width = (spec.width * height / BatteryFrame.innerHeight).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(width, height) { placeable.place(0, 0) }
            }
    ) {
        val colors = colorsProvider()
        val rtl = layoutDirection == LayoutDirection.Rtl
        // Left side of a part. In RTL only the order of the parts is mirrored, not what they show
        fun left(start: Float, width: Float) = if (rtl) spec.width - start - width else start

        withTransform({
            val scale = size.height / BatteryFrame.innerHeight
            scale(scale, scale, pivot = Offset.Zero)
            // Every part is centered vertically
            translate(top = BatteryFrame.innerHeight / 2f)
        }) {
            if (spec.mark != null) {
                drawGlyph(
                    glyph = spec.mark,
                    left = left(spec.startPadding, spec.markWidth),
                    scale = spec.mark.markScale,
                    color = colors.mark,
                )
            }
            if (spec.hasRing) {
                val center = left(spec.ringStart, RING_DIAMETER) + RING_DIAMETER / 2f
                drawRing(center, ringLevelProvider(), colors)
                drawRingGlyphs(center, ringGlyphs, colors.content)
            }
            if (spec.percent.isNotEmpty()) {
                drawPercent(
                    left = left(spec.percentStart, spec.percentWidth),
                    glyphs = spec.percent,
                    color = colors.content,
                )
            }
        }
    }
}

/**
 * PixelExperience: the level in digits after the battery, and the space between the two. It has no
 * content description: the one of the battery already tells the level.
 */
@Composable
fun BatteryPercent(
    glyphs: List<BatteryGlyph>,
    colorsProvider: () -> BatteryIndicatorColors,
    modifier: Modifier = Modifier,
) {
    val spec =
        remember(glyphs) {
            BatteryIndicatorSpec(
                mark = null,
                hasRing = false,
                percent = glyphs,
                startPadding = BATTERY_TO_PERCENT,
            )
        }
    BatteryIndicator(
        spec = spec,
        ringLevelProvider = { null },
        ringGlyphs = emptyList(),
        colorsProvider = colorsProvider,
        modifier = modifier,
    )
}

/** The part for the level starts at the top and goes clockwise, over a full ring */
private fun DrawScope.drawRing(center: Float, level: Float?, colors: BatteryIndicatorColors) {
    val radius = (RING_DIAMETER - RING_STROKE) / 2f
    drawCircle(
        color = colors.ringTrack,
        radius = radius,
        center = Offset(center, 0f),
        style = Stroke(RING_STROKE),
    )
    if (level != null && level > 0f) {
        drawArc(
            color = colors.ring,
            startAngle = -90f,
            sweepAngle = 360f * min(level / 100f, 1f),
            useCenter = false,
            topLeft = Offset(center - radius, -radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(RING_STROKE, cap = StrokeCap.Round),
        )
    }
}

/** Digits inside of the ring: narrow enough for the space inside, and a bit bolder for it */
private fun DrawScope.drawRingGlyphs(center: Float, glyphs: List<BatteryGlyph>, color: Color) {
    if (glyphs.isEmpty()) return
    val threeDigits = glyphs.size > 2
    val width = glyphs.widthWithGaps()
    val scale =
        if (threeDigits) {
            Size(RING_THREE_DIGITS_WIDTH / width, RING_THREE_DIGITS_SCALE_Y)
        } else {
            Size(min(RING_DIGITS_MAX_SCALE_X, RING_DIGITS_WIDTH / width), RING_DIGITS_SCALE_Y)
        }
    drawGlyphs(glyphs, left = center - width * scale.width / 2f, scale, color, RING_DIGITS_STROKE)
}

/** The digits and a small percent sign on their base line */
private fun DrawScope.drawPercent(left: Float, glyphs: List<BatteryGlyph>, color: Color) {
    drawGlyphs(glyphs, left, PERCENT_DIGIT_SCALE, color)

    val signLeft = left + glyphs.widthWithGaps() * PERCENT_DIGIT_SCALE.width + DIGITS_TO_SIGN
    val top = SIGN_BASE_LINE - SIGN_HEIGHT
    // From the edge of the sign to the center of a circle, and to the end of the line
    val circleInset = SIGN_CIRCLE_RADIUS + SIGN_STROKE / 2f
    val lineInset = SIGN_STROKE
    val stroke = Stroke(SIGN_STROKE)
    drawCircle(
        color = color,
        radius = SIGN_CIRCLE_RADIUS,
        center = Offset(signLeft + circleInset, top + circleInset),
        style = stroke,
    )
    drawCircle(
        color = color,
        radius = SIGN_CIRCLE_RADIUS,
        center = Offset(signLeft + SIGN_WIDTH - circleInset, SIGN_BASE_LINE - circleInset),
        style = stroke,
    )
    drawLine(
        color = color,
        start = Offset(signLeft + SIGN_WIDTH - lineInset, top + SIGN_STROKE / 2f),
        end = Offset(signLeft + lineInset, SIGN_BASE_LINE - SIGN_STROKE / 2f),
        strokeWidth = SIGN_STROKE,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawGlyphs(
    glyphs: List<BatteryGlyph>,
    left: Float,
    scale: Size,
    color: Color,
    extraStroke: Float = 0f,
) {
    var x = left
    glyphs.fastForEach { glyph ->
        drawGlyph(glyph, x, scale, color, extraStroke)
        x += (glyph.width + GLYPH_GAP) * scale.width
    }
}

/** @param extraStroke makes the glyph bolder: width of a line along its edge, before [scale] */
private fun DrawScope.drawGlyph(
    glyph: BatteryGlyph,
    left: Float,
    scale: Size,
    color: Color,
    extraStroke: Float = 0f,
) {
    withTransform({
        translate(left = left, top = -glyph.height * scale.height / 2f)
        scale(scale.width, scale.height, pivot = Offset.Zero)
    }) {
        drawPath(glyph.path, color)
        if (extraStroke > 0f) {
            drawPath(glyph.path, color, style = Stroke(extraStroke, join = StrokeJoin.Round))
        }
    }
}

private fun List<BatteryGlyph>.widthWithGaps(): Float {
    var width = 0f
    fastForEach { width += it.width }
    return if (isEmpty()) 0f else width + GLYPH_GAP * (size - 1)
}

/** The bolt and the shield are as high as the digits; the plus looks bigger than it is */
private val BatteryGlyph.markScale: Size
    get() =
        when (this) {
            BatteryGlyph.Bolt,
            BatteryGlyph.Defend -> Size(1.19f, 1.333f)
            BatteryGlyph.Question -> Size(1.2f, 1.2f)
            else -> Size(1f, 1f)
        }

// All sizes are for a canvas 13 high, see BatteryIndicatorSpec. They were chosen by eye next to
// the Wi-Fi, signal and VoLTE icons.

/** Same as inside of the battery */
private const val GLYPH_GAP = 0.8f

private const val RING_DIAMETER = 13f
private const val RING_STROKE = 2f
private const val RING_DIGITS_WIDTH = 7f
private const val RING_DIGITS_MAX_SCALE_X = 0.52f
private const val RING_DIGITS_SCALE_Y = 0.61f
private const val RING_THREE_DIGITS_WIDTH = 7.5f
private const val RING_THREE_DIGITS_SCALE_Y = 0.48f
private const val RING_DIGITS_STROKE = 0.3f

private val PERCENT_DIGIT_SCALE = Size(1.2f, 1.34f)
private const val DIGITS_TO_SIGN = 1.55f
private const val SIGN_WIDTH = 6.6f
private const val SIGN_HEIGHT = 6.8f
private const val SIGN_STROKE = 1.25f
private const val SIGN_CIRCLE_RADIUS = 1.12f
/** Down from the middle of the canvas: the bottom of the digits */
private const val SIGN_BASE_LINE = 6f

private const val MARK_TO_RING = 2.1f
private const val MARK_TO_PERCENT = 2.4f
private const val RING_TO_PERCENT = 4f
private const val BATTERY_TO_PERCENT = 3.5f
