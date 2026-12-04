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

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import org.ashfall.parts.ipc.Props;

import java.lang.reflect.Method;

/**
 * Horizontal orientation lock controller backed by {@code IWindowManager}.
 *
 * <p>When enabled, locks {@link Display#DEFAULT_DISPLAY} to {@link Surface#ROTATION_0}
 * with {@code FIXED_TO_USER_ROTATION_ENABLED} so neither app-requested orientations
 * (including reverse-landscape or portrait) nor auto-rotate sensors can rotate the
 * screen away from upright landscape.
 */
public final class HorizontalLock {

    private static final String TAG = "AshFallParts";

    private static final String PROP_ENABLED = "persist.ashfall.display.horiz_lock";
    private static final String PROP_PREV_ACCEL = "persist.ashfall.display.prev_accel_rotation";
    private static final String PROP_PREV_USER_ROT = "persist.ashfall.display.prev_user_rotation";
    private static final String CALLER = "AshFallParts.HorizontalLock";

    /* Mirror IWindowManager.FIXED_TO_USER_ROTATION_* constants so the SDK
     * preview build compiles without @hide stubs. */
    private static final int FIXED_TO_USER_ROTATION_DEFAULT = 0;
    private static final int FIXED_TO_USER_ROTATION_ENABLED = 2;

    private HorizontalLock() {
    }

    public static boolean isEnabled() {
        return Props.getBoolean(PROP_ENABLED, false);
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        final WmApi wm = WmApi.lookup();
        if (wm == null) {
            return false;
        }
        final ContentResolver cr = context.getContentResolver();
        if (enabled) {
            if (!isEnabled()) {
                final int accel = Settings.System.getInt(
                        cr, Settings.System.ACCELEROMETER_ROTATION, 0);
                final int userRot = Settings.System.getInt(
                        cr, Settings.System.USER_ROTATION, Surface.ROTATION_0);
                Props.setInt(PROP_PREV_ACCEL, accel);
                Props.setInt(PROP_PREV_USER_ROT, userRot);
            }
            if (!wm.freezeRotation(Surface.ROTATION_0)
                    || !wm.setFixedToUserRotation(FIXED_TO_USER_ROTATION_ENABLED)) {
                return false;
            }
            Props.setInt(PROP_ENABLED, 1);
            return true;
        }

        if (!wm.setFixedToUserRotation(FIXED_TO_USER_ROTATION_DEFAULT)) {
            return false;
        }
        final int prevAccel = Props.getInt(PROP_PREV_ACCEL, 0);
        final int prevUserRot = Props.getInt(PROP_PREV_USER_ROT, Surface.ROTATION_0);
        if (prevAccel == 1) {
            wm.thawRotation();
        } else if (prevUserRot >= Surface.ROTATION_0
                && prevUserRot <= Surface.ROTATION_270
                && prevUserRot != Surface.ROTATION_0) {
            wm.freezeRotation(prevUserRot);
        }
        Props.setInt(PROP_ENABLED, 0);
        return true;
    }

    private static final class WmApi {
        private final Object mService;
        private final Method mFreezeDisplayRotation;
        private final Method mThawDisplayRotation;
        private final Method mSetFixedToUserRotation;

        private WmApi(Object service, Method freeze, Method thaw, Method setFixed) {
            mService = service;
            mFreezeDisplayRotation = freeze;
            mThawDisplayRotation = thaw;
            mSetFixedToUserRotation = setFixed;
        }

        static WmApi lookup() {
            try {
                final Class<?> wmgClass = Class.forName("android.view.WindowManagerGlobal");
                final Object service = wmgClass.getMethod("getWindowManagerService").invoke(null);
                if (service == null) {
                    Log.w(TAG, "getWindowManagerService() returned null");
                    return null;
                }
                final Class<?> iwmClass = service.getClass();
                final Method freeze = iwmClass.getMethod(
                        "freezeDisplayRotation", int.class, int.class, String.class);
                final Method thaw = iwmClass.getMethod(
                        "thawDisplayRotation", int.class, String.class);
                final Method setFixed = iwmClass.getMethod(
                        "setFixedToUserRotation", int.class, int.class);
                return new WmApi(service, freeze, thaw, setFixed);
            } catch (Throwable t) {
                Log.w(TAG, "Failed to resolve IWindowManager methods", t);
                return null;
            }
        }

        boolean freezeRotation(int rotation) {
            try {
                mFreezeDisplayRotation.invoke(
                        mService, Display.DEFAULT_DISPLAY, rotation, CALLER);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "freezeDisplayRotation(" + rotation + ") failed", t);
                return false;
            }
        }

        boolean thawRotation() {
            try {
                mThawDisplayRotation.invoke(mService, Display.DEFAULT_DISPLAY, CALLER);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "thawDisplayRotation() failed", t);
                return false;
            }
        }

        boolean setFixedToUserRotation(int mode) {
            try {
                mSetFixedToUserRotation.invoke(mService, Display.DEFAULT_DISPLAY, mode);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "setFixedToUserRotation(" + mode + ") failed", t);
                return false;
            }
        }
    }
}
