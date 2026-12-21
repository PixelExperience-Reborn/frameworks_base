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

package com.android.server.pausepoint;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.wm.ActivityInterceptorCallback;
import com.android.server.wm.ActivityTaskManagerInternal;

import java.util.Collection;

/**
 * Shows a pause point before the apps the user picked open.
 *
 * <p>The user turns pause points on and picks the apps in Settings, which keeps the choice in
 * {@link Settings.Secure#PAUSE_POINT_ENABLED} and {@link Settings.Secure#PAUSE_POINT_PACKAGES}.
 * When another app (a launcher, as a rule) opens one of these apps, the launch is redirected to
 * the pause point screen of Settings. From there the user either leaves or opens the app; in
 * the second case Settings writes a short allowance to
 * {@link Settings.Secure#PAUSE_POINT_ALLOWANCES} and starts the app itself, as the system, which
 * this service lets through. The original intent is never started again, so no grant that was
 * meant for the app can reach anyone else.
 *
 * <p>The interceptor runs under the window manager lock, so it only reads state kept in memory;
 * the settings are read on a background thread whenever they change.
 */
public final class PausePointService extends SystemService {
    private static final String TAG = "PausePointService";

    /** The pause point screen. */
    static final ComponentName PAUSE_POINT_ACTIVITY = new ComponentName("com.android.settings",
            "com.android.settings.pausepoint.PePausePointActivity");

    private static final Uri ENABLED_URI =
            Settings.Secure.getUriFor(Settings.Secure.PAUSE_POINT_ENABLED);
    private static final Uri PACKAGES_URI =
            Settings.Secure.getUriFor(Settings.Secure.PAUSE_POINT_PACKAGES);
    private static final Uri ALLOWANCES_URI =
            Settings.Secure.getUriFor(Settings.Secure.PAUSE_POINT_ALLOWANCES);

    private final Object mLock = new Object();
    private final Handler mHandler;

    /** The users whose settings are loaded, by user id; missing users never pause. */
    @GuardedBy("mLock")
    private final SparseArray<PausePointPolicy.UserState> mUserStates = new SparseArray<>();

    /** Whether any user has pause points on, so that most launches return at once. */
    private volatile boolean mAnyActive;

    public PausePointService(@NonNull Context context) {
        super(context);
        mHandler = BackgroundThread.getHandler();
    }

