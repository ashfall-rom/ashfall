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
import android.content.Intent;

import androidx.fragment.app.Fragment;

/**
 * Per-preset power editor screen hosted in its own {@link PartsActivity} so it
 * uses standard Settings activity transitions and single-step Back navigation.
 */
public class PowerPresetEditActivity extends PartsActivity {

    public static final String EXTRA_PRESET_ID = "org.ashfall.parts.extra.POWER_PRESET_ID";

    public static Intent intent(Context context, String presetId) {
        final Intent intent = new Intent(context, PowerPresetEditActivity.class);
        intent.putExtra(EXTRA_PRESET_ID, presetId);
        return intent;
    }

    @Override
    protected int getPageTitle() {
        return R.string.power_editor_edit_title;
    }

    @Override
    protected Fragment createFragment() {
        final String id = getIntent().getStringExtra(EXTRA_PRESET_ID);
        return PowerPresetActivity.PresetEditFragment.newInstance(id);
    }
}
