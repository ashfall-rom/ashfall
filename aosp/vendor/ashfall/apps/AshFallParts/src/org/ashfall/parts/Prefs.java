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

package org.ashfall.parts;

import android.content.Context;
import android.content.SharedPreferences;

import org.ashfall.parts.hw.Led;

/**
 * Small UI state that is not part of the daemon interface: the last preset, the
 * last lighting mode (for the on/off switch) and the last colour target.
 *
 * <p>Kept in device-protected storage so the fan page and the tiles work before
 * the first unlock.
 */
public final class Prefs {

    private static final String FILE = "ui";
    private static final String KEY_LAST_PRESET = "fan_last_preset";
    private static final String KEY_LED_LAST_MODE = "led_last_mode";
    private static final String KEY_LED_TARGET = "led_target";
    private static final String KEY_ADVANCED = "advanced_unlocked";
    private static final String KEY_DOCK_FAN_PRESET = "dock_fan_preset";
    private static final String KEY_UNDOCK_FAN_PRESET = "undock_fan_preset";
    private static final String KEY_DOCK_POWER_PRESET = "dock_power_preset";
    private static final String KEY_UNDOCK_POWER_PRESET = "undock_power_preset";
    private static final String KEY_DOCK_WAS_DOCKED = "dock_was_docked";
    private static final String KEY_DOCK_LAST_FAN_PRESET = "dock_last_fan_preset";
    private static final String KEY_DOCK_LAST_POWER_PRESET = "dock_last_power_preset";

    private Prefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().createDeviceProtectedStorageContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String lastPreset(Context context, String def) {
        return prefs(context).getString(KEY_LAST_PRESET, def);
    }

    public static void setLastPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_LAST_PRESET, id).apply();
    }

    public static String lastLedMode(Context context) {
        return prefs(context).getString(KEY_LED_LAST_MODE, Led.MODE_STATIC);
    }

    public static void setLastLedMode(Context context, String mode) {
        prefs(context).edit().putString(KEY_LED_LAST_MODE, mode).apply();
    }

    public static int ledTarget(Context context) {
        if (Led.sync()) {
            return Led.TARGET_BOTH;
        }
        return prefs(context).getInt(KEY_LED_TARGET, Led.TARGET_LEFT);
    }

    public static void setLedTarget(Context context, int target) {
        prefs(context).edit().putInt(KEY_LED_TARGET, target).apply();
        if (target == Led.TARGET_BOTH) {
            Led.setSync(true);
        } else {
            Led.setSync(false);
        }
    }

    /** The hidden advanced section stays unlocked once it has been revealed. */
    public static boolean advancedUnlocked(Context context) {
        return prefs(context).getBoolean(KEY_ADVANCED, false);
    }

    public static void setAdvancedUnlocked(Context context, boolean unlocked) {
        prefs(context).edit().putBoolean(KEY_ADVANCED, unlocked).apply();
    }

    public static String dockFanPreset(Context context) {
        return prefs(context).getString(KEY_DOCK_FAN_PRESET, "");
    }

    public static void setDockFanPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_DOCK_FAN_PRESET, id != null ? id : "").apply();
    }

    public static String undockFanPreset(Context context) {
        return prefs(context).getString(KEY_UNDOCK_FAN_PRESET, "");
    }

    public static void setUndockFanPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_UNDOCK_FAN_PRESET, id != null ? id : "").apply();
    }

    public static String dockPowerPreset(Context context) {
        return prefs(context).getString(KEY_DOCK_POWER_PRESET, "");
    }

    public static void setDockPowerPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_DOCK_POWER_PRESET, id != null ? id : "").apply();
    }

    public static String undockPowerPreset(Context context) {
        return prefs(context).getString(KEY_UNDOCK_POWER_PRESET, "");
    }

    public static void setUndockPowerPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_UNDOCK_POWER_PRESET, id != null ? id : "").apply();
    }

    public static boolean dockWasDocked(Context context) {
        return prefs(context).getBoolean(KEY_DOCK_WAS_DOCKED, false);
    }

    public static void setDockWasDocked(Context context, boolean docked) {
        prefs(context).edit().putBoolean(KEY_DOCK_WAS_DOCKED, docked).apply();
    }

    public static String dockLastFanPreset(Context context) {
        return prefs(context).getString(KEY_DOCK_LAST_FAN_PRESET, "");
    }

    public static void setDockLastFanPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_DOCK_LAST_FAN_PRESET, id != null ? id : "").apply();
    }

    public static String dockLastPowerPreset(Context context) {
        return prefs(context).getString(KEY_DOCK_LAST_POWER_PRESET, "");
    }

    public static void setDockLastPowerPreset(Context context, String id) {
        prefs(context).edit().putString(KEY_DOCK_LAST_POWER_PRESET, id != null ? id : "").apply();
    }
}
