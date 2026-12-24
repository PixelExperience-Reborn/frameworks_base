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

package com.android.server.biometrics.sensors.face.miui;

import android.annotation.NonNull;
import android.os.Environment;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * State of the HAL that has to survive a restart, per user, in
 * /data/system/users/&lt;user&gt;/miui_face_hal: the authenticator id (the face HAL contract
 * asks for a new random id on each new enrollment and 0 without enrollments) and the last known
 * enrollment ids, the answer to an enumeration while the engine app is not running yet, so that
 * the framework never drops a face the engine still holds.
 *
 * <p>Not thread safe: used on the HAL handler only.
 */
final class MiuiFaceStore {
    private static final String TAG = "MiuiFaceStore";
    private static final String FILE_NAME = "miui_face_hal";
    private static final String KEY_AUTHENTICATOR_ID = "authenticator_id=";
    private static final String KEY_ENROLLMENTS = "enrollments=";

    private static final class UserState {
        long authenticatorId;
        int[] enrollments = new int[0];
    }

    private final SecureRandom mRandom = new SecureRandom();
    private final SparseArray<UserState> mUsers = new SparseArray<>();

    long getAuthenticatorId(int userId) {
        return get(userId).authenticatorId;
    }

    @NonNull
    int[] getEnrollments(int userId) {
        return get(userId).enrollments.clone();
    }

    /**
     * Records the enrollments the engine reported. A change of the set renews the
     * authenticator id (0 when the set is empty). Returns the authenticator id.
     */
    long setEnrollments(int userId, @NonNull int[] enrollments) {
        final UserState state = get(userId);
        final int[] sorted = enrollments.clone();
        Arrays.sort(sorted);
        if (Arrays.equals(sorted, state.enrollments)
                && (sorted.length == 0) == (state.authenticatorId == 0)) {
            return state.authenticatorId;
        }
        final boolean added = !containsAll(state.enrollments, sorted);
        state.enrollments = sorted;
        if (sorted.length == 0) {
            state.authenticatorId = 0;
        } else if (added || state.authenticatorId == 0) {
            state.authenticatorId = newId();
        }
        write(userId, state);
        return state.authenticatorId;
    }

    /** A new authenticator id while enrollments exist (invalidateAuthenticatorId). */
    long invalidateAuthenticatorId(int userId) {
        final UserState state = get(userId);
        if (state.enrollments.length > 0) {
            state.authenticatorId = newId();
            write(userId, state);
        }
        return state.authenticatorId;
    }

    private long newId() {
        long id;
        do {
            id = mRandom.nextLong();
        } while (id == 0);
        return id;
    }

    private static boolean containsAll(int[] sortedHaystack, int[] needles) {
        for (int needle : needles) {
            if (Arrays.binarySearch(sortedHaystack, needle) < 0) {
                return false;
            }
        }
        return true;
    }

    private UserState get(int userId) {
        UserState state = mUsers.get(userId);
        if (state == null) {
            state = read(userId);
            mUsers.put(userId, state);
        }
        return state;
    }

    private static AtomicFile file(int userId) {
        return new AtomicFile(new File(Environment.getUserSystemDirectory(userId), FILE_NAME));
    }

    private static UserState read(int userId) {
        final UserState state = new UserState();
        final AtomicFile file = file(userId);
        if (!file.exists()) {
            return state;
        }
        try (FileInputStream in = file.openRead()) {
            final String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                if (line.startsWith(KEY_AUTHENTICATOR_ID)) {
                    state.authenticatorId =
                            Long.parseLong(line.substring(KEY_AUTHENTICATOR_ID.length()).trim());
                } else if (line.startsWith(KEY_ENROLLMENTS)) {
                    final String list = line.substring(KEY_ENROLLMENTS.length()).trim();
                    state.enrollments = list.isEmpty() ? new int[0]
                            : Arrays.stream(list.split(",")).mapToInt(Integer::parseInt).sorted()
                                    .toArray();
                }
            }
        } catch (IOException | RuntimeException e) {
            Slog.e(TAG, "Unreadable state of user " + userId + ", starting over", e);
            return new UserState();
        }
        return state;
    }

    private static void write(int userId, UserState state) {
        final AtomicFile file = file(userId);
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            final StringBuilder text = new StringBuilder()
                    .append(KEY_AUTHENTICATOR_ID).append(state.authenticatorId).append('\n')
                    .append(KEY_ENROLLMENTS);
            for (int i = 0; i < state.enrollments.length; i++) {
                text.append(i == 0 ? "" : ",").append(state.enrollments[i]);
            }
            text.append('\n');
            out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) {
            Slog.e(TAG, "Unable to save state of user " + userId, e);
            if (out != null) {
                file.failWrite(out);
            }
        }
    }
}
