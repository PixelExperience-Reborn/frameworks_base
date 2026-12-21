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

import android.content.ContentResolver;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Reads and writes the rules kept in {@link Settings.Secure#AUTOMATION_RULES}. */
public final class AutomationRules {
    private static final String TAG = "AutomationRules";
    private static final int VERSION = 1;

    private AutomationRules() {}

    /** Parses the value of the setting; a broken value reads as no rules. */
    @NonNull
    public static List<AutomationRule> parse(@Nullable String value) {
        final List<AutomationRule> rules = new ArrayList<>();
        if (TextUtils.isEmpty(value)) {
            return rules;
        }
        final JSONArray array;
        try {
            array = new JSONObject(value).optJSONArray("rules");
        } catch (JSONException e) {
            Log.w(TAG, "Broken rules", e);
            return rules;
        }
        for (int i = 0; array != null && i < array.length(); i++) {
            final JSONObject item = array.optJSONObject(i);
            if (item != null) {
                rules.add(AutomationRule.fromJson(item));
            }
        }
        return rules;
    }

    @NonNull
    public static String serialize(@NonNull List<AutomationRule> rules) {
        try {
            final JSONArray array = new JSONArray();
            for (AutomationRule rule : rules) {
                array.put(rule.toJson());
            }
            return new JSONObject().put("version", VERSION).put("rules", array).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @NonNull
    public static List<AutomationRule> load(@NonNull ContentResolver resolver, int userId) {
        return parse(Settings.Secure.getStringForUser(resolver,
                Settings.Secure.AUTOMATION_RULES, userId));
    }

    public static void save(@NonNull ContentResolver resolver, int userId,
            @NonNull List<AutomationRule> rules) {
        Settings.Secure.putStringForUser(resolver, Settings.Secure.AUTOMATION_RULES,
                rules.isEmpty() ? null : serialize(rules), userId);
    }

    /** The rule with {@code id}, or null. */
    @Nullable
    public static AutomationRule find(@NonNull List<AutomationRule> rules, @Nullable String id) {
        for (AutomationRule rule : rules) {
            if (rule.id.equals(id)) {
                return rule;
            }
        }
        return null;
    }
}
