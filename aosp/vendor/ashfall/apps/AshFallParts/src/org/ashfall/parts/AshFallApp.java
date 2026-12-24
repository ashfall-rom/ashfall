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

import android.app.Application;

import org.ashfall.parts.hw.PowerPresetStore;

/**
 * Persistent system-ext application entrypoint. Initializes {@link DockController}
 * so dock/undock automation and daemon dock properties run even before any
 * Settings page is opened, and loads the power preset store so the live tuning
 * is reconciled with the active preset at process start.
 */
public final class AshFallApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        // Loading the store re-applies the stored active preset when the
        // persist.ashfall.perf.* properties drifted across upgrades (#308).
        PowerPresetStore.get(this);
        DockController.init(this);
    }
}
