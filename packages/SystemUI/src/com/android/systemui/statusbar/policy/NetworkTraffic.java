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
import android.graphics.drawable.Drawable;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.android.settingslib.applications.InterestingConfigChanges;
import com.android.systemui.FontSizeUtils;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;

import java.util.ArrayList;

/**
 * PixelExperience: network speed in the status bar. Two lines, the speed over its unit,
 * with arrows for the active directions; read every second while the screen is on and
 * redrawn only when what it shows changes, at a low frame rate category.
 * Settings.Secure:
 * - pe_network_traffic_enabled: show it (default off);
 * - pe_network_traffic_arrows: show the direction arrows (default on);
 * - pe_network_traffic_autohide: hide it while the network is idle (default on);
 * - pe_network_traffic_unit: 0 bytes per second, 1 bits per second.
 * It has no colors of its own: like the clock, PhoneStatusBarViewController registers it with
 * the DarkIconDispatcher of its display, so it is light over dark content and dark over light.
 */
public class NetworkTraffic extends TextView implements DarkReceiver {
    public static final String ENABLED = "pe_network_traffic_enabled";
    public static final String ARROWS = "pe_network_traffic_arrows";
    public static final String AUTOHIDE = "pe_network_traffic_autohide";
    public static final String UNIT = "pe_network_traffic_unit";

    private static final long INTERVAL_MS = 1000;
    // Below this the network counts as idle (bytes per second).
    private static final long IDLE_BYTES_PER_SECOND = 1024;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mEnabled;
    private boolean mArrows = true;
    private boolean mAutoHide = true;
    private boolean mBits;
    private boolean mScreenOn = true;
    private boolean mAttached;
    private int mTint = 0xFFFFFFFF;

    private long mLastRx;
    private long mLastTx;
    private long mLastTime;

    // What the view shows now: show() redraws only what changed, so a steady speed (such as
    // 0.0 kB/s with autohide off) costs no frame at all.
    private String mShownText;
    private int mShownArrow = -1;

    // Like the clock, the view loads its sizes again when the density (a forced screen
    // resolution, Display size) or the font scale changes; otherwise it keeps the pixel sizes
    // of the density it was created with, larger or smaller than the icons next to it.
    private final InterestingConfigChanges mInterestingConfigChanges =
            new InterestingConfigChanges(
                    ActivityInfo.CONFIG_FONT_SCALE | ActivityInfo.CONFIG_DENSITY);

    private final Runnable mUpdate = this::update;

    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            readSettings();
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
        // frames where only this view changes, so a running indicator never holds the display
        // at its peak rate.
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

    /** Text size, arrow padding, end margin and arrow: in pixels of the current density. */
    private void reloadDimens() {
        FontSizeUtils.updateFontSize(this, R.dimen.pe_network_traffic_text_size);
        setCompoundDrawablePadding(
                getResources().getDimensionPixelSize(R.dimen.pe_network_traffic_arrow_padding));
        if (getLayoutParams() instanceof ViewGroup.MarginLayoutParams params) {
            int margin = getResources().getDimensionPixelSize(R.dimen.pe_network_traffic_margin);
            if (params.getMarginEnd() != margin) {
                params.setMarginEnd(margin);
                setLayoutParams(params);
            }
        }
        // A drawable keeps the intrinsic size of the density it was loaded for.
        if (mShownArrow > 0) {
            setArrow(mShownArrow);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAttached) {
            return;
        }
        mAttached = true;
        for (String key : new String[] {ENABLED, ARROWS, AUTOHIDE, UNIT}) {
            mContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(key), false, mObserver, UserHandle.USER_ALL);
        }
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_SWITCHED);
        // Protected system broadcasts only.
        mContext.registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
        readSettings();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (!mAttached) {
            return;
        }
        mAttached = false;
        mHandler.removeCallbacks(mUpdate);
        mContext.getContentResolver().unregisterContentObserver(mObserver);
        mContext.unregisterReceiver(mReceiver);
    }

    private void readSettings() {
        mEnabled = secure(ENABLED, 0) == 1;
        mArrows = secure(ARROWS, 1) == 1;
        mAutoHide = secure(AUTOHIDE, 1) == 1;
        mBits = secure(UNIT, 0) == 1;
        mLastTime = 0;
        schedule();
    }

    private int secure(String key, int def) {
        return Settings.Secure.getIntForUser(mContext.getContentResolver(), key, def,
                UserHandle.USER_CURRENT);
    }

    private void schedule() {
        mHandler.removeCallbacks(mUpdate);
        if (mEnabled && mScreenOn && mAttached) {
            mLastTime = 0;
            mHandler.post(mUpdate);
        } else {
            setVisibility(View.GONE);
        }
    }

    private void update() {
        long now = SystemClock.elapsedRealtime();
        long rx = TrafficStats.getTotalRxBytes();
        long tx = TrafficStats.getTotalTxBytes();
        if (mLastTime > 0 && now > mLastTime && rx >= mLastRx && tx >= mLastTx) {
            long ms = now - mLastTime;
            show((rx - mLastRx) * 1000 / ms, (tx - mLastTx) * 1000 / ms);
        }
        mLastRx = rx;
        mLastTx = tx;
        mLastTime = now;
        mHandler.postDelayed(mUpdate, INTERVAL_MS);
    }

    /** Shows the sum of both directions; the arrows tell which ones are active. */
    private void show(long rxPerSecond, long txPerSecond) {
        boolean rxActive = rxPerSecond >= IDLE_BYTES_PER_SECOND;
        boolean txActive = txPerSecond >= IDLE_BYTES_PER_SECOND;
        if (mAutoHide && !rxActive && !txActive) {
            setVisibility(View.GONE);
            return;
        }
        // TextView redraws (and lays out again) on every setText and setCompoundDrawables, even
        // with the same content.
        String text = format(rxPerSecond + txPerSecond);
        if (!text.equals(mShownText)) {
            mShownText = text;
            setText(text);
        }
        int arrow = !mArrows ? 0
                : rxActive && txActive ? R.drawable.pe_network_traffic_updown
                : txActive ? R.drawable.pe_network_traffic_up
                : rxActive ? R.drawable.pe_network_traffic_down
                : 0;
        if (arrow != mShownArrow) {
            setArrow(arrow);
        }
        setVisibility(View.VISIBLE);
    }

    /** Shows {@code arrow} (a drawable, 0 for none) after the speed, tinted like the text. */
    private void setArrow(int arrow) {
        mShownArrow = arrow;
        Drawable drawable = arrow != 0 ? mContext.getDrawable(arrow) : null;
        if (drawable != null) {
            drawable.setTint(mTint);
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, drawable, null);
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
        mTint = DarkIconDispatcher.getTint(areas, this, tint);
        setTextColor(mTint);
        for (Drawable d : getCompoundDrawablesRelative()) {
            if (d != null) {
                d.setTint(mTint);
            }
        }
    }
}
