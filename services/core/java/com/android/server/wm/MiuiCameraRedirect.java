/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.util.Slog;

/**
 * The HyperOS camera app (com.android.camera, installed unchanged from the stock firmware) hands
 * two of its activity starts to HyperOS apps that are not part of this system:
 *
 * <ul>
 * <li>It opens the photo or video it has just taken with {@link #ACTION_REVIEW} addressed to MIUI
 * Gallery. Without MIUI Gallery that start fails and the app retries with a plain ACTION_VIEW,
 * which brings up the chooser between every app that can open a file. When MIUI Gallery cannot
 * take the review for the user, the package is dropped and the review resolves like any implicit
 * intent: to the gallery that handles it, to the one the user has chosen, or to the chooser of the
 * review handlers.</li>
 * <li>On its first start in the Chinese configuration it asks the user to accept its permission
 * declaration with {@link #ACTION_PERMISSION_DECLARE_NEW} (or {@link #ACTION_PERMISSION_DECLARE})
 * addressed to the HyperOS Security app, and does not catch the failure of that start, so the
 * camera closes as soon as it opens. When the Security app cannot take the declaration, it goes
 * to the system app that declares the same action instead, if there is exactly one.</li>
 * </ul>
 *
 * <p>Nothing changes while the HyperOS app is installed, for other intents, or when no system app
 * handles the action, and nothing is started that the caller could not have started implicitly.
 */
final class MiuiCameraRedirect {
    private static final String TAG = "MiuiCameraRedirect";

    static final String ACTION_REVIEW = "com.android.camera.action.REVIEW";
    static final String ACTION_PERMISSION_DECLARE =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE";
    static final String ACTION_PERMISSION_DECLARE_NEW =
            "miui.intent.action.SYSTEM_PERMISSION_DECLARE_NEW";
    static final String CAMERA_PACKAGE = "com.android.camera";
    static final String MIUI_GALLERY_PACKAGE = "com.miui.gallery";
    static final String MIUI_SECURITY_CENTER_PACKAGE = "com.miui.securitycenter";

    private MiuiCameraRedirect() {
    }

    /** Whether the intent is the camera's review of its last shot addressed to MIUI Gallery. */
    static boolean isMiuiGalleryReview(Intent intent, String callingPackage) {
        return ACTION_REVIEW.equals(intent.getAction())
                && intent.getComponent() == null
                && MIUI_GALLERY_PACKAGE.equals(intent.getPackage())
                && CAMERA_PACKAGE.equals(callingPackage);
    }

    /** Whether the intent is a permission declaration addressed to the HyperOS Security app. */
    static boolean isMiuiPermissionDeclaration(Intent intent) {
        final String action = intent.getAction();
        return (ACTION_PERMISSION_DECLARE_NEW.equals(action)
                        || ACTION_PERMISSION_DECLARE.equals(action))
                && intent.getComponent() == null
                && MIUI_SECURITY_CENTER_PACKAGE.equals(intent.getPackage());
    }

    /**
     * Readdresses the camera's review or a permission declaration when the HyperOS app it is
     * addressed to cannot handle it for the user. The intent must be the starter's own copy,
     * never the caller's object.
     *
     * @return whether the intent was changed
     */
    static boolean apply(ActivityTaskSupervisor supervisor, Intent intent, String resolvedType,
            int userId, String callingPackage, int filterCallingUid, int callingPid) {
        final boolean review = isMiuiGalleryReview(intent, callingPackage);
        if (!review && !isMiuiPermissionDeclaration(intent)) {
            return false;
        }
        if (supervisor.resolveIntent(intent, resolvedType, userId, 0 /* matchFlags */,
                filterCallingUid, callingPid) != null) {
            return false;
        }
        if (review) {
            Slog.i(TAG, "MIUI Gallery is not available for user " + userId
                    + ", resolving the camera review implicitly");
            intent.setPackage(null);
            return true;
        }

        final Intent implicit = new Intent(intent);
        implicit.setPackage(null);
        final String handler = systemHandlerPackage(supervisor.resolveIntent(implicit,
                resolvedType, userId, 0 /* matchFlags */, filterCallingUid, callingPid));
        if (handler == null) {
            return false;
        }
        Slog.i(TAG, "The HyperOS Security app is not available for user " + userId
                + ", sending the permission declaration of " + callingPackage + " to "
                + handler);
        intent.setPackage(handler);
        return true;
    }

    /**
     * The package of the system app that resolved the intent on its own, or null when nothing,
     * the resolver or a non-system app resolved it.
     */
    private static String systemHandlerPackage(ResolveInfo resolveInfo) {
        final ActivityInfo activityInfo = resolveInfo != null ? resolveInfo.activityInfo : null;
        if (activityInfo == null || activityInfo.applicationInfo == null) {
            return null;
        }
        final ApplicationInfo appInfo = activityInfo.applicationInfo;
        if ((appInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || "android".equals(appInfo.packageName)) {
            return null;
        }
        return appInfo.packageName;
    }
}
