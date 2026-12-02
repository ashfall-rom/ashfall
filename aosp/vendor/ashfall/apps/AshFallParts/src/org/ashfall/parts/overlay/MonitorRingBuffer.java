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

import java.util.Arrays;

/**
 * Thread-safe circular ring buffer storing 500 ms hardware telemetry samples
 * continuously while {@link org.ashfall.parts.OverlayService} is active.
 */
public final class MonitorRingBuffer {

    /** 180 samples at 500 ms = 90 seconds of rolling telemetry history. */
    public static final int CAPACITY = 180;

    private final float[] mCpuPct = new float[CAPACITY];
    private final float[] mGpuPct = new float[CAPACITY];
    private final float[] mTempC = new float[CAPACITY];
    private final float[] mFanPct = new float[CAPACITY];
    private final float[] mFanRpm = new float[CAPACITY];
    private final float[] mSilverMhz = new float[CAPACITY];
    private final float[] mGoldMhz = new float[CAPACITY];
    private final float[] mPrimeMhz = new float[CAPACITY];
    private final float[] mGpuMhz = new float[CAPACITY];

    private int mStart;
    private int mCount;

    public MonitorRingBuffer() {
        clear();
    }

    public synchronized void clear() {
        Arrays.fill(mCpuPct, Float.NaN);
        Arrays.fill(mGpuPct, Float.NaN);
        Arrays.fill(mTempC, Float.NaN);
        Arrays.fill(mFanPct, Float.NaN);
        Arrays.fill(mFanRpm, Float.NaN);
        Arrays.fill(mSilverMhz, Float.NaN);
        Arrays.fill(mGoldMhz, Float.NaN);
        Arrays.fill(mPrimeMhz, Float.NaN);
        Arrays.fill(mGpuMhz, Float.NaN);
        mStart = 0;
        mCount = 0;
    }

    public synchronized void append(
            int cpuPct, int gpuPct, int tempTenthsC,
            int fanPct, int fanRpm,
            int silverMhz, int goldMhz, int primeMhz, int gpuMhz) {
        final int idx;
        if (mCount < CAPACITY) {
            idx = (mStart + mCount) % CAPACITY;
            mCount++;
        } else {
            idx = mStart;
            mStart = (mStart + 1) % CAPACITY;
        }
        mCpuPct[idx] = cpuPct >= 0 ? cpuPct : Float.NaN;
        mGpuPct[idx] = gpuPct >= 0 ? gpuPct : Float.NaN;
        mTempC[idx] = tempTenthsC >= 0 ? (tempTenthsC / 10f) : Float.NaN;
        mFanPct[idx] = fanPct >= 0 ? fanPct : Float.NaN;
        mFanRpm[idx] = fanRpm >= 0 ? fanRpm : Float.NaN;
        mSilverMhz[idx] = silverMhz > 0 ? silverMhz : Float.NaN;
        mGoldMhz[idx] = goldMhz > 0 ? goldMhz : Float.NaN;
        mPrimeMhz[idx] = primeMhz > 0 ? primeMhz : Float.NaN;
        mGpuMhz[idx] = gpuMhz > 0 ? gpuMhz : Float.NaN;
    }

    public synchronized int size() {
        return mCount;
    }

    public synchronized float cpuPct(int i) {
        return mCpuPct[(mStart + i) % CAPACITY];
    }

    public synchronized float gpuPct(int i) {
        return mGpuPct[(mStart + i) % CAPACITY];
    }

    public synchronized float tempC(int i) {
        return mTempC[(mStart + i) % CAPACITY];
    }

    public synchronized float fanPct(int i) {
        return mFanPct[(mStart + i) % CAPACITY];
    }

    public synchronized float fanRpm(int i) {
        return mFanRpm[(mStart + i) % CAPACITY];
    }

    public synchronized float silverMhz(int i) {
        return mSilverMhz[(mStart + i) % CAPACITY];
    }

    public synchronized float goldMhz(int i) {
        return mGoldMhz[(mStart + i) % CAPACITY];
    }

    public synchronized float primeMhz(int i) {
        return mPrimeMhz[(mStart + i) % CAPACITY];
    }

    public synchronized float gpuMhz(int i) {
        return mGpuMhz[(mStart + i) % CAPACITY];
    }
}
