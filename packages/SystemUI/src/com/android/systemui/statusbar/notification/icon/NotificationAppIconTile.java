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

package com.android.systemui.statusbar.notification.icon;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.util.LruCache;

import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.android.internal.annotations.VisibleForTesting;

/**
 * Draws the rounded square tiles of the notification icons of the status bar when
 * {@link android.provider.Settings.Secure#STATUS_BAR_COLORED_NOTIFICATION_ICONS} is on, so that
 * every notification icon has the same shape:
 *
 * <ul>
 *   <li>{@link #load}: the colour icon of the app that posted the notification. These tiles are
 *       cached per package, user, installed version, density and night mode, so an app update, a
 *       density change or a theme change draws a fresh tile.
 *   <li>{@link #glyphTile}: for a notification without an app icon of its own, its small icon in
 *       white on a tile of the notification's colour.
 * </ul>
 */
public final class NotificationAppIconTile {

    private static final String TAG = "NotifAppIconTile";

    /**
     * Side of the tile as a share of the icon box: the 22dp trim area of a 24dp status bar icon,
     * the most a standard monochrome small icon may cover. Icons are drawn in a
     * status_bar_icon_drawing_size box (15dp, scaled with the font like the system icons), so a
     * tile is 13.75dp: as far as the largest small icon reaches when the tiles are off, and about
     * 1.05 times the 13sp battery, the ratio of HyperOS (13dp icons beside a 12.36dp battery).
     * A full 15dp box would stand taller than the battery, Wi-Fi and mobile icons.
     */
    @VisibleForTesting
    static final float TILE_FRACTION = 22f / 24f;

    /** Corner radius of the tile as a share of its side. */
    @VisibleForTesting
    static final float CORNER_FRACTION = 0.28f;

    /** Inset of the small icon on a glyph tile, as a share of the tile's side. */
    @VisibleForTesting
    static final float GLYPH_INSET_FRACTION = 0.12f;

    /** Least contrast of the white small icon against the colour of its glyph tile. */
    @VisibleForTesting
    static final double GLYPH_MIN_CONTRAST = 3.0;

    /** A faint inner edge, so that a white tile still reads on a light status bar. */
    @VisibleForTesting
    static final int EDGE_COLOR = 0x24000000;

    private static final int CACHE_BYTES = 2 * 1024 * 1024;

    private static final LruCache<String, Bitmap> sTiles = new LruCache<>(CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };

    private NotificationAppIconTile() {}

