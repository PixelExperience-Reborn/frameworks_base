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

import static com.google.common.truth.Truth.assertThat;

import android.content.Intent;
import android.os.Process;
import android.os.UserHandle;
import android.util.ArrayMap;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class PausePointPolicyTest {
    private static final long NOW = 1_797_854_400_000L;
    private static final String TARGET = "com.example.video";
    private static final String SETTINGS = "com.android.settings";
    private static final int LAUNCHER_UID = UserHandle.getUid(0, 10_050);
    private static final int TARGET_UID = UserHandle.getUid(0, 10_100);
    private static final Set<String> LAUNCHER = Set.of(Intent.CATEGORY_LAUNCHER);

    private static PausePointPolicy.UserState state(Map<String, Long> allowances) {
        return new PausePointPolicy.UserState(true, Set.of(TARGET, SETTINGS), allowances);
    }

    private static boolean pause(PausePointPolicy.UserState state, String action,
            Set<String> categories, int callingUid, String target) {
        return PausePointPolicy.shouldPause(state, action, categories, callingUid, target,
                TARGET_UID, SETTINGS, NOW);
    }

    @Test
    public void parsePackages_dropsBlankEntries() {
        assertThat(PausePointPolicy.parsePackages(" a.b ::c.d: ")).containsExactly("a.b", "c.d");
        assertThat(PausePointPolicy.parsePackages(null)).isEmpty();
        assertThat(PausePointPolicy.parsePackages("")).isEmpty();
    }

    @Test
    public void parseAllowances_keepsRunningOnes() {
        final Map<String, Long> allowances = PausePointPolicy.parseAllowances(
                "a.b=" + (NOW + 60_000) + ":c.d=" + (NOW - 1) + ":broken:e.f=x:=5:g.h=",
                NOW);
        assertThat(allowances).containsExactly("a.b", NOW + 60_000);
    }

    @Test
    public void parseAllowances_capsLongOnes() {
        final Map<String, Long> allowances = PausePointPolicy.parseAllowances(
                "a.b=" + Long.MAX_VALUE, NOW);
        assertThat(allowances).containsExactly("a.b",
                NOW + PausePointPolicy.MAX_ALLOWANCE_MILLIS);
    }

    @Test
    public void parseAllowances_keepsTheLatestOfTwo() {
        final Map<String, Long> allowances = PausePointPolicy.parseAllowances(
                "a.b=" + (NOW + 5) + ":a.b=" + (NOW + 9) + ":a.b=" + (NOW + 7), NOW);
        assertThat(allowances).containsExactly("a.b", NOW + 9);
    }

    @Test
    public void launcherOpensPickedApp_pauses() {
        assertThat(pause(state(Collections.emptyMap()), Intent.ACTION_MAIN, LAUNCHER,
                LAUNCHER_UID, TARGET)).isTrue();
    }

    @Test
    public void turnedOff_doesNotPause() {
        final PausePointPolicy.UserState off = new PausePointPolicy.UserState(false,
                Set.of(TARGET), Collections.emptyMap());
        assertThat(pause(off, Intent.ACTION_MAIN, LAUNCHER, LAUNCHER_UID, TARGET)).isFalse();
    }

    @Test
    public void appNotPicked_doesNotPause() {
        assertThat(pause(state(Collections.emptyMap()), Intent.ACTION_MAIN, LAUNCHER,
                LAUNCHER_UID, "com.example.other")).isFalse();
    }

    @Test
    public void notALauncherLaunch_doesNotPause() {
        final PausePointPolicy.UserState state = state(Collections.emptyMap());
        assertThat(pause(state, Intent.ACTION_VIEW, LAUNCHER, LAUNCHER_UID, TARGET)).isFalse();
        assertThat(pause(state, Intent.ACTION_MAIN, null, LAUNCHER_UID, TARGET)).isFalse();
        assertThat(pause(state, Intent.ACTION_MAIN, Set.of(Intent.CATEGORY_DEFAULT),
                LAUNCHER_UID, TARGET)).isFalse();
    }

    @Test
    public void systemOrTheAppItself_doesNotPause() {
        final PausePointPolicy.UserState state = state(Collections.emptyMap());
        assertThat(pause(state, Intent.ACTION_MAIN, LAUNCHER, Process.SYSTEM_UID, TARGET))
                .isFalse();
        assertThat(pause(state, Intent.ACTION_MAIN, LAUNCHER, TARGET_UID, TARGET)).isFalse();
        assertThat(pause(state, Intent.ACTION_MAIN, LAUNCHER,
                UserHandle.getUid(10, UserHandle.getAppId(TARGET_UID)), TARGET)).isFalse();
    }

    @Test
    public void pausePointScreenItself_neverPauses() {
        assertThat(pause(state(Collections.emptyMap()), Intent.ACTION_MAIN, LAUNCHER,
                LAUNCHER_UID, SETTINGS)).isFalse();
    }

    @Test
    public void runningAllowance_doesNotPause() {
        final Map<String, Long> allowances = new ArrayMap<>();
        allowances.put(TARGET, NOW + 1);
        assertThat(pause(state(allowances), Intent.ACTION_MAIN, LAUNCHER, LAUNCHER_UID,
                TARGET)).isFalse();
    }

    @Test
    public void endedAllowance_pauses() {
        final Map<String, Long> allowances = new ArrayMap<>();
        allowances.put(TARGET, NOW);
        assertThat(pause(state(allowances), Intent.ACTION_MAIN, LAUNCHER, LAUNCHER_UID,
                TARGET)).isTrue();
    }
}
