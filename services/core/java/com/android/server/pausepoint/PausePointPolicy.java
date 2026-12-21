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
import android.content.Intent;
import android.os.Process;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * The decisions of {@link PausePointService}, kept free of system state so that they can be
 * tested on their own.
 */
final class PausePointPolicy {

    /** No allowance lasts longer than this, whatever the setting says. */
    static final long MAX_ALLOWANCE_MILLIS = 2 * 60 * 60 * 1000L;

    private static final char LIST_SEPARATOR = ':';
    private static final char ALLOWANCE_SEPARATOR = '=';

    private PausePointPolicy() {}

    /** What one user chose: whether pause points are on, for which apps, and what may skip. */
    static final class UserState {
        static final UserState OFF = new UserState(false, Collections.emptySet(),
                Collections.emptyMap());

        final boolean enabled;
        @NonNull final Set<String> packages;
        /** Package name to the time, in milliseconds since the epoch, its allowance ends. */
        @NonNull final Map<String, Long> allowances;

        UserState(boolean enabled, @NonNull Set<String> packages,
                @NonNull Map<String, Long> allowances) {
            this.enabled = enabled;
            this.packages = packages;
            this.allowances = allowances;
        }

        boolean isActive() {
            return enabled && !packages.isEmpty();
        }

        @Override
        public String toString() {
            return "UserState{enabled=" + enabled + ", packages=" + packages
                    + ", allowances=" + allowances + "}";
        }
    }

    /** Reads the ':' separated package list of the setting; blank entries are dropped. */
    @NonNull
    static Set<String> parsePackages(@Nullable String value) {
        if (TextUtils.isEmpty(value)) {
            return Collections.emptySet();
        }
        final ArraySet<String> packages = new ArraySet<>();
        for (String item : TextUtils.split(value, String.valueOf(LIST_SEPARATOR))) {
            final String name = item.trim();
            if (!name.isEmpty()) {
                packages.add(name);
            }
        }
        return Collections.unmodifiableSet(packages);
    }

    /**
     * Reads the allowances of the setting, keeping those that have not ended by {@code now}.
     * An allowance that ends more than {@link #MAX_ALLOWANCE_MILLIS} after {@code now} is cut
     * down to that, so that a clock set back or a broken value cannot turn pause points off.
     */
    @NonNull
    static Map<String, Long> parseAllowances(@Nullable String value, long now) {
        if (TextUtils.isEmpty(value)) {
            return Collections.emptyMap();
        }
        final ArrayMap<String, Long> allowances = new ArrayMap<>();
        for (String item : TextUtils.split(value, String.valueOf(LIST_SEPARATOR))) {
            final int separator = item.indexOf(ALLOWANCE_SEPARATOR);
            if (separator <= 0 || separator == item.length() - 1) {
                continue;
            }
            final String name = item.substring(0, separator).trim();
            final long until;
            try {
                until = Long.parseLong(item.substring(separator + 1).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (name.isEmpty() || until <= now) {
                continue;
            }
            final long capped = Math.min(until, now + MAX_ALLOWANCE_MILLIS);
            final Long previous = allowances.get(name);
            if (previous == null || previous < capped) {
                allowances.put(name, capped);
            }
        }
        return Collections.unmodifiableMap(allowances);
    }

    /**
     * Whether the launch of {@code targetPackage} should show a pause point first.
     *
     * <p>Only launches that open an app the way a launcher does (the main action with the
     * launcher category) are paused, and only when another app starts them: an app restarting
     * itself, the system and the pause point screen (which runs as the system) go through.
     */
    static boolean shouldPause(@NonNull UserState state, @Nullable String action,
            @Nullable Set<String> categories, int callingUid, @NonNull String targetPackage,
            int targetUid, @NonNull String pausePointPackage, long now) {
        if (!state.isActive() || !state.packages.contains(targetPackage)) {
            return false;
        }
        if (targetPackage.equals(pausePointPackage)) {
            return false;
        }
        if (!Intent.ACTION_MAIN.equals(action) || categories == null
                || !categories.contains(Intent.CATEGORY_LAUNCHER)) {
            return false;
        }
        final int callingAppId = UserHandle.getAppId(callingUid);
        if (callingAppId < Process.FIRST_APPLICATION_UID
                || callingAppId == UserHandle.getAppId(targetUid)) {
            return false;
        }
        final Long until = state.allowances.get(targetPackage);
        return until == null || until <= now;
    }
}