    /**
     * Returns the tile of the app that posted {@code sbn}, {@code sizePx} square, or {@code null}
     * when there is no app icon to show, and the notification gets a {@link #glyphTile} instead:
     * notifications of the system itself, of an app that shows them under another app name, and
     * of an app without an icon of its own.
     */
    @Nullable
    public static Drawable load(Context context, StatusBarNotification sbn, int sizePx) {
        if (sizePx <= 0) {
            return null;
        }
        final String pkg = sbn.getPackageName();
        if (pkg == null || "android".equals(pkg) || pkg.equals(context.getPackageName())) {
            return null;
        }
        final Notification notification = sbn.getNotification();
        if (notification != null && notification.extras != null
                && notification.extras.containsKey(Notification.EXTRA_SUBSTITUTE_APP_NAME)) {
            return null;
        }
        int userId = sbn.getUserId();
        if (userId == UserHandle.USER_ALL) {
            userId = UserHandle.USER_SYSTEM;
        }

        final PackageManager pm = context.getPackageManager();
        final ApplicationInfo info;
        try {
            info = pm.getApplicationInfoAsUser(pkg, 0 /* flags */, userId);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        if (info.icon == 0) {
            return null;
        }

        final Resources res = context.getResources();
        final Configuration config = res.getConfiguration();
        final String key = pkg + '/' + userId + '/' + info.sourceDir + '/' + info.icon + '/'
                + sizePx + '/' + config.densityDpi + '/'
                + (config.uiMode & Configuration.UI_MODE_NIGHT_MASK);
        Bitmap tile = sTiles.get(key);
        if (tile == null) {
            final Drawable icon;
            try {
                icon = info.loadUnbadgedIcon(pm);
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not load the icon of " + pkg, e);
                return null;
            }
            if (icon == null) {
                return null;
            }
            tile = render(icon, sizePx);
            tile.setDensity(res.getDisplayMetrics().densityDpi);
            sTiles.put(key, tile);
        }
        return new BitmapDrawable(res, tile);
    }

    /**
     * Returns a tile, {@code sizePx} square, with the monochrome {@code glyph} in white on
     * {@code color} (the theme's accent for {@link Notification#COLOR_DEFAULT}).
     */
    public static Drawable glyphTile(Context context, Drawable glyph, int color, int sizePx) {
        final Resources res = context.getResources();
        final int tileColor = tileColor(color == Notification.COLOR_DEFAULT
                ? context.getColor(android.R.color.system_accent1_600) : color);
        final Bitmap tile = renderGlyph(glyph, tileColor, Math.max(1, sizePx));
        tile.setDensity(res.getDisplayMetrics().densityDpi);
        return new BitmapDrawable(res, tile);
    }

    /** {@code color}, opaque, and darkened until a white small icon reads on it. */
    @VisibleForTesting
    static int tileColor(int color) {
        int tileColor = ColorUtils.setAlphaComponent(color, 0xFF);
        for (int i = 0; i < 12
                && ColorUtils.calculateContrast(Color.WHITE, tileColor) < GLYPH_MIN_CONTRAST; i++) {
            tileColor = ColorUtils.blendARGB(tileColor, Color.BLACK, 0.12f);
        }
        return tileColor;
    }

    /** Draws {@code glyph} in white on a {@code color} rounded square tile. */
    @VisibleForTesting
    static Bitmap renderGlyph(Drawable glyph, int color, int size) {
        final RectF tile = tileRect(size);
        final int side = Math.max(1, Math.round(tile.width()));
        final Bitmap art = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        final Canvas artCanvas = new Canvas(art);
        artCanvas.drawColor(color);
        // The small icon is a mask: draw it white, whatever its own colours.
        final Paint white = new Paint();
        white.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN));
        artCanvas.saveLayer(null, white);
        final int inset = Math.round(side * GLYPH_INSET_FRACTION);
        drawLayer(artCanvas, glyph, new Rect(inset, inset, side - inset, side - inset));
        artCanvas.restore();
        return roundTile(art, tile, size);
    }

    /** Draws {@code icon} as a rounded square tile centred in a {@code size} square bitmap. */
    @VisibleForTesting
    static Bitmap render(Drawable icon, int size) {
        final RectF tile = tileRect(size);
        final int side = Math.max(1, Math.round(tile.width()));

        // The icon, full bleed, in a square of the tile's side.
        final Bitmap art = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        final Canvas artCanvas = new Canvas(art);
        if (icon instanceof AdaptiveIconDrawable) {
            // The layers of an adaptive icon are larger than the icon: only their middle shows.
            final AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) icon;
            final int extra = Math.round(side * AdaptiveIconDrawable.getExtraInsetFraction());
            final Rect layer = new Rect(-extra, -extra, side + extra, side + extra);
            drawLayer(artCanvas, adaptive.getBackground(), layer);
            drawLayer(artCanvas, adaptive.getForeground(), layer);
        } else {
            drawLayer(artCanvas, icon, new Rect(0, 0, side, side));
        }
        return roundTile(art, tile, size);
    }

    /** The tile's bounds, centred in a {@code size} square. */
    private static RectF tileRect(int size) {
        final float inset = size * (1f - TILE_FRACTION) / 2f;
        return new RectF(inset, inset, size - inset, size - inset);
    }

    /**
     * Clips {@code art}, a square of the tile's side, to an anti-aliased rounded square at
     * {@code tile} in a {@code size} square bitmap, with a faint inner edge. Recycles {@code art}.
     */
    private static Bitmap roundTile(Bitmap art, RectF tile, int size) {
        final int side = art.getWidth();
        final Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(out);
        final BitmapShader shader =
                new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        final Matrix matrix = new Matrix();
        matrix.setScale(tile.width() / side, tile.height() / side);
        matrix.postTranslate(tile.left, tile.top);
        shader.setLocalMatrix(matrix);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        fill.setShader(shader);
        final float radius = tile.width() * CORNER_FRACTION;
        canvas.drawRoundRect(tile, radius, radius, fill);

        final float stroke = Math.max(1f, size / 48f);
        final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(stroke);
        edge.setColor(EDGE_COLOR);
        final RectF edgeRect = new RectF(tile);
        edgeRect.inset(stroke / 2f, stroke / 2f);
        final float edgeRadius = Math.max(0f, radius - stroke / 2f);
        canvas.drawRoundRect(edgeRect, edgeRadius, edgeRadius, edge);

        art.recycle();
        return out;
    }

    private static void drawLayer(Canvas canvas, @Nullable Drawable layer, Rect bounds) {
        if (layer == null) {
            return;
        }
        final Rect previous = layer.copyBounds();
        layer.setBounds(bounds);
        layer.draw(canvas);
        layer.setBounds(previous);
    }
}
