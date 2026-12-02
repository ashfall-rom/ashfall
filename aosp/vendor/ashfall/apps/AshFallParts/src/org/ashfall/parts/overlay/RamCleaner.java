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
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Safe background RAM cleaner.
 *
 * <p>Strictly excludes the current foreground app, {@code org.ashfall.parts},
 * active launcher/home apps, {@code com.android.systemui}, active input methods,
 * persistent processes ({@link ApplicationInfo#FLAG_PERSISTENT}), and apps
 * running foreground services so trimming never disrupts the active game or
 * system stability.
 */
public final class RamCleaner {

    public static final class MemorySnapshot {
        public final long totalBytes;
        public final long availBytes;
        public final long usedBytes;

        MemorySnapshot(long totalBytes, long availBytes) {
            this.totalBytes = Math.max(0L, totalBytes);
            this.availBytes = Math.max(0L, Math.min(this.totalBytes, availBytes));
            this.usedBytes = Math.max(0L, this.totalBytes - this.availBytes);
        }
    }

    public static final class CleanResult {
        public final int freedMb;
        public final int trimmedPackages;
        public final MemorySnapshot after;

        CleanResult(int freedMb, int trimmedPackages, MemorySnapshot after) {
            this.freedMb = freedMb;
            this.trimmedPackages = trimmedPackages;
            this.after = after;
        }
    }

    private RamCleaner() {
    }

    public static MemorySnapshot readMemory(Context context) {
        final ActivityManager am =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        final ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        if (am != null) {
            am.getMemoryInfo(info);
        }
        return new MemorySnapshot(info.totalMem, info.availMem);
    }

    /**
     * Safely trims eligible background processes. Call on a worker thread.
     */
    public static CleanResult clean(Context context, String foregroundPackage) {
        final ActivityManager am =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            final MemorySnapshot snap = readMemory(context);
            return new CleanResult(0, 0, snap);
        }

        final MemorySnapshot before = readMemory(context);
        final Set<String> protectedPkgs = buildProtectedSet(context, am, foregroundPackage);

        final Set<String> targets = new HashSet<>();
        final List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
        if (procs != null) {
            for (ActivityManager.RunningAppProcessInfo proc : procs) {
                if (proc.pkgList == null) {
                    continue;
                }
                // Never kill anything at or above foreground-service / perceptible importance.
                if (proc.importance
                        <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE) {
                    for (String pkg : proc.pkgList) {
                        protectedPkgs.add(pkg);
                    }
                    continue;
                }
                for (String pkg : proc.pkgList) {
                    if (pkg != null && !pkg.isEmpty() && !protectedPkgs.contains(pkg)) {
                        targets.add(pkg);
                    }
                }
            }
        }

        int trimmed = 0;
        for (String pkg : targets) {
            if (protectedPkgs.contains(pkg)) {
                continue;
            }
            try {
                am.killBackgroundProcesses(pkg);
                trimmed++;
            } catch (Throwable ignored) {
            }
        }

        try {
            Thread.sleep(200);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        final MemorySnapshot after = readMemory(context);
        final long delta = Math.max(0L, after.availBytes - before.availBytes);
        final int freedMb = (int) (delta / (1024L * 1024L));
        return new CleanResult(freedMb, trimmed, after);
    }

    private static Set<String> buildProtectedSet(Context context, ActivityManager am,
            String foregroundPackage) {
        final Set<String> protectedPkgs = new HashSet<>();
        protectedPkgs.add("android");
        protectedPkgs.add("com.android.systemui");
        protectedPkgs.add(context.getPackageName());
        if (foregroundPackage != null && !foregroundPackage.isEmpty()) {
            protectedPkgs.add(foregroundPackage);
        }

        // Re-check top task at the moment of cleaning so we never race a switch.
        try {
            final List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(2);
            if (tasks != null) {
                for (ActivityManager.RunningTaskInfo task : tasks) {
                    if (task.topActivity != null) {
                        protectedPkgs.add(task.topActivity.getPackageName());
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Protect all home / launcher packages.
        final PackageManager pm = context.getPackageManager();
        try {
            final Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            final List<ResolveInfo> homes = pm.queryIntentActivities(home,
                    PackageManager.MATCH_DEFAULT_ONLY);
            if (homes != null) {
                for (ResolveInfo ri : homes) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        protectedPkgs.add(ri.activityInfo.packageName);
                    }
                }
            }
            final ResolveInfo resolved = pm.resolveActivity(home,
                    PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null && resolved.activityInfo != null) {
                protectedPkgs.add(resolved.activityInfo.packageName);
            }
        } catch (Throwable ignored) {
        }

        // Protect enabled and default input methods.
        try {
            final InputMethodManager imm =
                    (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                    if (info.getPackageName() != null) {
                        protectedPkgs.add(info.getPackageName());
                    }
                }
            }
            final String defIme = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.DEFAULT_INPUT_METHOD);
            if (defIme != null && !defIme.isEmpty()) {
                final ComponentName cn = ComponentName.unflattenFromString(defIme);
                if (cn != null) {
                    protectedPkgs.add(cn.getPackageName());
                }
            }
        } catch (Throwable ignored) {
        }

        // Protect apps running foreground services.
        try {
            final List<ActivityManager.RunningServiceInfo> services = am.getRunningServices(200);
            if (services != null) {
                for (ActivityManager.RunningServiceInfo svc : services) {
                    if (svc.foreground && svc.service != null) {
                        protectedPkgs.add(svc.service.getPackageName());
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Protect FLAG_PERSISTENT processes.
        try {
            final List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (ActivityManager.RunningAppProcessInfo proc : procs) {
                    if (proc.pkgList == null) {
                        continue;
                    }
                    for (String pkg : proc.pkgList) {
                        if (pkg == null) {
                            continue;
                        }
                        try {
                            final ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                            if ((ai.flags & ApplicationInfo.FLAG_PERSISTENT) != 0) {
                                protectedPkgs.add(pkg);
                            }
                        } catch (PackageManager.NameNotFoundException ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        return protectedPkgs;
    }
}
