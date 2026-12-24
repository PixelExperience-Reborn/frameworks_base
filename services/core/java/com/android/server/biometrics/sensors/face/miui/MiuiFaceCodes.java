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

import android.hardware.biometrics.face.AcquiredInfo;
import android.hardware.biometrics.face.Error;

/**
 * Translation of the message codes of the HyperOS face engine into the face HAL vocabulary.
 *
 * <p>Messages that the HAL vocabulary has no word for are sent as {@link AcquiredInfo#VENDOR}
 * or {@link Error#VENDOR} with the codes below; the device overlays the framework arrays
 * {@code face_acquired_vendor} and {@code face_error_vendor} with their texts, in this order.
 */
final class MiuiFaceCodes {
    private MiuiFaceCodes() {}

    // Indexes of face_acquired_vendor.
    static final int VENDOR_ACQUIRED_MULTIPLE_FACES = 0;
    static final int VENDOR_ACQUIRED_POOR_LIGHT = 1;
    static final int VENDOR_ACQUIRED_NOT_REAL_FACE = 2;
    static final int VENDOR_ACQUIRED_TURN_LEFT = 3;
    static final int VENDOR_ACQUIRED_RAISE_HEAD = 4;
    static final int VENDOR_ACQUIRED_TURN_RIGHT = 5;
    static final int VENDOR_ACQUIRED_LOWER_HEAD = 6;
    static final int VENDOR_ACQUIRED_EYES_CLOSED = 7;
    static final int VENDOR_ACQUIRED_FACE_INCOMPLETE = 8;

    // Indexes of face_error_vendor.
    static final int VENDOR_ERROR_OWNER_ONLY = 0;

    /** An acquired message the HAL reports: info is an {@link AcquiredInfo} value. */
    static final class Acquired {
        final byte info;
        final int vendorCode;

        Acquired(byte info, int vendorCode) {
            this.info = info;
            this.vendorCode = vendorCode;
        }
    }

    // Message codes of the engine (BaseMiuiFaceManager of HyperOS).
    private static final int MIUI_POOR_INPUT_QUALITY = 4;
    private static final int MIUI_NO_FACE = 5;
    private static final int MIUI_FACE_TOO_SMALL = 6;
    private static final int MIUI_FACE_TOO_LARGE = 7;
    private static final int MIUI_FACE_LEFT = 8;
    private static final int MIUI_FACE_UP = 9;
    private static final int MIUI_FACE_RIGHT = 10;
    private static final int MIUI_FACE_DOWN = 11;
    private static final int MIUI_LIVENESS_WARNING = 13;
    private static final int MIUI_LIVENESS_FAILED = 14;
    private static final int MIUI_TURN_HEAD_LEFT = 15;
    private static final int MIUI_RAISE_HEAD = 16;
    private static final int MIUI_TURN_HEAD_RIGHT = 17;
    private static final int MIUI_LOWER_HEAD = 18;
    private static final int MIUI_IMAGE_BLURRY = 20;
    private static final int MIUI_EYES_COVERED = 21;
    private static final int MIUI_EYES_CLOSED = 22;
    private static final int MIUI_MOUTH_COVERED = 23;
    private static final int MIUI_FEATURE_READ_ERROR = 24;
    private static final int MIUI_FEATURE_VERSION_ERROR = 25;
    private static final int MIUI_BAD_LIGHT = 26;
    private static final int MIUI_MULTIPLE_FACES = 27;
    private static final int MIUI_FACE_BLURRY = 28;
    private static final int MIUI_FACE_INCOMPLETE = 29;
    private static final int MIUI_TOO_DARK = 30;
    private static final int MIUI_TOO_BRIGHT = 31;
    private static final int MIUI_UNEVEN_LIGHT = 32;
    /** The camera could not be opened (busy or blocked). */
    static final int MIUI_CAMERA_OPEN_FAILED = 1000;
    private static final int MIUI_CAMERA_OPENED = 1001;

