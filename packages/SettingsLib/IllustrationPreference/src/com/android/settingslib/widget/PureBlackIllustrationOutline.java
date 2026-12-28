/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.settingslib.widget;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.settingslib.widget.theme.R;

import com.airbnb.lottie.LottieDrawable;

/**
 * Outline of the card of an illustration in the pure black dark theme.
 *
 * <p>The illustrations are drawn as a rounded card whose darkest parts (the screen of a phone, a
 * black card) take the darkest surface colors. On the standard dark page, a lighter surface, the
 * card stands out; in the pure black theme the page and those surfaces are all black, and the
 * edges of the card vanish wherever they are dark: the illustration looks cut off. Drawn over the
 * illustration as the foreground of its view, this outline shows the card again.
 *
 * <p>The shape of the card is read from the illustration once, from its opaque area: there is an
 * outline only if that area reaches the four edges of the illustration, with the radius of its
 * corners. An illustration that is not drawn as a card keeps no outline.
 */
final class PureBlackIllustrationOutline extends Drawable {

    /**
     * Highest luminance of a surface container that counts as black. The darkest standard dark
     * surface container (tone 12) is near 0.014; the pure black one (tone 0) is 0.
     */
    private static final float BLACK_SURFACE_MAX_LUMINANCE = 0.004f;
    private static final float OUTLINE_WIDTH_DP = 1f;
    /** Longer side of the image the shape of the card is read from, in pixels. */
    private static final int PROBE_SIZE_PX = 640;
    /** Lowest alpha of a pixel that belongs to the card. */
    private static final int OPAQUE_ALPHA = 128;
    /** Tries to find the card, for an illustration whose first frames do not show it yet. */
    private static final int MAX_PROBES = 3;
    private static final float NO_CARD = -1f;

    private final ImageView mView;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float mStrokeWidth;
    private final RectF mRect = new RectF();

    @Nullable private Object mProbedContent;
    private int mProbedWidth;
    private int mProbedHeight;
    private int mProbes;
    /** Radius of the corners of the card, as a share of the width of the illustration. */
    private float mRadiusFraction = NO_CARD;

    private PureBlackIllustrationOutline(ImageView view) {
        mView = view;
        final Context context = view.getContext();
        mStrokeWidth = OUTLINE_WIDTH_DP * context.getResources().getDisplayMetrics().density;
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(mStrokeWidth);
        mPaint.setColor(context.getColor(R.color.settingslib_materialColorOutlineVariant));
    }

    /** Outlines the card of the illustration of {@code view} in the pure black theme only. */
    static void update(@NonNull ImageView view) {
        final boolean outlined = view.getForeground() instanceof PureBlackIllustrationOutline;
        if (!isPureBlackTheme(view.getContext())) {
            if (outlined) {
                view.setForeground(null);
            }
        } else if (!outlined) {
            view.setForeground(new PureBlackIllustrationOutline(view));
        }
    }

    private static boolean isPureBlackTheme(Context context) {
        final int nightMode =
                context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (nightMode != Configuration.UI_MODE_NIGHT_YES) {
            return false;
        }
        final int surface = context.getColor(R.color.settingslib_materialColorSurfaceContainer);
        return Color.luminance(surface) <= BLACK_SURFACE_MAX_LUMINANCE;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        final Drawable content = mView.getDrawable();
        if (content == null || content.getBounds().isEmpty()) {
            return;
        }
        final Rect bounds = content.getBounds();
        // A LottieDrawable stays the same when the view shows another animation.
        final Object key = content instanceof LottieDrawable lottie
                ? lottie.getComposition() : content;
        if (key == null) {
            return;
        }
        if (key != mProbedContent || bounds.width() != mProbedWidth
                || bounds.height() != mProbedHeight) {
            mProbedContent = key;
            mProbedWidth = bounds.width();
            mProbedHeight = bounds.height();
            mProbes = 0;
            mRadiusFraction = NO_CARD;
        }
        if (mRadiusFraction == NO_CARD && mProbes < MAX_PROBES) {
            mProbes++;
            mRadiusFraction = probeCard(content, bounds);
        }
        if (mRadiusFraction == NO_CARD) {
            return;
        }
        // Where the view draws the illustration, as ImageView does.
        mRect.set(bounds);
        mView.getImageMatrix().mapRect(mRect);
        mRect.offset(mView.getPaddingLeft(), mView.getPaddingTop());
        final float radius = mRadiusFraction * mRect.width();
        final float inset = mStrokeWidth / 2f;
        mRect.inset(inset, inset);
        final float strokeRadius = Math.max(0f, radius - inset);
        canvas.drawRoundRect(mRect, strokeRadius, strokeRadius, mPaint);
    }

    /**
     * The radius of the corners of the card of the illustration, as a share of its width, or
     * {@link #NO_CARD} if its opaque area does not reach its four edges.
     */
    private static float probeCard(Drawable content, Rect bounds) {
        final float scale = Math.min(1f,
                (float) PROBE_SIZE_PX / Math.max(bounds.width(), bounds.height()));
        final int width = Math.max(1, Math.round(bounds.width() * scale));
        final int height = Math.max(1, Math.round(bounds.height() * scale));
        if (width < 8 || height < 8) {
            return NO_CARD;
        }
        final Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8);
        try {
            final Canvas canvas = new Canvas(image);
            canvas.scale(scale, scale);
            canvas.translate(-bounds.left, -bounds.top);
            content.draw(canvas);

            // The card reaches the four edges: a quarter, half and three quarters along each.
            for (int quarter = 1; quarter <= 3; quarter++) {
                final int x = width * quarter / 4;
                final int y = height * quarter / 4;
                if (!isOpaque(image, x, 1) || !isOpaque(image, x, height - 2)
                        || !isOpaque(image, 1, y) || !isOpaque(image, width - 2, y)) {
                    return NO_CARD;
                }
            }
            // The corners: the arc of a corner of radius r crosses the diagonal from the corner
            // at r * (1 - 1 / sqrt(2)) along each side.
            final int limit = Math.min(width, height) / 2;
            float steps = 0f;
            steps += cornerSteps(image, 0, 0, 1, 1, limit);
            steps += cornerSteps(image, width - 1, 0, -1, 1, limit);
            steps += cornerSteps(image, 0, height - 1, 1, -1, limit);
            steps += cornerSteps(image, width - 1, height - 1, -1, -1, limit);
            final float radius = (steps / 4f) / (1f - (float) (1 / Math.sqrt(2)));
            return Math.min(radius, limit) / width;
        } finally {
            image.recycle();
        }
    }

    private static int cornerSteps(Bitmap image, int x, int y, int dx, int dy, int limit) {
        for (int step = 0; step < limit; step++) {
            if (isOpaque(image, x + dx * step, y + dy * step)) {
                return step;
            }
        }
        return limit;
    }

    private static boolean isOpaque(Bitmap image, int x, int y) {
        return Color.alpha(image.getPixel(x, y)) >= OPAQUE_ALPHA;
    }

    @Override
    public void setAlpha(int alpha) {
        mPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        mPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
