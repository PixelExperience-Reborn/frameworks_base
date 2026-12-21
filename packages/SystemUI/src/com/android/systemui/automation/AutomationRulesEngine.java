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

package com.android.systemui.automation;

import static com.android.settingslib.automation.AutomationRule.ACTION_AUTO_ROTATE;
import static com.android.settingslib.automation.AutomationRule.ACTION_BATTERY_SAVER;
import static com.android.settingslib.automation.AutomationRule.ACTION_DARK_THEME;
import static com.android.settingslib.automation.AutomationRule.ACTION_DND;
import static com.android.settingslib.automation.AutomationRule.ACTION_MEDIA_VOLUME;
import static com.android.settingslib.automation.AutomationRule.ACTION_RINGER;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.UiModeManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.internal.view.RotationPolicy;
import com.android.settingslib.automation.AutomationRule;
import com.android.settingslib.automation.AutomationRules;
import com.android.systemui.CoreStartable;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.policy.BatteryController;
import com.android.systemui.util.settings.SecureSettings;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;

import javax.inject.Inject;

/**
 * Runs the rules people make in Settings ({@link Settings.Secure#AUTOMATION_RULES}): when the
 * trigger of a rule starts to hold, the settings it names are changed, and when it stops, they
 * are put back unless the person changed them in the meantime. Everything runs on the
 * background thread.
 *
 * <p>What a running rule changed is kept in device-protected storage, so a restart of SystemUI
 * neither applies a rule twice nor forgets what to put back.
 */
@SysUISingleton
public class AutomationRulesEngine implements CoreStartable {
    private static final String TAG = "AutomationRules";

    private static final String STATE_PREFS = "automation_rules_state";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final String KEY_RESTORE = "restore";
    private static final String KEY_BEFORE = "before";
    private static final String KEY_SET = "set";

    /**
     * How long after start rules that were running before are left alone when their trigger
     * does not hold: Wi-Fi and Bluetooth take a moment to connect after a boot.
     */
    private static final long SETTLE_MILLIS = 60_000;

    private final Context mContext;
    private final Handler mBgHandler;
    private final Executor mBgExecutor;
    private final UserTracker mUserTracker;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final BatteryController mBatteryController;
    private final SecureSettings mSecureSettings;

    // Touched on the background thread only.
    private AudioManager mAudioManager;
    private NotificationManager mNotificationManager;
    private PowerManager mPowerManager;
    private UiModeManager mUiModeManager;
    private AlarmManager mAlarmManager;
    private WifiManager mWifiManager;
    private BluetoothAdapter mBluetoothAdapter;
    private SharedPreferences mStatePrefs;
    private int mUserId;
    private long mStartedAt;
    private boolean mAlarmSet;
    private List<AutomationRule> mRules = new ArrayList<>();
    /** Rules that were running when SystemUI started. */
    private final Set<String> mCarriedOver = new ArraySet<>();
    private final Map<Network, String> mWifiNetworks = new ArrayMap<>();
    private final Set<String> mBluetoothDevices = new ArraySet<>();
    private boolean mPluggedIn;
    private boolean mHeadphones;

    private final Runnable mEvaluate = this::evaluate;

    @Inject
    public AutomationRulesEngine(Context context, @Background Handler bgHandler,
            @Background Executor bgExecutor, UserTracker userTracker,
            BroadcastDispatcher broadcastDispatcher, BatteryController batteryController,
            SecureSettings secureSettings) {
        mContext = context;
        mBgHandler = bgHandler;
        mBgExecutor = bgExecutor;
        mUserTracker = userTracker;
        mBroadcastDispatcher = broadcastDispatcher;
        mBatteryController = batteryController;
        mSecureSettings = secureSettings;
    }

    @Override
    public void start() {
        mBgHandler.post(this::init);
    }

    private void init() {
        mStartedAt = SystemClock.elapsedRealtime();
        mAudioManager = mContext.getSystemService(AudioManager.class);
        mNotificationManager = mContext.getSystemService(NotificationManager.class);
        mPowerManager = mContext.getSystemService(PowerManager.class);
        mUiModeManager = mContext.getSystemService(UiModeManager.class);
        mAlarmManager = mContext.getSystemService(AlarmManager.class);
        mWifiManager = mContext.getSystemService(WifiManager.class);
        final BluetoothManager bluetoothManager =
                mContext.getSystemService(BluetoothManager.class);
        mBluetoothAdapter = bluetoothManager != null ? bluetoothManager.getAdapter() : null;
        mStatePrefs = mContext.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        mUserId = mUserTracker.getUserId();
        mCarriedOver.addAll(loadStates(mUserId).keySet());

        mSecureSettings.registerContentObserverForUserSync(Settings.Secure.AUTOMATION_RULES,
                new ContentObserver(mBgHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        reloadRules();
                    }
                }, UserHandle.USER_ALL);
        mUserTracker.addCallback(new UserTracker.Callback() {
            @Override
            public void onUserChanged(int newUser, @NonNull Context userContext) {
                switchUser(newUser);
            }
        }, mBgExecutor);

