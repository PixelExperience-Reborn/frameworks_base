/*
 * SPDX-FileCopyrightText: PixelExperience-Reborn
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.policy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.android.internal.os.BackgroundThread;
import com.android.settingslib.applications.InterestingConfigChanges;
import com.android.systemui.FontSizeUtils;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;

import java.util.ArrayList;
import java.util.Objects;

/**
 * PixelExperience: network speed in the status bar. Two lines, the speed of both directions
 * together over its unit; read every second while the screen is on and redrawn only when what
 * it shows changes, at a low frame rate category. Like the network speed of HyperOS, it counts
 * the traffic of the network interfaces without the loopback ("lo", traffic of the device to
 * itself, such as a local proxy) and shows only while a network is connected. The interface of a
 * VPN is not counted either: its traffic goes out again through Wi-Fi or mobile data, and the
 * speed would show twice as high as it is.
 * The counters are read on a background thread, as on HyperOS: each read is a binder call to
 * the network statistics service, which must not hold up a frame of the status bar.
 * Settings.Secure (System > Status bar > Status bar icons > Network speed):
 * - pe_network_traffic_enabled: show it (default off);
 * - pe_network_traffic_autohide: hide it once the network has been idle for a few seconds
 *   (default on); it shows again at the first busy second;
 * - pe_network_traffic_unit: 0 bytes per second, 1 bits per second.
 * It has no colors of its own: like the clock, PhoneStatusBarViewController registers it with
 * the DarkIconDispatcher of its display, so it is light over dark content and dark over light.
 */
public class NetworkTraffic extends TextView implements DarkReceiver {
    public static final String ENABLED = "pe_network_traffic_enabled";
    public static final String AUTOHIDE = "pe_network_traffic_autohide";
    public static final String UNIT = "pe_network_traffic_unit";

    private static final long INTERVAL_MS = 1000;
    // TrafficStats keeps each result for a second (its rate-limit cache of the stats service):
    // a read exactly a second after the last one could get the same numbers again, a false
    // idle second (and a doubled next one) in the middle of a download. The next read starts a
    // little later; the speed is worked out over the time that really passed.
    private static final long STATS_CACHE_MARGIN_MS = 50;
    // Below this the network counts as idle (bytes per second).
    private static final long IDLE_BYTES_PER_SECOND = 1024;
    // With autohide, how long the network has to stay idle before the speed hides. A download
    // has pauses of a second or two (between files, while a server answers): shorter than
    // this, so the speed does not blink on and off while something loads.
    private static final long IDLE_HIDE_MS = 4000;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mEnabled;
    private boolean mAutoHide = true;
    private boolean mBits;
    private boolean mScreenOn = true;
    private boolean mAttached;

    // Reads the counters while the speed is on and the screen is on, otherwise null.
    private Sampler mSampler;
    // When the network was last busy (elapsed realtime), for autohide.
    private long mLastActiveTime;
    // The default network, null while there is none (onAvailable/onLost, as on HyperOS).
    private Network mDefaultNetwork;
    private ConnectivityManager mConnectivityManager;

    // What the view shows now: show() redraws only what changed, so a steady speed (such as
    // 0.0 kB/s with autohide off) costs no frame at all.
    private String mShownText;

    // Like the clock, the view loads its sizes again when the density (a forced screen
    // resolution, Display size) or the font scale changes; otherwise it keeps the pixel sizes
    // of the density it was created with, larger or smaller than the icons next to it.
    private final InterestingConfigChanges mInterestingConfigChanges =
            new InterestingConfigChanges(
                    ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY);

