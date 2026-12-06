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

package org.ashfall.gpucap;

import android.app.Application;
import android.util.Log;

/**
 * Persistent system_ext/priv-app entrypoint for the GPU cap bridge (#120).
 * The process is {@code android:persistent} and direct-boot aware, so the
 * vendor perf lock is re-acquired at boot and after a restart.
 */
public final class GpuCapApp extends Application {
    private static final String TAG = "AshFallGpuCap";

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "starting GPU cap bridge");
        GpuCapBridge.start(this);
    }
}
