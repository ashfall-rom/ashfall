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

import org.ashfall.parts.ipc.Props;

/**
 * Docking behavior properties read by the framework, hardware daemon, and UI.
 */
public final class Dock {

    public static final String DISPLAY_MODE = "persist.ashfall.dock.display_mode";
    public static final String AUDIO_OUTPUT = "persist.ashfall.dock.audio_output";
    public static final String AUTO_POINTER = "persist.ashfall.dock.auto_pointer";
    public static final String INTERNAL_GAMEPAD = "persist.ashfall.dock.internal_gamepad";
    public static final String LED_OFF = "persist.ashfall.dock.led_off";

    public static final String UI_DOCKED = "ashfall.ui.docked";
    public static final String UI_DOCK_ACTIVE = "ashfall.ui.dock_active";

    public static final String MODE_DEFAULT = "default";
    public static final String MODE_KEEP_EXTERNAL_ON = "keep_external_on";
    public static final String MODE_EXTERNAL_ONLY = "external_only";

    public static final String AUDIO_AUTO = "auto";
    public static final String AUDIO_EXTERNAL = "external";
    public static final String AUDIO_DEVICE = "device";

    /** Sentinel value in Prefs meaning "do not change preset on dock/undock". */
    public static final String PRESET_UNCHANGED = "";
    /** Sentinel value in Prefs meaning "restore preset that was active before docking". */
    public static final String PRESET_LAST_USED = "__last__";

    private Dock() {
    }

    public static String displayMode() {
        final String mode = Props.get(DISPLAY_MODE, MODE_DEFAULT);
        if (MODE_KEEP_EXTERNAL_ON.equals(mode) || MODE_EXTERNAL_ONLY.equals(mode)) {
            return mode;
        }
        return MODE_DEFAULT;
    }

    public static void setDisplayMode(String mode) {
        if (MODE_KEEP_EXTERNAL_ON.equals(mode) || MODE_EXTERNAL_ONLY.equals(mode)) {
            Props.set(DISPLAY_MODE, mode);
        } else {
            Props.set(DISPLAY_MODE, MODE_DEFAULT);
        }
        Props.pokeSystemProperties();
    }

    public static String audioOutput() {
        final String mode = Props.get(AUDIO_OUTPUT, AUDIO_AUTO);
        if (AUDIO_EXTERNAL.equals(mode) || AUDIO_DEVICE.equals(mode)) {
            return mode;
        }
        return AUDIO_AUTO;
    }

    public static void setAudioOutput(String mode) {
        if (AUDIO_EXTERNAL.equals(mode) || AUDIO_DEVICE.equals(mode)) {
            Props.set(AUDIO_OUTPUT, mode);
        } else {
            Props.set(AUDIO_OUTPUT, AUDIO_AUTO);
        }
    }

    public static boolean autoPointer() {
        return Props.getBoolean(AUTO_POINTER, false);
    }

    public static void setAutoPointer(boolean enabled) {
        Props.set(AUTO_POINTER, enabled ? "1" : "0");
    }

    public static boolean internalGamepad() {
        return Props.getBoolean(INTERNAL_GAMEPAD, false);
    }

    public static void setInternalGamepad(boolean enabled) {
        Props.set(INTERNAL_GAMEPAD, enabled ? "1" : "0");
    }

    public static boolean ledOff() {
        return Props.getBoolean(LED_OFF, false);
    }

    public static void setLedOff(boolean off) {
        Props.set(LED_OFF, off ? "1" : "0");
    }

    public static void setUiDocked(boolean docked) {
        Props.set(UI_DOCKED, docked ? "1" : "0");
    }

    public static void setUiDockActive(boolean active) {
        Props.set(UI_DOCK_ACTIVE, active ? "1" : "0");
    }
}
