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

import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.util.Log;

import java.util.ArrayList;

import vendor.qti.hardware.perf.V2_3.IPerf;

/**
 * Applies the AshFall GPU cap through the stock vendor perf HAL (#120).
 *
 * <p>The KGSL devfreq min_freq/max_freq nodes stay labelled
 * {@code vendor_sysfs_kgsl}: the vendor perf HAL PERFD-SERVER reads them for
 * its own GPU boosts, and a system_ext relabel would deny that in an enforcing
 * build.  This helper runs in {@code priv_app}, which the stock vendor policy
 * lists as a {@code vendor_hal_perf} client, and calls
 * {@code vendor.qti.hardware.perf@2.3::IPerf::perfLockAcquire} with the GPU
 * max-frequency opcode.  The daemon publishes the resolved MHz in
 * {@code ashfall.perf.gpu_apply_mhz}; this class writes the acknowledgement to
 * {@code ashfall.perf.gpu_applied_mhz}.
 *
 * <p>The bridge is event-driven (property callback) with a long 15 s fallback
 * poll as its only timer.  A perf lock is tied to the client, so the process is
 * {@code android:persistent} and direct-boot aware.
 */
public final class GpuCapBridge {
    private static final String TAG = "AshFallGpuCap";
    private static final String PROP_APPLY = "ashfall.perf.gpu_apply_mhz";
    /** The Parts system_app writes the property; priv_app is neverallowed to. */
    private static final String ACK_ACTION = "org.ashfall.parts.action.GPU_CAP_APPLIED";
    private static final String ACK_EXTRA_MHZ = "mhz";

    /**
     * QTI perf-lock opcode GPU_MAX_FREQ: opcode group 0xA, minor 0x4 in
     * {@code vendor/qcom/opensource/power/performance.h}; the value is the cap
     * in MHz.  The HAL applies it to the KGSL devfreq cap.
     */
    private static final int GPU_MAX_FREQ = 0x42810000;
    /** 0 == INDEFINITE_DURATION in the perf-lock API. */
    private static final int INDEFINITE_MS = 0;
    /** Same range as the daemon contract (docs/phase6.md section 3). */
    private static final int GPU_MIN_MHZ = 305;
    private static final int GPU_MAX_MHZ = 1000;
    /** Recovery poll if the property callback is unavailable or was missed. */
    private static final long FALLBACK_MS = 15000;

    private static final Object sLock = new Object();
    private static Context sContext;
    private static IPerf sPerf;
    private static int sHandle;
    private static int sLastTarget = Integer.MIN_VALUE;
    private static int sLastApplied = Integer.MIN_VALUE;
    private static boolean sReleased = true;
    private static boolean sStarted;
    private static boolean sWake;

    private GpuCapBridge() {
    }

    public static synchronized void start(Context context) {
        if (sStarted) {
            return;
        }
        sStarted = true;
        sContext = context.getApplicationContext();
        SystemProperties.addChangeCallback(GpuCapBridge::wake);
        final Thread thread = new Thread(GpuCapBridge::run, "AshFallGpuCap");
        thread.setDaemon(true);
        thread.start();
    }

    /** Woken by a property change (the daemon's apply property) or timeout. */
    private static void wake() {
        synchronized (sLock) {
            sWake = true;
            sLock.notifyAll();
        }
    }

    private static void run() {
        while (true) {
            try {
                sync();
            } catch (Throwable t) {
                Log.w(TAG, "GPU cap sync failed", t);
            }
            synchronized (sLock) {
                final long deadline = SystemClock.elapsedRealtime() + FALLBACK_MS;
                while (!sWake) {
                    final long left = deadline - SystemClock.elapsedRealtime();
                    if (left <= 0) {
                        break;
                    }
                    try {
                        sLock.wait(left);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                sWake = false;
            }
        }
    }

    private static synchronized void sync() {
        final int target = SystemProperties.getInt(PROP_APPLY, -1);

        if (target == sLastTarget
                && (target < 0 ? sReleased : sLastApplied == target)) {
            return;
        }
        if (target < 0) {
            release();
            writeApplied(-1);
            sLastTarget = -1;
            return;
        }
        if (target < GPU_MIN_MHZ || target > GPU_MAX_MHZ) {
            Log.w(TAG, "GPU cap " + target + " MHz is out of range");
            release();
            writeApplied(-1);
            sLastTarget = target;
            return;
        }

        final IPerf perf = service();
        if (perf == null) {
            release();
            writeApplied(-1);
            sLastTarget = target;
            return;
        }

        release();
        try {
            final int handle = perf.perfLockAcquire(0, INDEFINITE_MS,
                    ints(GPU_MAX_FREQ, target),
                    ints(Process.myTid(), Process.myPid()));
            // The perf-lock release API rejects handle 0, so only a positive
            // handle is a lock we can later drop.
            if (handle > 0) {
                sHandle = handle;
                sReleased = false;
                writeApplied(target);
                Log.i(TAG, "GPU cap " + target + " MHz via vendor perf HAL"
                        + " (handle " + handle + ")");
            } else {
                writeApplied(-1);
                Log.w(TAG, "vendor perf HAL rejected the GPU cap " + target
                        + " MHz (rc " + handle + ")");
            }
        } catch (Throwable t) {
            sPerf = null;
            sHandle = 0;
            sReleased = true;
            writeApplied(-1);
            Log.w(TAG, "vendor perf HAL GPU cap call failed", t);
        }
        sLastTarget = target;
    }

    /** Release the previous lock, if the HAL accepted one. */
    private static void release() {
        if (!sReleased && sHandle != 0 && sPerf != null) {
            try {
                sPerf.perfLockRelease(sHandle,
                        ints(Process.myTid(), Process.myPid()));
            } catch (Throwable t) {
                sPerf = null;
            }
        }
        sHandle = 0;
        sReleased = true;
    }

    /** The generated HIDL Java API uses ArrayList&lt;Integer&gt;, not int[]. */
    private static ArrayList<Integer> ints(int... values) {
        final ArrayList<Integer> list = new ArrayList<>(values.length);
        for (int value : values) {
            list.add(value);
        }
        return list;
    }

    private static IPerf service() {
        if (sPerf != null) {
            return sPerf;
        }
        try {
            // Do not block the bridge thread waiting for the HAL: the run loop
            // retries on the next property wake / fallback, and the service
            // may be absent on the emulator.
            sPerf = IPerf.getService("default", false);
        } catch (Throwable t) {
            sPerf = null;
        }
        return sPerf;
    }

    private static void writeApplied(int mhz) {
        if (sLastApplied == mhz) {
            return;
        }
        sLastApplied = mhz;
        final Context context = sContext;
        if (context == null) {
            return;
        }
        // priv_app is neverallowed to write property_service; the signature-
        // protected receiver in the Parts system_app writes the property.
        final Intent intent = new Intent(ACK_ACTION);
        intent.setPackage("org.ashfall.parts");
        intent.putExtra(ACK_EXTRA_MHZ, mhz);
        context.sendBroadcast(intent);
    }
}
