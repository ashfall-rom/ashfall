/*
 * Copyright (C) 2026 The AshFall Project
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

package org.ashfall.parts.overlay;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.ashfall.parts.ipc.Props;

/**
 * Persistent configuration and liveness heartbeat for the Side Overlay and
 * Screen Button Mapper (#5).
 *
 * <p>Daemon-visible settings live in {@code persist.ashfall.overlay.*};
 * UI-only preferences (telemetry filter defaults) live in device-protected
 * SharedPreferences so they survive direct boot.
 */
public final class OverlayConfig {

    private static final String TAG = "AshFallParts";

    public static final String PROP_ENABLED = "persist.ashfall.overlay.enabled";
    public static final String PROP_EDGE = "persist.ashfall.overlay.edge";
    public static final String PROP_HANDLE_Y = "persist.ashfall.overlay.handle_y";
    public static final String PROP_HANDLE_SIZE = "persist.ashfall.overlay.handle_size";
    public static final String PROP_HANDLE_OPACITY = "persist.ashfall.overlay.handle_opacity";
    public static final String PROP_BTN_OPACITY = "persist.ashfall.overlay.btn_opacity";

    /** Heartbeat property polled by {@code ashfall-hwd} to keep 500 ms status ticks. */
    public static final String PROP_UI_LIVE = "ashfall.ui.overlay_live";

    public static final String EDGE_LEFT = "left";
    public static final String EDGE_RIGHT = "right";

    public static final int DEFAULT_HANDLE_Y_PCT = 50;
    public static final int MIN_HANDLE_Y_PCT = 10;
    public static final int MAX_HANDLE_Y_PCT = 90;

    public static final int DEFAULT_HANDLE_SIZE_DP = 56;
    public static final int MIN_HANDLE_SIZE_DP = 36;
    public static final int MAX_HANDLE_SIZE_DP = 96;

    public static final int DEFAULT_HANDLE_OPACITY_PCT = 75;
    public static final int MIN_HANDLE_OPACITY_PCT = 20;
    public static final int MAX_HANDLE_OPACITY_PCT = 100;

    /** Default 0%: virtual buttons are hidden outside the editor. */
    public static final int DEFAULT_BTN_OPACITY_PCT = 0;

    private static final String PREFS_FILE = "overlay_ui";
    private static final String KEY_SHOW_USAGE = "graph_show_usage";
    private static final String KEY_SHOW_TEMP = "graph_show_temp";
    private static final String KEY_SHOW_FAN = "graph_show_fan";
    private static final String KEY_SHOW_CLOCKS = "graph_show_clocks";

    private OverlayConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled() {
        return Props.getBoolean(PROP_ENABLED, false);
    }

    public static void setEnabled(boolean enabled) {
        Props.setInt(PROP_ENABLED, enabled ? 1 : 0);
    }

    public static String edge() {
        final String v = Props.get(PROP_EDGE, EDGE_RIGHT);
        return EDGE_LEFT.equals(v) ? EDGE_LEFT : EDGE_RIGHT;
    }

    public static boolean isLeftEdge() {
        return EDGE_LEFT.equals(edge());
    }

    public static void setEdge(String edge) {
        Props.set(PROP_EDGE, EDGE_LEFT.equals(edge) ? EDGE_LEFT : EDGE_RIGHT);
    }

    public static int handleYPct() {
        return clamp(Props.getInt(PROP_HANDLE_Y, DEFAULT_HANDLE_Y_PCT),
                MIN_HANDLE_Y_PCT, MAX_HANDLE_Y_PCT);
    }

    public static void setHandleYPct(int pct) {
        Props.setInt(PROP_HANDLE_Y, clamp(pct, MIN_HANDLE_Y_PCT, MAX_HANDLE_Y_PCT));
    }

    public static int handleSizeDp() {
        return clamp(Props.getInt(PROP_HANDLE_SIZE, DEFAULT_HANDLE_SIZE_DP),
                MIN_HANDLE_SIZE_DP, MAX_HANDLE_SIZE_DP);
    }

    public static void setHandleSizeDp(int dp) {
        Props.setInt(PROP_HANDLE_SIZE, clamp(dp, MIN_HANDLE_SIZE_DP, MAX_HANDLE_SIZE_DP));
    }

    public static int handleOpacityPct() {
        return clamp(Props.getInt(PROP_HANDLE_OPACITY, DEFAULT_HANDLE_OPACITY_PCT),
                MIN_HANDLE_OPACITY_PCT, MAX_HANDLE_OPACITY_PCT);
    }

    public static void setHandleOpacityPct(int pct) {
        Props.setInt(PROP_HANDLE_OPACITY,
                clamp(pct, MIN_HANDLE_OPACITY_PCT, MAX_HANDLE_OPACITY_PCT));
    }

    public static int buttonOpacityPct() {
        return clamp(Props.getInt(PROP_BTN_OPACITY, DEFAULT_BTN_OPACITY_PCT), 0, 100);
    }

    public static void setButtonOpacityPct(int pct) {
        Props.setInt(PROP_BTN_OPACITY, clamp(pct, 0, 100));
    }

    /** Refreshes {@code ashfall.ui.overlay_live} with a fresh monotonic token, or clears with "0". */
    public static void setLive(boolean live) {
        Props.set(PROP_UI_LIVE, live ? Long.toString(SystemClock.elapsedRealtime()) : "0");
    }

    public static boolean showUsage(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_USAGE, true);
    }

    public static void setShowUsage(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_USAGE, show).apply();
    }

    public static boolean showTemp(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_TEMP, true);
    }

    public static void setShowTemp(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_TEMP, show).apply();
    }

    public static boolean showFan(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_FAN, true);
    }

    public static void setShowFan(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_FAN, show).apply();
    }

    public static boolean showClocks(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_CLOCKS, false);
    }

    public static void setShowClocks(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_CLOCKS, show).apply();
    }

    /**
     * Grants {@code OP_SYSTEM_ALERT_WINDOW} for this platform-signed system app if
     * possible, returning whether overlays are currently allowed.
     */
    public static boolean ensureOverlayPermission(Context context) {
        if (Settings.canDrawOverlays(context)) {
            return true;
        }
        try {
            final AppOpsManager appOps =
                    (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps != null) {
                appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                        Process.myUid(), context.getPackageName(),
                        AppOpsManager.MODE_ALLOWED);
            }
        } catch (Throwable t) {
            Log.w(TAG, "overlay: AppOpsManager.setMode failed", t);
        }
        return Settings.canDrawOverlays(context);
    }

    public static void openOverlayPermissionSettings(Context context) {
        try {
            final Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + context.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable t) {
            Log.w(TAG, "overlay: cannot open overlay permission settings", t);
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
