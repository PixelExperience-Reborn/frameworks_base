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

import static com.google.common.truth.Truth.assertThat;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Calendar;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class AutomationRuleTest {

    private static Calendar at(int dayOfWeek, int hour, int minute) {
        final Calendar calendar = Calendar.getInstance();
        calendar.set(2026, Calendar.DECEMBER, 1, hour, minute, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        while (calendar.get(Calendar.DAY_OF_WEEK) != dayOfWeek) {
            calendar.add(Calendar.DAY_OF_MONTH, 1);
        }
        return calendar;
    }

    private static AutomationRule schedule(int start, int end, int days) {
        final AutomationRule rule = new AutomationRule();
        rule.trigger = AutomationRule.TRIGGER_SCHEDULE;
        rule.startMinute = start;
        rule.endMinute = end;
        rule.days = days;
        rule.setAction(AutomationRule.ACTION_DND, 1);
        return rule;
    }

    private static int day(int dayOfWeek) {
        return 1 << (dayOfWeek - 1);
    }

    @Test
    public void schedule_sameDay() {
        final AutomationRule rule = schedule(9 * 60, 17 * 60, day(Calendar.MONDAY));
        assertThat(rule.isScheduleActive(at(Calendar.MONDAY, 8, 59))).isFalse();
        assertThat(rule.isScheduleActive(at(Calendar.MONDAY, 9, 0))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.MONDAY, 16, 59))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.MONDAY, 17, 0))).isFalse();
        assertThat(rule.isScheduleActive(at(Calendar.TUESDAY, 10, 0))).isFalse();
    }

    @Test
    public void schedule_overnightBelongsToTheDayItStarts() {
        final AutomationRule rule = schedule(22 * 60, 7 * 60, day(Calendar.FRIDAY));
        assertThat(rule.isScheduleActive(at(Calendar.FRIDAY, 23, 0))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.SATURDAY, 6, 59))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.SATURDAY, 7, 0))).isFalse();
        assertThat(rule.isScheduleActive(at(Calendar.FRIDAY, 6, 0))).isFalse();
        assertThat(rule.isScheduleActive(at(Calendar.SATURDAY, 23, 0))).isFalse();
    }

    @Test
    public void schedule_overnightAcrossTheWeek() {
        final AutomationRule rule = schedule(22 * 60, 7 * 60, day(Calendar.SATURDAY));
        assertThat(rule.isScheduleActive(at(Calendar.SUNDAY, 6, 0))).isTrue();
    }

    @Test
    public void schedule_sameStartAndEndLastsTheWholeDay() {
        final AutomationRule rule = schedule(0, 0, day(Calendar.SUNDAY));
        assertThat(rule.isScheduleActive(at(Calendar.SUNDAY, 0, 0))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.SUNDAY, 23, 59))).isTrue();
        assertThat(rule.isScheduleActive(at(Calendar.MONDAY, 0, 0))).isFalse();
    }

    @Test
    public void nextScheduleChange_isTheNearestStartOrEnd() {
        final AutomationRule rule = schedule(22 * 60, 7 * 60, AutomationRule.EVERY_DAY);
        final Calendar now = at(Calendar.MONDAY, 21, 30);
        final Calendar expected = at(Calendar.MONDAY, 22, 0);
        assertThat(rule.getNextScheduleChange(now)).isEqualTo(expected.getTimeInMillis());

        final Calendar atStart = at(Calendar.MONDAY, 22, 0);
        final Calendar end = (Calendar) atStart.clone();
        end.add(Calendar.HOUR_OF_DAY, 9);
        assertThat(rule.getNextScheduleChange(atStart)).isEqualTo(end.getTimeInMillis());
    }

    @Test
    public void json_roundTrip() throws Exception {
        final AutomationRule rule = new AutomationRule();
        rule.trigger = AutomationRule.TRIGGER_WIFI;
        rule.wifiSsid = "Home";
        rule.restore = false;
        rule.setAction(AutomationRule.ACTION_MEDIA_VOLUME, 40);
        rule.setAction(AutomationRule.ACTION_RINGER, AutomationRule.RINGER_VIBRATE);

        final List<AutomationRule> parsed =
                AutomationRules.parse(AutomationRules.serialize(List.of(rule)));

        assertThat(parsed).hasSize(1);
        final AutomationRule copy = parsed.get(0);
        assertThat(copy).isEqualTo(rule);
        assertThat(copy.id).isEqualTo(rule.id);
        assertThat(copy.wifiSsid).isEqualTo("Home");
        assertThat(copy.restore).isFalse();
        // Kept in the order of ACTIONS, whatever order they were set in.
        assertThat(copy.actions.keySet()).containsExactly(
                AutomationRule.ACTION_RINGER, AutomationRule.ACTION_MEDIA_VOLUME).inOrder();
    }

    @Test
    public void parse_dropsUnknownActionsAndClampsValues() {
        final String json = "{\"rules\":[{\"id\":\"a\",\"trigger\":\"charging\","
                + "\"actions\":{\"ringer\":9,\"media_volume\":250,\"teleport\":1,"
                + "\"dnd\":5}}]}";

        final AutomationRule rule = AutomationRules.parse(json).get(0);

        assertThat(rule.actions).containsExactly(
                AutomationRule.ACTION_RINGER, AutomationRule.RINGER_NORMAL,
                AutomationRule.ACTION_DND, 1,
                AutomationRule.ACTION_MEDIA_VOLUME, 100);
        assertThat(rule.isComplete()).isTrue();
    }

    @Test
    public void parse_brokenValueReadsAsNoRules() {
        assertThat(AutomationRules.parse("{not json")).isEmpty();
        assertThat(AutomationRules.parse(null)).isEmpty();
    }

    @Test
    public void isComplete_needsATriggerDetailAndAnAction() {
        final AutomationRule rule = new AutomationRule();
        rule.trigger = AutomationRule.TRIGGER_WIFI;
        rule.setAction(AutomationRule.ACTION_DND, 1);
        assertThat(rule.isComplete()).isFalse();
        rule.wifiSsid = "Home";
        assertThat(rule.isComplete()).isTrue();
        rule.setAction(AutomationRule.ACTION_DND, null);
        assertThat(rule.isComplete()).isFalse();
    }

    @Test
    public void normalizeSsid() {
        assertThat(AutomationRule.normalizeSsid("\"Home\"")).isEqualTo("Home");
        assertThat(AutomationRule.normalizeSsid("486f6d65")).isEqualTo("486f6d65");
        assertThat(AutomationRule.normalizeSsid("<unknown ssid>")).isNull();
        assertThat(AutomationRule.normalizeSsid("")).isNull();
    }
}
