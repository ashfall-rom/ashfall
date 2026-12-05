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

package org.ashfall.parts.hw;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

import java.lang.reflect.Method;

/**
 * Physical external (docked USB-C DP/HDMI) display detection.
 *
 * <p>On RP5, displayId 2 ({@code port=130}, {@code TYPE_INTERNAL},
 * {@code lt9611_720p_video}) is an always-present internal panel node that enters
 * {@code STATE_ON} whenever the device wakes even with no dock plugged in.
 * Real external monitors attached via USB-C DisplayPort report
 * {@code Display.TYPE_EXTERNAL}, so requiring {@code TYPE_EXTERNAL} avoids
 * false positives while undocked.
 *
 * <p>{@link #isDocked(Context)} deliberately ignores {@code Display#getState()}
 * so that locking or turning off displays while docked still counts as docked
 * (allowing gamepad pointer mode and dock presets to persist until physically
 * unplugged). {@link #hasAwakeExternal(Context)} checks for an actively lit
 * external display ({@code STATE_ON}).
 */
public final class Displays {

    private Displays() {
    }

    /** {@code Display.getType()}, or null when the platform does not expose it. */
    private static final Method GET_TYPE = lookup();

    private static final int TYPE_UNKNOWN = 0;
    private static final int TYPE_EXTERNAL = constant("TYPE_EXTERNAL", 2);

    /**
     * True when a physical external display is attached (even if asleep/locked).
     * Used by the gamepad pointer toggle/service and dock state tracking so
     * locking the screen does not drop dock state or disable pointer mode.
     */
    public static boolean hasExternal(Context context) {
        return isDocked(context);
    }

    /** True when a physical external display ({@code TYPE_EXTERNAL}) is attached. */
    public static boolean isDocked(Context context) {
        return findExternal(context, false);
    }

    /** True when a physical external display is attached and currently {@code STATE_ON}. */
    public static boolean hasAwakeExternal(Context context) {
        return findExternal(context, true);
    }

    /** True when {@code display} represents a physical external monitor. */
    public static boolean isExternal(Display display) {
        return isExternalDisplay(display, false);
    }

    private static boolean findExternal(Context context, boolean requireAwake) {
        final DisplayManager manager = displayManager(context);
        if (manager == null) {
            return false;
        }
        for (Display display : manager.getDisplays()) {
            if (isExternalDisplay(display, requireAwake)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExternalDisplay(Display display, boolean requireAwake) {
        if (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY) {
            return false;
        }
        if ((display.getFlags() & Display.FLAG_PRIVATE) != 0) {
            return false;
        }
        if (requireAwake && display.getState() != Display.STATE_ON) {
            return false;
        }
        final int type = type(display);
        if (type != TYPE_UNKNOWN) {
            return type == TYPE_EXTERNAL;
        }
        return (display.getFlags() & Display.FLAG_PRESENTATION) != 0;
    }

    private static int type(Display display) {
        if (GET_TYPE == null) {
            return TYPE_UNKNOWN;
        }
        try {
            final Object value = GET_TYPE.invoke(display);
            return value instanceof Integer ? (Integer) value : TYPE_UNKNOWN;
        } catch (Throwable t) {
            return TYPE_UNKNOWN;
        }
    }

    private static Method lookup() {
        try {
            return Display.class.getMethod("getType");
        } catch (Throwable t) {
            return null;
        }
    }

    private static int constant(String name, int fallback) {
        try {
            return Display.class.getField(name).getInt(null);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static DisplayManager displayManager(Context context) {
        if (context == null) {
            return null;
        }
        try {
            return (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
