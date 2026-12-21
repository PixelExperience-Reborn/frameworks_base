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

package com.android.settingslib.automation;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A rule: when its trigger holds, its actions are applied, and, if the rule restores, undone
 * once the trigger no longer holds. Settings writes the rules and SystemUI runs them.
 */
public final class AutomationRule {

    /** Connected to the Wi-Fi network {@link #wifiSsid}. */
    public static final String TRIGGER_WIFI = "wifi";
    /** Connected to the Bluetooth device {@link #bluetoothAddress}. */
    public static final String TRIGGER_BLUETOOTH = "bluetooth";
    /** Plugged in to charge. */
    public static final String TRIGGER_CHARGING = "charging";
    /** Wired, USB or Bluetooth headphones connected. */
    public static final String TRIGGER_HEADPHONES = "headphones";
    /** Between {@link #startMinute} and {@link #endMinute} on {@link #days}. */
    public static final String TRIGGER_SCHEDULE = "schedule";

    public static final List<String> TRIGGERS = Collections.unmodifiableList(List.of(
            TRIGGER_WIFI, TRIGGER_BLUETOOTH, TRIGGER_CHARGING, TRIGGER_HEADPHONES,
            TRIGGER_SCHEDULE));

    /** The ringer: {@link #RINGER_SILENT}, {@link #RINGER_VIBRATE} or {@link #RINGER_NORMAL}. */
    public static final String ACTION_RINGER = "ringer";
    /** Do Not Disturb: 1 on, 0 off. */
    public static final String ACTION_DND = "dnd";
    /** Battery Saver: 1 on, 0 off. */
    public static final String ACTION_BATTERY_SAVER = "battery_saver";
    /** Dark theme: 1 on, 0 off. */
    public static final String ACTION_DARK_THEME = "dark_theme";
    /** Auto-rotate: 1 on, 0 off. */
    public static final String ACTION_AUTO_ROTATE = "auto_rotate";
    /** Media volume, in percent. */
    public static final String ACTION_MEDIA_VOLUME = "media_volume";

    public static final List<String> ACTIONS = Collections.unmodifiableList(List.of(
            ACTION_RINGER, ACTION_DND, ACTION_BATTERY_SAVER, ACTION_DARK_THEME,
            ACTION_AUTO_ROTATE, ACTION_MEDIA_VOLUME));

    /** The values of {@link #ACTION_RINGER}, the same as AudioManager's ringer modes. */
    public static final int RINGER_SILENT = 0;
    public static final int RINGER_VIBRATE = 1;
    public static final int RINGER_NORMAL = 2;

    /** Every day of the week in {@link #days}. */
    public static final int EVERY_DAY = 0x7f;

    /** What WifiInfo reports when the name of the network is hidden from the caller. */
    private static final String UNKNOWN_SSID = "<unknown ssid>";

    @NonNull public String id;
    public boolean enabled = true;
    @NonNull public String trigger = TRIGGER_CHARGING;
    @Nullable public String wifiSsid;
    @Nullable public String bluetoothAddress;
    @Nullable public String bluetoothName;
    /** Minutes after midnight. */
    public int startMinute = 22 * 60;
    public int endMinute = 7 * 60;
    /** Days of the week: bit {@code Calendar.DAY_OF_WEEK - 1} for each day. */
    public int days = EVERY_DAY;
    /** Whether to undo the actions once the trigger no longer holds. */
    public boolean restore = true;
    /** Action to value, in the order of {@link #ACTIONS}. */
    @NonNull public final Map<String, Integer> actions = new LinkedHashMap<>();

    public AutomationRule() {
        id = UUID.randomUUID().toString();
    }

    /** Whether the rule has what it needs to run. */
    public boolean isComplete() {
        if (actions.isEmpty()) {
            return false;
        }
        switch (trigger) {
            case TRIGGER_WIFI:
                return !TextUtils.isEmpty(wifiSsid);
            case TRIGGER_BLUETOOTH:
                return !TextUtils.isEmpty(bluetoothAddress);
            case TRIGGER_SCHEDULE:
                return (days & EVERY_DAY) != 0;
            default:
                return TRIGGERS.contains(trigger);
        }
    }

    public void setAction(@NonNull String action, @Nullable Integer value) {
        if (value == null) {
            actions.remove(action);
            return;
        }
        actions.put(action, value);
        // Keep the order of ACTIONS.
        final Map<String, Integer> ordered = new LinkedHashMap<>();
        for (String name : ACTIONS) {
            if (actions.containsKey(name)) {
                ordered.put(name, actions.get(name));
            }
        }
        actions.clear();
        actions.putAll(ordered);
    }

    /** Whether {@code day} (a {@code Calendar.DAY_OF_WEEK}) is one of {@link #days}. */
    public boolean hasDay(int day) {
        return (days & (1 << (day - 1))) != 0;
    }

