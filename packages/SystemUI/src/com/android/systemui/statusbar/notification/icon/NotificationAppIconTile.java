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
import android.graphics.Matrix;
import android.graphics.Paint;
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

import com.android.internal.annotations.VisibleForTesting;

/**
 * Draws the colour icon of the app that posted a notification as a rounded square tile, for the
 * notification icons of the status bar when
 * {@link android.provider.Settings.Secure#STATUS_BAR_COLORED_NOTIFICATION_ICONS} is on.
 *
 * <p>Tiles are cached per package, user, installed version, density and night mode, so an app
 * update, a density change or a theme change draws a fresh tile.
 */
public final class NotificationAppIconTile {

    private static final String TAG = "NotifAppIconTile";

    /**
     * Side of the tile as a share of the icon box: the 20dp live area of a 24dp notification small
     * icon, so that a tile lines up with the small icons around it.
     */
    @VisibleForTesting
    static final float TILE_FRACTION = 20f / 24f;

    /** Corner radius of the tile as a share of its side. */
    @VisibleForTesting
    static final float CORNER_FRACTION = 0.28f;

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
     * when the notification should keep its small icon: notifications of the system itself, of an
     * app that shows them under another app name, and of an app without an icon of its own.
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

    /** Draws {@code icon} as a rounded square tile centred in a {@code size} square bitmap. */
    @VisibleForTesting
    static Bitmap render(Drawable icon, int size) {
        final float inset = size * (1f - TILE_FRACTION) / 2f;
        final RectF tile = new RectF(inset, inset, size - inset, size - inset);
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

        // The tile: the icon clipped to an anti-aliased rounded square, with a faint inner edge.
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
