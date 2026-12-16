/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import android.content.Intent;
import android.util.Slog;

/**
 * The HyperOS camera app (com.android.camera, installed unchanged from the stock firmware) opens
 * the photo or video it has just taken with {@link #ACTION_REVIEW} addressed to MIUI Gallery.
 * MIUI Gallery is not part of this system, so that start fails and the app retries with a plain
 * ACTION_VIEW, which brings up the chooser between every app that can open a file.
 *
 * <p>When the review is addressed to MIUI Gallery and MIUI Gallery cannot take it for the user,
 * the package is dropped and the review action resolves like any implicit intent: to the gallery
 * that handles it (Google Photos does), to the one the user has chosen, or to the chooser of the
 * review handlers. Nothing changes when MIUI Gallery is installed, for other callers or for other
 * intents, and nothing is started that the caller could not have started implicitly itself.
 */
final class CameraReviewRedirect {
    private static final String TAG = "CameraReviewRedirect";

    static final String ACTION_REVIEW = "com.android.camera.action.REVIEW";
    static final String CAMERA_PACKAGE = "com.android.camera";
    static final String MIUI_GALLERY_PACKAGE = "com.miui.gallery";

    private CameraReviewRedirect() {
    }

    /** Whether the intent is the camera's review of its last shot addressed to MIUI Gallery. */
    static boolean isMiuiGalleryReview(Intent intent, String callingPackage) {
        return ACTION_REVIEW.equals(intent.getAction())
                && intent.getComponent() == null
                && MIUI_GALLERY_PACKAGE.equals(intent.getPackage())
                && CAMERA_PACKAGE.equals(callingPackage);
    }

    /**
     * Drops the MIUI Gallery package from the camera's review when MIUI Gallery cannot handle it
     * for the user. The intent must be the starter's own copy, never the caller's object.
     *
     * @return whether the intent was changed
     */
    static boolean apply(ActivityTaskSupervisor supervisor, Intent intent, String resolvedType,
            int userId, String callingPackage, int filterCallingUid, int callingPid) {
        if (!isMiuiGalleryReview(intent, callingPackage)) {
            return false;
        }
        if (supervisor.resolveIntent(intent, resolvedType, userId, 0 /* matchFlags */,
                filterCallingUid, callingPid) != null) {
            return false;
        }
        Slog.i(TAG, "MIUI Gallery is not available for user " + userId
                + ", resolving the camera review implicitly");
        intent.setPackage(null);
        return true;
    }
}