        final ConnectivityManager connectivityManager =
                mContext.getSystemService(ConnectivityManager.class);
        if (connectivityManager != null) {
            connectivityManager.registerNetworkCallback(new NetworkRequest.Builder()
                    .clearCapabilities()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build(), mWifiCallback, mBgHandler);
        }

        final IntentFilter bluetoothFilter = new IntentFilter();
        bluetoothFilter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        bluetoothFilter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        bluetoothFilter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        mBroadcastDispatcher.registerReceiver(mBluetoothReceiver, bluetoothFilter, mBgExecutor,
                UserHandle.ALL);
        loadBluetoothDevices();

        final IntentFilter timeFilter = new IntentFilter();
        timeFilter.addAction(Intent.ACTION_TIME_CHANGED);
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        timeFilter.addAction(Intent.ACTION_DATE_CHANGED);
        mBroadcastDispatcher.registerReceiver(mTimeReceiver, timeFilter, mBgExecutor,
                UserHandle.ALL);

        if (mAudioManager != null) {
            mAudioManager.registerAudioDeviceCallback(mAudioDeviceCallback, mBgHandler);
            mHeadphones = hasHeadphones();
        }
        mBatteryController.addCallback(mBatteryCallback);

        mRules = AutomationRules.parse(
                mSecureSettings.getStringForUser(Settings.Secure.AUTOMATION_RULES, mUserId));
        evaluate();
    }

    private void reloadRules() {
        mRules = AutomationRules.parse(
                mSecureSettings.getStringForUser(Settings.Secure.AUTOMATION_RULES, mUserId));
        evaluate();
    }

    private void switchUser(int newUser) {
        if (newUser == mUserId) {
            return;
        }
        // The rules of the person who left stop, and theirs start.
        final Map<String, JSONObject> states = loadStates(mUserId);
        for (JSONObject state : states.values()) {
            end(state);
        }
        saveStates(mUserId, new ArrayMap<>());
        mCarriedOver.clear();
        mUserId = newUser;
        reloadRules();
    }

    /** Starts the rules whose trigger now holds and ends the ones whose trigger stopped. */
    private void evaluate() {
        mBgHandler.removeCallbacks(mEvaluate);
        if (mStatePrefs == null) {
            return;
        }
        final Calendar now = Calendar.getInstance();
        final Map<String, JSONObject> states = loadStates(mUserId);
        // In the order of the list, so of two rules that change one setting the lower wins.
        final Map<String, AutomationRule> active = new LinkedHashMap<>();
        for (AutomationRule rule : mRules) {
            if (rule.enabled && rule.isComplete() && holds(rule, now)) {
                active.put(rule.id, rule);
            }
        }
        boolean changed = false;
        long settleLeft = 0;

        // End first, so a rule that takes over from another starts from the settings the
        // other one put back.
        for (Iterator<Map.Entry<String, JSONObject>> it = states.entrySet().iterator();
                it.hasNext(); ) {
            final Map.Entry<String, JSONObject> entry = it.next();
            final AutomationRule rule = active.get(entry.getKey());
            if (rule != null && rule.fingerprint().equals(
                    entry.getValue().optString(KEY_FINGERPRINT))) {
                continue;
            }
            final long sinceStart = SystemClock.elapsedRealtime() - mStartedAt;
            if (rule == null && mCarriedOver.contains(entry.getKey())
                    && sinceStart < SETTLE_MILLIS) {
                settleLeft = Math.max(settleLeft, SETTLE_MILLIS - sinceStart);
                continue;
            }
            Log.i(TAG, "Ending rule " + entry.getKey());
            end(entry.getValue());
            mCarriedOver.remove(entry.getKey());
            it.remove();
            changed = true;
        }
        for (AutomationRule rule : active.values()) {
            if (states.containsKey(rule.id)) {
                continue;
            }
            Log.i(TAG, "Starting rule " + rule.id);
            final JSONObject state = start(rule);
            if (state != null) {
                states.put(rule.id, state);
                changed = true;
            }
        }
        if (changed) {
            saveStates(mUserId, states);
        }
        if (settleLeft > 0) {
            mBgHandler.postDelayed(mEvaluate, settleLeft);
        }
        scheduleNextChange(now);
    }

    private boolean holds(@NonNull AutomationRule rule, @NonNull Calendar now) {
        switch (rule.trigger) {
            case AutomationRule.TRIGGER_WIFI:
                return mWifiNetworks.containsValue(rule.wifiSsid);
            case AutomationRule.TRIGGER_BLUETOOTH:
                return rule.bluetoothAddress != null
                        && mBluetoothDevices.contains(rule.bluetoothAddress.toUpperCase());
            case AutomationRule.TRIGGER_CHARGING:
                return mPluggedIn;
            case AutomationRule.TRIGGER_HEADPHONES:
                return mHeadphones;
            case AutomationRule.TRIGGER_SCHEDULE:
                return rule.isScheduleActive(now);
            default:
                return false;
        }
    }

    @Nullable
    private JSONObject start(@NonNull AutomationRule rule) {
        final JSONObject before = new JSONObject();
        final JSONObject set = new JSONObject();
        try {
            for (Map.Entry<String, Integer> action : rule.actions.entrySet()) {
                final Integer current = read(action.getKey());
                if (current == null) {
                    continue;
                }
                final int target = toRaw(action.getKey(), action.getValue());
                before.put(action.getKey(), (int) current);
                set.put(action.getKey(), target);
                if (current != target) {
                    write(action.getKey(), target);
                }
            }
            return new JSONObject()
                    .put(KEY_FINGERPRINT, rule.fingerprint())
                    .put(KEY_RESTORE, rule.restore)
                    .put(KEY_BEFORE, before)
                    .put(KEY_SET, set);
        } catch (JSONException e) {
            Log.w(TAG, "Couldn't keep the state of rule " + rule.id, e);
            return null;
        }
    }

    private void end(@NonNull JSONObject state) {
        final JSONObject before = state.optJSONObject(KEY_BEFORE);
        final JSONObject set = state.optJSONObject(KEY_SET);
        if (!state.optBoolean(KEY_RESTORE, true) || before == null || set == null) {
            return;
        }
        for (Iterator<String> it = set.keys(); it.hasNext(); ) {
            final String action = it.next();
            if (!before.has(action)) {
                continue;
            }
            final int previous = before.optInt(action);
            final Integer current = read(action);
            // Leave alone what the person changed while the rule ran.
            if (current != null && current == set.optInt(action, Integer.MIN_VALUE)
                    && current != previous) {
                write(action, previous);
            }
        }
    }

    /** The current value of what {@code action} changes, or null if it can't be read. */
    @Nullable
    private Integer read(@NonNull String action) {
        try {
            switch (action) {
                case ACTION_RINGER:
                    return mAudioManager.getRingerModeInternal();
                case ACTION_DND:
                    return mNotificationManager.getZenMode() != Settings.Global.ZEN_MODE_OFF
                            ? 1 : 0;
                case ACTION_BATTERY_SAVER:
                    return mPowerManager.isPowerSaveMode() ? 1 : 0;
                case ACTION_DARK_THEME:
                    return (mContext.getResources().getConfiguration().uiMode
                            & Configuration.UI_MODE_NIGHT_MASK)
                            == Configuration.UI_MODE_NIGHT_YES ? 1 : 0;
                case ACTION_AUTO_ROTATE:
                    return RotationPolicy.isRotationLocked(mContext) ? 0 : 1;
                case ACTION_MEDIA_VOLUME:
                    return mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                default:
                    return null;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Couldn't read " + action, e);
            return null;
        }
    }

    /** The value {@link #read} reports once the rule's {@code value} is applied. */
    private int toRaw(@NonNull String action, int value) {
        if (ACTION_MEDIA_VOLUME.equals(action)) {
            final int min = mAudioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC);
            final int max = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return min + Math.round((max - min) * value / 100f);
        }
        return value;
    }

    private void write(@NonNull String action, int value) {
        try {
            switch (action) {
                case ACTION_RINGER:
                    mAudioManager.setRingerModeInternal(value);
                    break;
                case ACTION_DND:
                    mNotificationManager.setZenMode(value != 0
                                    ? Settings.Global.ZEN_MODE_IMPORTANT_INTERRUPTIONS
                                    : Settings.Global.ZEN_MODE_OFF,
                            null, TAG, /* fromUser= */ true);
                    break;
                case ACTION_BATTERY_SAVER:
                    mPowerManager.setPowerSaveModeEnabled(value != 0);
                    break;
                case ACTION_DARK_THEME:
                    mUiModeManager.setNightModeActivated(value != 0);
                    break;
                case ACTION_AUTO_ROTATE:
                    RotationPolicy.setRotationLock(mContext, value == 0, TAG);
                    break;
                case ACTION_MEDIA_VOLUME:
                    mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Couldn't change " + action, e);
        }
    }

    /** Wakes up when the next schedule starts or ends. */
    private void scheduleNextChange(@NonNull Calendar now) {
        long next = Long.MAX_VALUE;
        for (AutomationRule rule : mRules) {
            if (rule.enabled && rule.isComplete()
                    && AutomationRule.TRIGGER_SCHEDULE.equals(rule.trigger)) {
                next = Math.min(next, rule.getNextScheduleChange(now));
            }
        }
        if (mAlarmSet) {
            mAlarmManager.cancel(mAlarmListener);
            mAlarmSet = false;
        }
        if (next != Long.MAX_VALUE) {
            mAlarmManager.setExact(AlarmManager.RTC_WAKEUP, next, TAG, mAlarmListener,
                    mBgHandler);
            mAlarmSet = true;
        }
    }

    private final AlarmManager.OnAlarmListener mAlarmListener = () -> {
        mAlarmSet = false;
        evaluate();
    };

    @NonNull
    private Map<String, JSONObject> loadStates(int userId) {
        final Map<String, JSONObject> states = new ArrayMap<>();
        final String value = mStatePrefs.getString(String.valueOf(userId), null);
        if (value == null) {
            return states;
        }
        try {
            final JSONObject json = new JSONObject(value);
            for (Iterator<String> it = json.keys(); it.hasNext(); ) {
                final String id = it.next();
                final JSONObject state = json.optJSONObject(id);
                if (state != null) {
                    states.put(id, state);
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "Broken rule state", e);
        }
        return states;
    }

    private void saveStates(int userId, @NonNull Map<String, JSONObject> states) {
        final SharedPreferences.Editor editor = mStatePrefs.edit();
        if (states.isEmpty()) {
            editor.remove(String.valueOf(userId));
        } else {
            editor.putString(String.valueOf(userId), new JSONObject(states).toString());
        }
        editor.apply();
    }

    private final ConnectivityManager.NetworkCallback mWifiCallback =
            new ConnectivityManager.NetworkCallback(
                    ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                @Override
                public void onCapabilitiesChanged(@NonNull Network network,
                        @NonNull NetworkCapabilities capabilities) {
                    String ssid = null;
                    if (capabilities.getTransportInfo() instanceof WifiInfo) {
                        ssid = AutomationRule.normalizeSsid(
                                ((WifiInfo) capabilities.getTransportInfo()).getSSID());
                    }
                    if (ssid == null) {
                        ssid = connectedSsid();
                    }
                    if (!Objects.equals(mWifiNetworks.put(network, ssid), ssid)) {
                        evaluate();
                    }
                }

                @Override
                public void onLost(@NonNull Network network) {
                    if (mWifiNetworks.containsKey(network)) {
                        mWifiNetworks.remove(network);
                        evaluate();
                    }
                }
            };

    @SuppressWarnings("deprecation")
    @Nullable
    private String connectedSsid() {
        final WifiInfo info = mWifiManager != null ? mWifiManager.getConnectionInfo() : null;
        return info != null ? AutomationRule.normalizeSsid(info.getSSID()) : null;
    }

    private void loadBluetoothDevices() {
        mBluetoothDevices.clear();
        try {
            if (mBluetoothAdapter == null || !mBluetoothAdapter.isEnabled()) {
                return;
            }
            final Set<BluetoothDevice> bonded = mBluetoothAdapter.getBondedDevices();
            if (bonded == null) {
                return;
            }
            for (BluetoothDevice device : bonded) {
                if (device.isConnected()) {
                    mBluetoothDevices.add(device.getAddress().toUpperCase());
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Couldn't read the Bluetooth devices", e);
        }
    }

    private final BroadcastReceiver mBluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final BluetoothDevice device =
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            final String action = intent.getAction();
            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) && device != null) {
                mBluetoothDevices.add(device.getAddress().toUpperCase());
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action) && device != null) {
                mBluetoothDevices.remove(device.getAddress().toUpperCase());
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                loadBluetoothDevices();
            }
            evaluate();
        }
    };

    private final BroadcastReceiver mTimeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            evaluate();
        }
    };

    private boolean hasHeadphones() {
        for (AudioDeviceInfo device : mAudioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLE_HEADSET:
                case AudioDeviceInfo.TYPE_HEARING_AID:
                    return true;
                default:
                    break;
            }
        }
        return false;
    }

    private final AudioDeviceCallback mAudioDeviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            updateHeadphones();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            updateHeadphones();
        }

        private void updateHeadphones() {
            final boolean headphones = hasHeadphones();
            if (headphones != mHeadphones) {
                mHeadphones = headphones;
                evaluate();
            }
        }
    };

    private final BatteryController.BatteryStateChangeCallback mBatteryCallback =
            new BatteryController.BatteryStateChangeCallback() {
                @Override
                public void onBatteryLevelChanged(int level, boolean pluggedIn,
                        boolean charging) {
                    mBgHandler.post(() -> {
                        if (pluggedIn != mPluggedIn) {
                            mPluggedIn = pluggedIn;
                            evaluate();
                        }
                    });
                }
            };
}
