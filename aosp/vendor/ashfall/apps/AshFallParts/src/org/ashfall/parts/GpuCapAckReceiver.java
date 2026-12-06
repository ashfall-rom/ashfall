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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.ashfall.parts.hw.Perf;
import org.ashfall.parts.ipc.Props;

/**
 * Receives the GPU-cap acknowledgement from the {@code AshFallGpuCap} helper
 * (#120).  The helper runs in {@code priv_app}, which may call the vendor perf
 * HAL but is forbidden by SELinux from writing properties; this persistent
 * {@code system_app} is allowed to write {@code ashfall.perf.gpu_applied_mhz}.
 */
public final class GpuCapAckReceiver extends BroadcastReceiver {
    public static final String ACTION = "org.ashfall.parts.action.GPU_CAP_APPLIED";
    public static final String EXTRA_MHZ = "mhz";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        final int mhz = intent.getIntExtra(EXTRA_MHZ, -1);
        Props.setInt(Perf.GPU_APPLIED_MHZ, mhz);
    }
}
