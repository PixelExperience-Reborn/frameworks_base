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

package com.android.systemui.statusbar.notification.icon

import android.app.Notification
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Process
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.graphics.ColorUtils
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class NotificationAppIconTileTest : SysuiTestCase() {

    @Test
    fun render_isSquareOfTheGivenSize() {
        val tile = NotificationAppIconTile.render(ColorDrawable(Color.RED), SIZE)

        assertThat(tile.width).isEqualTo(SIZE)
        assertThat(tile.height).isEqualTo(SIZE)
    }

    @Test
    fun render_fillsTheMiddleWithTheIcon() {
        val tile = NotificationAppIconTile.render(ColorDrawable(Color.RED), SIZE)

        assertThat(tile.getPixel(SIZE / 2, SIZE / 2)).isEqualTo(Color.RED)
    }

    @Test
    fun render_leavesTheMarginAndTheRoundedCornersClear() {
        val tile = NotificationAppIconTile.render(ColorDrawable(Color.RED), SIZE)
        val inset = (SIZE * (1f - NotificationAppIconTile.TILE_FRACTION) / 2f).roundToInt()

        // Outside the tile.
        assertThat(Color.alpha(tile.getPixel(0, 0))).isEqualTo(0)
        assertThat(Color.alpha(tile.getPixel(inset - 2, SIZE / 2))).isEqualTo(0)
        // The corner of the tile's bounds is cut off by the rounded corner.
        assertThat(Color.alpha(tile.getPixel(inset + 1, inset + 1))).isEqualTo(0)
        // The middle of an edge is inside the tile.
        assertThat(Color.alpha(tile.getPixel(inset + 3, SIZE / 2))).isEqualTo(255)
    }

    @Test
    fun render_tileSpansTheTrimAreaOfAStatusBarIcon() {
        val tile = NotificationAppIconTile.render(ColorDrawable(Color.RED), SIZE)
        // 22 of 24: a 2px margin on each side of a 24px box, 4px of a 96px one.
        val margin = SIZE / 24

        assertThat(Color.alpha(tile.getPixel(margin - 1, SIZE / 2))).isEqualTo(0)
        assertThat(Color.alpha(tile.getPixel(margin + 2, SIZE / 2))).isEqualTo(255)
        assertThat(Color.alpha(tile.getPixel(SIZE - margin - 3, SIZE / 2))).isEqualTo(255)
        assertThat(Color.alpha(tile.getPixel(SIZE - margin, SIZE / 2))).isEqualTo(0)
    }

    @Test
    fun render_adaptiveIcon_showsItsLayersFullBleed() {
        val icon = AdaptiveIconDrawable(ColorDrawable(Color.BLUE), ColorDrawable(Color.TRANSPARENT))
        val tile = NotificationAppIconTile.render(icon, SIZE)
        val inset = (SIZE * (1f - NotificationAppIconTile.TILE_FRACTION) / 2f).roundToInt()

        assertThat(tile.getPixel(SIZE / 2, SIZE / 2)).isEqualTo(Color.BLUE)
        assertThat(Color.alpha(tile.getPixel(inset + 3, SIZE / 2))).isEqualTo(255)
    }

    @Test
    fun renderGlyph_drawsTheSmallIconWhiteOnTheTileColour() {
        val tile = NotificationAppIconTile.renderGlyph(ColorDrawable(Color.BLACK), DARK_BLUE, SIZE)
        val inset = (SIZE * (1f - NotificationAppIconTile.TILE_FRACTION) / 2f).roundToInt()

        // The small icon, whatever its own colour, is white in the middle of the tile.
        assertThat(tile.getPixel(SIZE / 2, SIZE / 2)).isEqualTo(Color.WHITE)
        // The tile colour shows round it, inside the tile.
        assertThat(tile.getPixel(inset + 3, SIZE / 2)).isEqualTo(DARK_BLUE)
        // Same shape as an app icon tile.
        assertThat(Color.alpha(tile.getPixel(0, 0))).isEqualTo(0)
        assertThat(Color.alpha(tile.getPixel(inset + 1, inset + 1))).isEqualTo(0)
    }

    @Test
    fun tileColor_isOpaque() {
        assertThat(Color.alpha(NotificationAppIconTile.tileColor(0x80123456.toInt())))
            .isEqualTo(255)
    }

    @Test
    fun tileColor_keepsADarkColour() {
        assertThat(NotificationAppIconTile.tileColor(DARK_BLUE)).isEqualTo(DARK_BLUE)
    }

    @Test
    fun tileColor_darkensALightColourUntilWhiteReads() {
        for (light in listOf(Color.WHITE, Color.YELLOW, Color.CYAN)) {
            val color = NotificationAppIconTile.tileColor(light)
            assertThat(ColorUtils.calculateContrast(Color.WHITE, color))
                .isAtLeast(NotificationAppIconTile.GLYPH_MIN_CONTRAST)
        }
    }

    @Test
    fun glyphTile_defaultColour_isASquareOfTheGivenSize() {
        val tile =
            NotificationAppIconTile.glyphTile(
                context,
                ColorDrawable(Color.BLACK),
                Notification.COLOR_DEFAULT,
                SIZE,
            )

        assertThat(tile.intrinsicWidth).isEqualTo(SIZE)
        assertThat(tile.intrinsicHeight).isEqualTo(SIZE)
    }

    @Test
    fun load_systemNotification_hasNoAppIcon() {
        val sbn = statusBarNotification("android", Notification.Builder(context, "c").build())

        assertThat(NotificationAppIconTile.load(context, sbn, SIZE)).isNull()
    }

    @Test
    fun load_ownNotification_hasNoAppIcon() {
        val notification = Notification.Builder(context, "c").build()
        val sbn = statusBarNotification(context.packageName, notification)

        assertThat(NotificationAppIconTile.load(context, sbn, SIZE)).isNull()
    }

    @Test
    fun load_substituteAppName_hasNoAppIcon() {
        val notification = Notification.Builder(context, "c").build()
        notification.extras.putString(Notification.EXTRA_SUBSTITUTE_APP_NAME, "Other")
        val sbn = statusBarNotification("com.example.app", notification)

        assertThat(NotificationAppIconTile.load(context, sbn, SIZE)).isNull()
    }

    @Test
    fun load_unknownPackage_hasNoAppIcon() {
        val sbn =
            statusBarNotification(
                "com.example.not.installed",
                Notification.Builder(context, "c").build(),
            )

        assertThat(NotificationAppIconTile.load(context, sbn, SIZE)).isNull()
    }

    private fun statusBarNotification(pkg: String, notification: Notification) =
        StatusBarNotification(
            pkg,
            pkg,
            /* id= */ 1,
            /* tag= */ null,
            Process.myUid(),
            /* initialPid= */ 0,
            notification,
            UserHandle.of(UserHandle.myUserId()),
            /* overrideGroupKey= */ null,
            /* postTime= */ 0L,
        )

    private companion object {
        const val SIZE = 96
        const val DARK_BLUE = 0xFF0D47A1.toInt()
    }
}