    // The counters are read and the VPNs are followed on this thread.
    private final Handler mStatsHandler = BackgroundThread.getHandler();
    // Interfaces of the VPNs that are up. On mStatsHandler only, like the generation, which
    // changes with them.
    private final ArrayMap<Network, String> mVpnInterfaces = new ArrayMap<>();
    private int mVpnGeneration;

    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            readSettings();
        }
    };

    // Called on mHandler, the main thread.
    private final ConnectivityManager.NetworkCallback mNetworkCallback =
            new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            mDefaultNetwork = network;
        }

        @Override
        public void onLost(Network network) {
            // When the default network changes, the new one comes with onAvailable.
            if (network.equals(mDefaultNetwork)) {
                mDefaultNetwork = null;
                setVisibility(View.GONE);
            }
        }
    };

    // Called on mStatsHandler. The request leaves out the default capabilities, one of which is
    // not being a VPN.
    private static final NetworkRequest VPN_REQUEST = new NetworkRequest.Builder()
            .clearCapabilities()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .build();
    private final ConnectivityManager.NetworkCallback mVpnCallback =
            new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            setVpnInterface(network, properties.getInterfaceName());
        }

        @Override
        public void onLost(Network network) {
            setVpnInterface(network, null);
        }
    };

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_USER_SWITCHED.equals(action)) {
                readSettings();
                return;
            }
            mScreenOn = Intent.ACTION_SCREEN_ON.equals(action);
            schedule();
        }
    };

    public NetworkTraffic(Context context) {
        this(context, null);
    }

    public NetworkTraffic(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public NetworkTraffic(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        // The clock's text appearance (font) comes from the layout; smaller, two lines and
        // tabular digits so the width does not jump every second.
        setGravity(Gravity.CENTER);
        setFontFeatureSettings("tnum");
        setMaxLines(2);
        setIncludeFontPadding(false);
        setLineSpacing(0, 0.85f);
        reloadDimens();
        setVisibility(View.GONE);
        // SurfaceFlinger lowers the refresh rate once the screen has not changed for its idle
        // time (about a second), and a redraw of the status bar every second keeps restarting
        // it. With the low frame rate category, the status bar window votes a low rate for the
        // frames where only this view changes. Only displays with an adaptive refresh rate take
        // the category: on one that switches between modes (60, 90 and 120 Hz) SurfaceFlinger
        // ignores it, and there the default vote of the status bar window for the lowest rate
        // (ViewRootImpl) keeps a running indicator from holding the peak rate.
        if (android.view.flags.Flags.toolkitSetFrameRateReadOnly()) {
            setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_LOW);
        }
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (mInterestingConfigChanges.applyNewConfig(newConfig)) {
            reloadDimens();
        }
    }

    /** Text size and end margin: in pixels of the current density. */
    private void reloadDimens() {
        FontSizeUtils.updateFontSize(this, R.dimen.pe_network_traffic_text_size);
        if (getLayoutParams() instanceof ViewGroup.MarginLayoutParams params) {
            int margin = getResources().getDimensionPixelSize(R.dimen.pe_network_traffic_margin);
            if (params.getMarginEnd() != margin) {
                params.setMarginEnd(margin);
                setLayoutParams(params);
            }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAttached) {
            return;
        }
        mAttached = true;
        for (String key : new String[] {ENABLED, AUTOHIDE, UNIT}) {
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(key), false, mObserver, UserHandle.USER_ALL);
        }
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_SWITCHED);
        // Protected system broadcasts only.
        mContext.registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
        mConnectivityManager = mContext.getSystemService(ConnectivityManager.class);
        if (mConnectivityManager != null) {
            // Reports the current default network at once, if there is one.
            mConnectivityManager.registerDefaultNetworkCallback(mNetworkCallback, mHandler);
            // Reports the VPNs that are up, if there are any.
            mStatsHandler.post(mVpnInterfaces::clear);
            mConnectivityManager.registerNetworkCallback(VPN_REQUEST, mVpnCallback, mStatsHandler);
        }
        readSettings();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (!mAttached) {
            return;
        }
        mAttached = false;
        stopSampler();
        mContext.getContentResolver().unregisterContentObserver(mObserver);
        mContext.unregisterReceiver(mReceiver);
        if (mConnectivityManager != null) {
            mConnectivityManager.unregisterNetworkCallback(mNetworkCallback);
            mConnectivityManager.unregisterNetworkCallback(mVpnCallback);
            mConnectivityManager = null;
        }
        mDefaultNetwork = null;
    }

    private void readSettings() {
        mEnabled = secure(ENABLED, 0) == 1;
        mAutoHide = secure(AUTOHIDE, 1) == 1;
        mBits = secure(UNIT, 0) == 1;
        schedule();
    }

    private int secure(String key, int def) {
        return Settings.Secure.getIntForUser(mContext.getContentResolver(), key, def,
                UserHandle.USER_CURRENT);
    }

    private void schedule() {
        stopSampler();
        if (mEnabled && mScreenOn && mAttached) {
            mSampler = new Sampler();
            mStatsHandler.post(mSampler);
        } else {
            setVisibility(View.GONE);
        }
    }

    private void stopSampler() {
        if (mSampler != null) {
            mSampler.mStopped = true;
            mStatsHandler.removeCallbacks(mSampler);
            mSampler = null;
        }
    }

    /** On mStatsHandler. */
    private void setVpnInterface(Network network, String iface) {
        String previous = iface != null
                ? mVpnInterfaces.put(network, iface) : mVpnInterfaces.remove(network);
        if (!Objects.equals(previous, iface)) {
            mVpnGeneration++;
        }
    }

    /**
     * Reads the counters every second on mStatsHandler, works out the speed over the time that
     * really passed and hands it to show() on the main thread. Each start is a new sampler with
     * its own first read, so nothing of the time in between (the screen was off) is counted.
     */
    private final class Sampler implements Runnable {
        volatile boolean mStopped;

        private long mLastRx;
        private long mLastTx;
        private long mLastTime;
        private int mLastVpnGeneration;

        @Override
        public void run() {
            if (mStopped) {
                return;
            }
            long rx = TrafficStats.getTotalRxBytes() - available(TrafficStats.getRxBytes("lo"));
            long tx = TrafficStats.getTotalTxBytes() - available(TrafficStats.getTxBytes("lo"));
            for (int i = 0; i < mVpnInterfaces.size(); i++) {
                rx -= available(TrafficStats.getRxBytes(mVpnInterfaces.valueAt(i)));
                tx -= available(TrafficStats.getTxBytes(mVpnInterfaces.valueAt(i)));
            }
            // After the reads: the time of the numbers just read.
            long now = SystemClock.elapsedRealtime();
            // A VPN that came or went changes what the numbers count: they start again.
            if (mLastTime > 0 && now > mLastTime && rx >= mLastRx && tx >= mLastTx
                    && mLastVpnGeneration == mVpnGeneration) {
                long ms = now - mLastTime;
                long rxPerSecond = (rx - mLastRx) * 1000 / ms;
                long txPerSecond = (tx - mLastTx) * 1000 / ms;
                mHandler.post(() -> {
                    if (!mStopped) {
                        show(rxPerSecond, txPerSecond, now);
                    }
                });
            }
            mLastRx = rx;
            mLastTx = tx;
            mLastTime = now;
            mLastVpnGeneration = mVpnGeneration;
            if (!mStopped) {
                mStatsHandler.postDelayed(this, INTERVAL_MS + STATS_CACHE_MARGIN_MS);
            }
        }
    }

    /** Bytes of one interface; 0 where its counters are not available (UNSUPPORTED is -1). */
    private static long available(long bytes) {
        return Math.max(bytes, 0);
    }

    /**
     * Shows the sum of both directions while a network is connected. With autohide, hidden once
     * both directions have been idle for IDLE_HIDE_MS, and shown again at the first busy second.
     */
    private void show(long rxPerSecond, long txPerSecond, long now) {
        if (mDefaultNetwork == null) {
            setVisibility(View.GONE);
            return;
        }
        boolean active = rxPerSecond >= IDLE_BYTES_PER_SECOND
                || txPerSecond >= IDLE_BYTES_PER_SECOND;
        if (active) {
            mLastActiveTime = now;
        }
        if (mAutoHide && !active
                && (getVisibility() != View.VISIBLE || now - mLastActiveTime >= IDLE_HIDE_MS)) {
            setVisibility(View.GONE);
            return;
        }
        // TextView redraws (and lays out again) on every setText, even with the same text.
        String text = format(rxPerSecond + txPerSecond);
        if (!text.equals(mShownText)) {
            mShownText = text;
            setText(text);
        }
        setVisibility(View.VISIBLE);
    }

    /** "1.2\nMB/s": one decimal below 10 and none above, in the chosen unit. */
    private String format(long bytesPerSecond) {
        double value = mBits ? bytesPerSecond * 8d : bytesPerSecond;
        int[] units = mBits
                ? new int[] {R.string.pe_network_traffic_kbits, R.string.pe_network_traffic_mbits,
                        R.string.pe_network_traffic_gbits}
                : new int[] {R.string.pe_network_traffic_kbytes,
                        R.string.pe_network_traffic_mbytes, R.string.pe_network_traffic_gbytes};
        int unit = 0;
        value /= 1024d;
        while (value >= 1000d && unit < units.length - 1) {
            value /= 1024d;
            unit++;
        }
        String number = value < 10 ? String.format("%.1f", value)
                : String.valueOf(Math.round(value));
        return number + "\n" + mContext.getString(units[unit]);
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        setTextColor(DarkIconDispatcher.getTint(areas, this, tint));
    }
}