    /**
     * The HAL message for an engine message, or null for messages that are not shown: progress
     * and bookkeeping of the engine (continue feeding, compare failed, cancel done), whose
     * outcome arrives as its own callback.
     */
    static Acquired toAcquired(int miuiCode) {
        switch (miuiCode) {
            case MIUI_POOR_INPUT_QUALITY:
            case MIUI_FEATURE_READ_ERROR:
                return of(AcquiredInfo.INSUFFICIENT);
            case MIUI_NO_FACE:
                return of(AcquiredInfo.NOT_DETECTED);
            case MIUI_FACE_TOO_SMALL:
                return of(AcquiredInfo.TOO_FAR);
            case MIUI_FACE_TOO_LARGE:
                return of(AcquiredInfo.TOO_CLOSE);
            case MIUI_FACE_LEFT:
                return of(AcquiredInfo.FACE_TOO_LEFT);
            case MIUI_FACE_UP:
                return of(AcquiredInfo.FACE_TOO_HIGH);
            case MIUI_FACE_RIGHT:
                return of(AcquiredInfo.FACE_TOO_RIGHT);
            case MIUI_FACE_DOWN:
                return of(AcquiredInfo.FACE_TOO_LOW);
            case MIUI_LIVENESS_WARNING:
            case MIUI_LIVENESS_FAILED:
                return vendor(VENDOR_ACQUIRED_NOT_REAL_FACE);
            case MIUI_TURN_HEAD_LEFT:
                return vendor(VENDOR_ACQUIRED_TURN_LEFT);
            case MIUI_RAISE_HEAD:
                return vendor(VENDOR_ACQUIRED_RAISE_HEAD);
            case MIUI_TURN_HEAD_RIGHT:
                return vendor(VENDOR_ACQUIRED_TURN_RIGHT);
            case MIUI_LOWER_HEAD:
                return vendor(VENDOR_ACQUIRED_LOWER_HEAD);
            case MIUI_IMAGE_BLURRY:
            case MIUI_FACE_BLURRY:
                return of(AcquiredInfo.TOO_MUCH_MOTION);
            case MIUI_EYES_COVERED:
                return of(AcquiredInfo.DARK_GLASSES_DETECTED);
            case MIUI_EYES_CLOSED:
                return vendor(VENDOR_ACQUIRED_EYES_CLOSED);
            case MIUI_MOUTH_COVERED:
                return of(AcquiredInfo.MOUTH_COVERING_DETECTED);
            case MIUI_FEATURE_VERSION_ERROR:
                return of(AcquiredInfo.RECALIBRATE);
            case MIUI_BAD_LIGHT:
            case MIUI_UNEVEN_LIGHT:
                return vendor(VENDOR_ACQUIRED_POOR_LIGHT);
            case MIUI_MULTIPLE_FACES:
                return vendor(VENDOR_ACQUIRED_MULTIPLE_FACES);
            case MIUI_FACE_INCOMPLETE:
                return vendor(VENDOR_ACQUIRED_FACE_INCOMPLETE);
            case MIUI_TOO_DARK:
                return of(AcquiredInfo.TOO_DARK);
            case MIUI_TOO_BRIGHT:
                return of(AcquiredInfo.TOO_BRIGHT);
            case MIUI_CAMERA_OPENED:
                return of(AcquiredInfo.START);
            default:
                return null;
        }
    }

    /** The HAL error for an engine error (the engine uses the framework numbering). */
    static byte toError(int miuiError) {
        switch (miuiError) {
            case 1:
                return Error.HW_UNAVAILABLE;
            case 3:
                return Error.TIMEOUT;
            case 4:
                return Error.NO_SPACE;
            case 5:
                return Error.CANCELED;
            case 6:
                return Error.UNABLE_TO_REMOVE;
            default:
                return Error.UNABLE_TO_PROCESS;
        }
    }

    private static Acquired of(byte info) {
        return new Acquired(info, 0);
    }

    private static Acquired vendor(int vendorCode) {
        return new Acquired(AcquiredInfo.VENDOR, vendorCode);
    }
}
