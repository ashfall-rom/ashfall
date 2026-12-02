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

import android.app.ActivityManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.List;

/**
 * Detects the active foreground application package and resolves its label/icon.
 *
 * <p>Uses {@link ActivityManager#getRunningTasks(int)} (backed by
 * {@code REAL_GET_TASKS} on this platform-signed system app) with a
 * {@link UsageStatsManager} fallback.
 */
public final class ForegroundAppWatcher {

    private final Context mContext;
    private final ActivityManager mAm;
    private final UsageStatsManager mUsage;
    private final PackageManager mPm;

    private String mLastPackage = "";

    public ForegroundAppWatcher(Context context) {
        mContext = context.getApplicationContext();
        mAm = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
        mUsage = (UsageStatsManager) mContext.getSystemService(Context.USAGE_STATS_SERVICE);
        mPm = mContext.getPackageManager();
    }

    /** Returns the current top non-SystemUI app package, or the last known one. */
    public String currentPackage() {
        String pkg = topViaTasks();
        if (pkg == null || pkg.isEmpty()) {
            pkg = topViaUsage();
        }
        if (pkg != null && !pkg.isEmpty() && !"com.android.systemui".equals(pkg)) {
            mLastPackage = pkg;
        }
        return mLastPackage;
    }

    public String labelFor(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return "";
        }
        try {
            final ApplicationInfo info = mPm.getApplicationInfo(packageName, 0);
            final CharSequence label = mPm.getApplicationLabel(info);
            if (label != null && label.length() > 0) {
                return label.toString();
            }
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return packageName;
    }

    public Drawable iconFor(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return null;
        }
        try {
            return mPm.getApplicationIcon(packageName);
        } catch (PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }

    private String topViaTasks() {
        if (mAm == null) {
            return null;
        }
        try {
            final List<ActivityManager.RunningTaskInfo> tasks = mAm.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                return tasks.get(0).topActivity.getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private String topViaUsage() {
        if (mUsage == null) {
            return null;
        }
        try {
            final long end = System.currentTimeMillis();
            final UsageEvents events = mUsage.queryEvents(end - 10_000L, end);
            if (events == null) {
                return null;
            }
            final UsageEvents.Event event = new UsageEvents.Event();
            String latest = null;
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                if (event.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                    latest = event.getPackageName();
                }
            }
            return latest;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
