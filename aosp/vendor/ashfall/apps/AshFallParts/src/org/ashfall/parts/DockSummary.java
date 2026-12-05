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

import org.ashfall.parts.hw.Displays;
import org.ashfall.parts.hw.Dock;

/**
 * Summary line for the Docking row on the Handheld Settings page.
 */
public final class DockSummary {

    private final Context mContext;

    public DockSummary(Context context) {
        mContext = context.getApplicationContext();
    }

    public String provideSummary() {
        final String state = Displays.isDocked(mContext)
                ? mContext.getString(R.string.docking_state_docked)
                : mContext.getString(R.string.docking_state_undocked);
        return mContext.getString(R.string.docking_home_summary,
                state, modeTitle(mContext, Dock.displayMode()));
    }

    public static String modeTitle(Context context, String mode) {
        if (Dock.MODE_KEEP_EXTERNAL_ON.equals(mode)) {
            return context.getString(R.string.docking_mode_keep_external_title);
        }
        if (Dock.MODE_EXTERNAL_ONLY.equals(mode)) {
            return context.getString(R.string.docking_mode_external_only_title);
        }
        return context.getString(R.string.docking_mode_default_title);
    }
}