    @Override
    public void onStart() {
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase != PHASE_SYSTEM_SERVICES_READY) {
            return;
        }
        final PackageManager pm = getContext().getPackageManager();
        if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
                || pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                || pm.hasSystemFeature(PackageManager.FEATURE_WATCH)) {
            // These products have no pause point screen; automotive uses the product slot.
            return;
        }
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, @NonNull Collection<Uri> uris, int flags,
                    int userId) {
                onSettingsChanged(userId);
            }
        };
        final ContentResolver resolver = getContext().getContentResolver();
        for (Uri uri : new Uri[] {ENABLED_URI, PACKAGES_URI, ALLOWANCES_URI}) {
            resolver.registerContentObserverAsUser(uri, false, observer, UserHandle.ALL);
        }
        try {
            LocalServices.getService(ActivityTaskManagerInternal.class)
                    .registerActivityStartInterceptor(
                            ActivityInterceptorCallback.PRODUCT_ORDERED_ID,
                            this::onInterceptActivityLaunch);
        } catch (IllegalArgumentException e) {
            Slog.e(TAG, "The product interceptor slot is taken, pause points stay off", e);
        }
    }

    @Override
    public void onUserUnlocked(@NonNull TargetUser user) {
        final int userId = user.getUserIdentifier();
        mHandler.post(() -> loadUser(userId));
    }

    @Override
    public void onUserStopping(@NonNull TargetUser user) {
        final int userId = user.getUserIdentifier();
        synchronized (mLock) {
            mUserStates.remove(userId);
            updateAnyActiveLocked();
        }
    }

    private void onSettingsChanged(int userId) {
        if (userId == UserHandle.USER_ALL) {
            final int[] userIds;
            synchronized (mLock) {
                userIds = new int[mUserStates.size()];
                for (int i = 0; i < userIds.length; i++) {
                    userIds[i] = mUserStates.keyAt(i);
                }
            }
            for (int id : userIds) {
                loadUser(id);
            }
            return;
        }
        final boolean known;
        synchronized (mLock) {
            known = mUserStates.contains(userId);
        }
        if (known || getContext().getSystemService(UserManager.class).isUserUnlocked(userId)) {
            loadUser(userId);
        }
    }

    /** Reads the settings of a user; runs on the background thread. */
    private void loadUser(int userId) {
        final ContentResolver resolver = getContext().getContentResolver();
        final boolean enabled = Settings.Secure.getIntForUser(resolver,
                Settings.Secure.PAUSE_POINT_ENABLED, 0, userId) != 0;
        PausePointPolicy.UserState state = PausePointPolicy.UserState.OFF;
        if (enabled) {
            state = new PausePointPolicy.UserState(true,
                    PausePointPolicy.parsePackages(Settings.Secure.getStringForUser(resolver,
                            Settings.Secure.PAUSE_POINT_PACKAGES, userId)),
                    PausePointPolicy.parseAllowances(Settings.Secure.getStringForUser(resolver,
                            Settings.Secure.PAUSE_POINT_ALLOWANCES, userId),
                            System.currentTimeMillis()));
            if (state.isActive() && !hasPausePointScreen(userId)) {
                // Without the screen every paused app would fail to open.
                Slog.w(TAG, "No pause point screen for user " + userId + ", not pausing");
                state = PausePointPolicy.UserState.OFF;
            }
        }
        synchronized (mLock) {
            mUserStates.put(userId, state);
            updateAnyActiveLocked();
        }
    }

    private boolean hasPausePointScreen(int userId) {
        final Intent intent = new Intent().setComponent(PAUSE_POINT_ACTIVITY);
        return getContext().getPackageManager().resolveActivityAsUser(intent,
                PackageManager.MATCH_SYSTEM_ONLY | PackageManager.MATCH_DIRECT_BOOT_AWARE
                        | PackageManager.MATCH_DIRECT_BOOT_UNAWARE, userId) != null;
    }

    @GuardedBy("mLock")
    private void updateAnyActiveLocked() {
        boolean active = false;
        for (int i = 0; i < mUserStates.size() && !active; i++) {
            active = mUserStates.valueAt(i).isActive();
        }
        mAnyActive = active;
    }

    @Nullable
    private ActivityInterceptorCallback.ActivityInterceptResult onInterceptActivityLaunch(
            @NonNull ActivityInterceptorCallback.ActivityInterceptorInfo info) {
        if (!mAnyActive) {
            return null;
        }
        final ActivityInfo activityInfo = info.getActivityInfo();
        final Intent intent = info.getIntent();
        if (activityInfo == null || intent == null || activityInfo.applicationInfo == null) {
            return null;
        }
        final PausePointPolicy.UserState state;
        synchronized (mLock) {
            state = mUserStates.get(info.getUserId());
        }
        final String targetPackage = activityInfo.packageName;
        if (state == null || !PausePointPolicy.shouldPause(state, intent.getAction(),
                intent.getCategories(), info.getCallingUid(), targetPackage,
                activityInfo.applicationInfo.uid, PAUSE_POINT_ACTIVITY.getPackageName(),
                System.currentTimeMillis())) {
            return null;
        }
        final Intent pausePoint = new Intent()
                .setComponent(PAUSE_POINT_ACTIVITY)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, targetPackage)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        // Keep the launch animation of the launcher, which now opens the pause point.
        final ActivityOptions options = info.getCheckedOptions() != null
                ? info.getCheckedOptions() : ActivityOptions.makeBasic();
        return new ActivityInterceptorCallback.ActivityInterceptResult(pausePoint, options);
    }
}
