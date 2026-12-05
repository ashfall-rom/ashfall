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
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.ashfall.parts.hw.Displays;
import org.ashfall.parts.hw.Dock;
import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Pad;
import org.ashfall.parts.hw.Power;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;

/**
 * Watches physical external display attachment in the persistent app process
 * and applies docking automation:
 * <ul>
 *   <li>Publishes {@code ashfall.ui.docked} and {@code ashfall.ui.dock_active}
 *       for {@code ashfall-hwd} (fan retention and docked ring-LED suppression);</li>
 *   <li>Switches fan and power presets on dock and restores/switches them on undock;</li>
 *   <li>Auto-enables gamepad pointer mode on dock when configured, keeping it
 *       active across screen lock until unplugged or toggled off in QS.</li>
 * </ul>
 */
public final class DockController implements DisplayManager.DisplayListener {

    private static final String TAG = "AshFallDock";

    private static DockController sInstance;

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private DisplayManager mDisplayManager;
    private boolean mRegistered;

    private DockController(Context context) {
        mContext = context.getApplicationContext();
    }

    public static synchronized void init(Context context) {
        if (sInstance == null) {
            sInstance = new DockController(context);
            sInstance.start();
        }
    }

    public static synchronized void onSettingsChanged(Context context) {
        init(context);
        sInstance.mHandler.post(() -> sInstance.onSettingsUpdated());
    }

    private void start() {
        mDisplayManager = (DisplayManager) mContext.getSystemService(Context.DISPLAY_SERVICE);
        if (mDisplayManager != null && !mRegistered) {
            mDisplayManager.registerDisplayListener(this, mHandler);
            mRegistered = true;
        }
        reconcile();
    }

    @Override
    public void onDisplayAdded(int displayId) {
        reconcile();
    }

    @Override
    public void onDisplayRemoved(int displayId) {
        reconcile();
    }

    @Override
    public void onDisplayChanged(int displayId) {
        reconcile();
    }

    private void onSettingsUpdated() {
        reconcile();
        if (Dock.autoPointer() && Displays.isDocked(mContext) && !Pad.pointer()) {
            Pad.setPointer(true);
            PointerService.start(mContext);
        }
        LedSyncService.sync(mContext);
    }

    private void reconcile() {
        final boolean docked = Displays.isDocked(mContext);
        final boolean dockActive = Displays.hasAwakeExternal(mContext);
        Dock.setUiDocked(docked);
        Dock.setUiDockActive(dockActive);

        final boolean wasDocked = Prefs.dockWasDocked(mContext);
        if (docked == wasDocked) {
            // Keep PointerService alive on boot if user docked earlier with pointer enabled.
            if (docked && Pad.pointer()) {
                PointerService.start(mContext);
            }
            return;
        }

        Prefs.setDockWasDocked(mContext, docked);
        if (docked) {
            handleDocked();
        } else {
            handleUndocked();
        }
        LedSyncService.sync(mContext);
    }

    private void handleDocked() {
        Log.i(TAG, "docked: applying dock automation");
        final PresetStore fanStore = PresetStore.get(mContext);
        final Preset currentFan = Fan.activePreset(fanStore);
        Prefs.setDockLastFanPreset(mContext, currentFan != null ? currentFan.id : "");

        final String targetFanId = Prefs.dockFanPreset(mContext);
        if (!Dock.PRESET_UNCHANGED.equals(targetFanId)) {
            final Preset targetFan = fanStore.byId(targetFanId);
            if (targetFan != null) {
                Fan.apply(targetFan);
            }
        }

        final PowerPresetStore powerStore = PowerPresetStore.get(mContext);
        final PowerPreset currentPower = Power.activePreset(powerStore);
        Prefs.setDockLastPowerPreset(mContext, currentPower != null ? currentPower.id : "");

        final String targetPowerId = Prefs.dockPowerPreset(mContext);
        if (!Dock.PRESET_UNCHANGED.equals(targetPowerId)) {
            final PowerPreset targetPower = powerStore.byId(targetPowerId);
            if (targetPower != null) {
                Power.apply(targetPower);
            }
        }

        if (Dock.autoPointer() && !Pad.pointer()) {
            Pad.setPointer(true);
            PointerService.start(mContext);
        }
    }

    private void handleUndocked() {
        Log.i(TAG, "undocked: restoring handheld presets");
        final String targetFanId = resolvePresetId(
                Prefs.undockFanPreset(mContext), Prefs.dockLastFanPreset(mContext));
        if (!Dock.PRESET_UNCHANGED.equals(targetFanId)) {
            final Preset targetFan = PresetStore.get(mContext).byId(targetFanId);
            if (targetFan != null) {
                Fan.apply(targetFan);
            }
        }

        final String targetPowerId = resolvePresetId(
                Prefs.undockPowerPreset(mContext), Prefs.dockLastPowerPreset(mContext));
        if (!Dock.PRESET_UNCHANGED.equals(targetPowerId)) {
            final PowerPreset targetPower =
                    PowerPresetStore.get(mContext).byId(targetPowerId);
            if (targetPower != null) {
                Power.apply(targetPower);
            }
        }

        if (Pad.pointer()) {
            Pad.setPointer(false);
            PointerService.stop(mContext);
        }
    }

    private static String resolvePresetId(String configured, String lastUsed) {
        if (Dock.PRESET_LAST_USED.equals(configured)) {
            return lastUsed != null ? lastUsed : Dock.PRESET_UNCHANGED;
        }
        return configured != null ? configured : Dock.PRESET_UNCHANGED;
    }
}
