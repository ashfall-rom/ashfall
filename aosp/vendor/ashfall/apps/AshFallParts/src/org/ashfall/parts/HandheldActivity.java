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

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Led;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;
import org.ashfall.parts.overlay.OverlayConfig;
import org.ashfall.parts.overlay.TouchMapStore;
import org.ashfall.parts.ui.Ui;

/** The injected Settings homepage entry: one row per page. */
public class HandheldActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.handheld_title;
    }

    @Override
    protected Fragment createFragment() {
        return new HandheldFragment();
    }

    public static class HandheldFragment extends PreferenceFragmentCompat {

        private Preference mFanRow;
        private Preference mLightingRow;
        private Preference mControllerRow;
        private Preference mPowerRow;
        private Preference mMemoryRow;
        private Preference mOverlayRow;
        private ControllerSummary mControllerSummary;
        private PowerSummary mPowerSummary;
        private MemorySummary mMemorySummary;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private final Runnable mTick = new Runnable() {
            @Override
            public void run() {
                refreshSummaries();
                mHandler.postDelayed(this, 3000);
            }
        };

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            final PreferenceCategory category = new PreferenceCategory(requireContext());
            category.setTitle(R.string.handheld_title);
            screen.addPreference(category);

            mFanRow = new Preference(requireContext());
            mFanRow.setKey("home_fan");
            mFanRow.setTitle(R.string.fan_title);
            mFanRow.setIcon(R.drawable.ic_ashfall_fan);
            mFanRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), FanActivity.class));
                return true;
            });
            category.addPreference(mFanRow);

            mLightingRow = new Preference(requireContext());
            mLightingRow.setKey("home_lighting");
            mLightingRow.setTitle(R.string.lighting_title);
            mLightingRow.setIcon(R.drawable.ic_ashfall_lighting);
            mLightingRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), LightingActivity.class));
                return true;
            });
            category.addPreference(mLightingRow);

            mControllerRow = new Preference(requireContext());
            mControllerRow.setKey("home_controller");
            mControllerRow.setTitle(R.string.controller_title);
            mControllerRow.setIcon(R.drawable.ic_gamepad);
            mControllerRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), ControllerActivity.class));
                return true;
            });
            mControllerSummary = new ControllerSummary(requireContext());
            category.addPreference(mControllerRow);

            mPowerRow = new Preference(requireContext());
            mPowerRow.setKey("home_power");
            mPowerRow.setTitle(R.string.power_title);
            mPowerRow.setIcon(R.drawable.ic_ashfall_power);
            mPowerRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), PowerActivity.class));
                return true;
            });
            mPowerSummary = new PowerSummary(requireContext());
            category.addPreference(mPowerRow);

            mMemoryRow = new Preference(requireContext());
            mMemoryRow.setKey("home_memory");
            mMemoryRow.setTitle(R.string.memory_title);
            mMemoryRow.setIcon(R.drawable.ic_ashfall_memory);
            mMemoryRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), MemoryActivity.class));
                return true;
            });
            mMemorySummary = new MemorySummary(requireContext());
            category.addPreference(mMemoryRow);

            mOverlayRow = new Preference(requireContext());
            mOverlayRow.setKey("home_overlay");
            mOverlayRow.setTitle(R.string.overlay_title);
            mOverlayRow.setIcon(R.drawable.ic_ashfall_overlay);
            mOverlayRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), OverlayActivity.class));
                return true;
            });
            category.addPreference(mOverlayRow);

            final Preference note = new Preference(requireContext());
            note.setKey("home_note");
            note.setSelectable(false);
            note.setSummary(R.string.home_daemon_note);
            screen.addPreference(note);

            setPreferenceScreen(screen);
        }

        @Override
        public void onResume() {
            super.onResume();
            refreshSummaries();
            mHandler.removeCallbacks(mTick);
            mHandler.postDelayed(mTick, 3000);
        }

        @Override
        public void onPause() {
            super.onPause();
            mHandler.removeCallbacks(mTick);
        }

        private void refreshSummaries() {
            if (mFanRow == null) {
                return;
            }
            final PresetStore store = PresetStore.get(requireContext());
            final Preset preset = Fan.activePreset(store);
            final String presetName = Ui.presetName(requireContext(), preset);
            final int temperature = Fan.temperatureCelsius();
            final String temperatureText = temperature < 0 ? "—"
                    : getString(R.string.temperature_value, temperature);
            mFanRow.setSummary(getString(R.string.home_fan_summary, presetName, temperatureText));

            final int target = Prefs.ledTarget(requireContext());
            final String colour = Led.colorFor(target);
            final String lighting = Ui.ledModeName(requireContext(), Led.effect()) + " · "
                    + (Led.isOn() ? Ui.hex(colour) : getString(R.string.off));
            mLightingRow.setSummary(lighting);

            mControllerRow.setSummary(mControllerSummary.provideSummary(mControllerRow));
            mPowerRow.setSummary(mPowerSummary.provideSummary(mPowerRow));
            mMemoryRow.setSummary(mMemorySummary.provideSummary(mMemoryRow));

            if (mOverlayRow != null) {
                if (OverlayConfig.isEnabled()) {
                    final String edge = getString(OverlayConfig.isLeftEdge()
                            ? R.string.overlay_edge_left : R.string.overlay_edge_right);
                    final int mapped = TouchMapStore.get(requireContext()).count();
                    mOverlayRow.setSummary(mapped > 0
                            ? getString(R.string.overlay_home_on_mapped, edge, mapped)
                            : getString(R.string.overlay_home_on, edge));
                } else {
                    mOverlayRow.setSummary(R.string.overlay_home_off);
                }
            }
        }
    }
}