    /**
     * Whether the schedule holds at {@code now}. A schedule that ends before it starts runs
     * overnight and belongs to the day it starts on; one that ends when it starts lasts the
     * whole day.
     */
    public boolean isScheduleActive(@NonNull Calendar now) {
        final int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        final int today = now.get(Calendar.DAY_OF_WEEK);
        final int yesterday = today == Calendar.SUNDAY ? Calendar.SATURDAY : today - 1;
        if (startMinute == endMinute) {
            return hasDay(today);
        }
        if (startMinute < endMinute) {
            return hasDay(today) && minute >= startMinute && minute < endMinute;
        }
        return (hasDay(today) && minute >= startMinute)
                || (hasDay(yesterday) && minute < endMinute);
    }

    /** The next time after {@code now}, in milliseconds, the schedule starts or ends. */
    public long getNextScheduleChange(@NonNull Calendar now) {
        long next = Long.MAX_VALUE;
        for (int minute : new int[] {startMinute, endMinute}) {
            final Calendar time = (Calendar) now.clone();
            time.set(Calendar.HOUR_OF_DAY, minute / 60);
            time.set(Calendar.MINUTE, minute % 60);
            time.set(Calendar.SECOND, 0);
            time.set(Calendar.MILLISECOND, 0);
            if (!time.after(now)) {
                time.add(Calendar.DAY_OF_MONTH, 1);
            }
            next = Math.min(next, time.getTimeInMillis());
        }
        return next;
    }

    @NonNull
    public JSONObject toJson() throws JSONException {
        final JSONObject json = new JSONObject()
                .put("id", id)
                .put("enabled", enabled)
                .put("trigger", trigger)
                .put("restore", restore);
        switch (trigger) {
            case TRIGGER_WIFI:
                json.put("ssid", wifiSsid);
                break;
            case TRIGGER_BLUETOOTH:
                json.put("address", bluetoothAddress).put("name", bluetoothName);
                break;
            case TRIGGER_SCHEDULE:
                json.put("start", startMinute).put("end", endMinute).put("days", days);
                break;
            default:
                break;
        }
        final JSONObject actionsJson = new JSONObject();
        for (Map.Entry<String, Integer> entry : actions.entrySet()) {
            actionsJson.put(entry.getKey(), (int) entry.getValue());
        }
        return json.put("actions", actionsJson);
    }

    /** Reads a rule; unknown actions are dropped and broken values replaced by defaults. */
    @NonNull
    public static AutomationRule fromJson(@NonNull JSONObject json) {
        final AutomationRule rule = new AutomationRule();
        final String id = json.optString("id");
        if (!TextUtils.isEmpty(id)) {
            rule.id = id;
        }
        rule.enabled = json.optBoolean("enabled", true);
        rule.trigger = json.optString("trigger", TRIGGER_CHARGING);
        rule.restore = json.optBoolean("restore", true);
        rule.wifiSsid = optString(json, "ssid");
        rule.bluetoothAddress = optString(json, "address");
        rule.bluetoothName = optString(json, "name");
        rule.startMinute = clampMinute(json.optInt("start", rule.startMinute));
        rule.endMinute = clampMinute(json.optInt("end", rule.endMinute));
        rule.days = json.optInt("days", EVERY_DAY) & EVERY_DAY;
        final JSONObject actionsJson = json.optJSONObject("actions");
        if (actionsJson != null) {
            for (Iterator<String> it = actionsJson.keys(); it.hasNext(); ) {
                final String action = it.next();
                final Object value = actionsJson.opt(action);
                if (ACTIONS.contains(action) && value instanceof Number) {
                    rule.setAction(action, clampValue(action, ((Number) value).intValue()));
                }
            }
        }
        return rule;
    }

    @Nullable
    private static String optString(@NonNull JSONObject json, @NonNull String name) {
        return json.isNull(name) ? null : json.optString(name, null);
    }

    private static int clampMinute(int minute) {
        return Math.max(0, Math.min(24 * 60 - 1, minute));
    }

    private static int clampValue(@NonNull String action, int value) {
        switch (action) {
            case ACTION_RINGER:
                return Math.max(RINGER_SILENT, Math.min(RINGER_NORMAL, value));
            case ACTION_MEDIA_VOLUME:
                return Math.max(0, Math.min(100, value));
            default:
                return value != 0 ? 1 : 0;
        }
    }

    /**
     * The name of a Wi-Fi network as people see it: without the quotes that WifiInfo and
     * WifiConfiguration put around UTF-8 names, or null if it is unknown.
     */
    @Nullable
    public static String normalizeSsid(@Nullable String ssid) {
        if (TextUtils.isEmpty(ssid) || UNKNOWN_SSID.equals(ssid)) {
            return null;
        }
        if (ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
            return ssid.substring(1, ssid.length() - 1);
        }
        return ssid;
    }

    /** A stable text of what the rule does, to tell when a running rule was changed. */
    @NonNull
    public String fingerprint() {
        try {
            final JSONObject json = toJson();
            json.remove("enabled");
            return json.toString();
        } catch (JSONException e) {
            return id;
        }
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof AutomationRule
                && Objects.equals(fingerprint(), ((AutomationRule) other).fingerprint())
                && enabled == ((AutomationRule) other).enabled;
    }

    @Override
    public int hashCode() {
        return Objects.hash(fingerprint(), enabled);
    }
}
