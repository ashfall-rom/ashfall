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

import android.app.AlertDialog;
import android.os.Bundle;
import android.widget.Toast;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import org.ashfall.parts.hw.Power;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;

/**
 * The Power preset list (#156 §5, §6, §12): lists every preset — the
 * built-ins included — and opens {@link PowerPresetEditActivity} for each one.
 *
 * <p>The Power page keeps the live graph and the preset list;
 * {@link PowerPresetEditActivity} is the only place that changes a preset's
 * values, so the page cannot silently edit the active preset while the user is
 * looking at another one.
 */
public class PowerPresetActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.power_editor_title;
    }

    @Override
    protected Fragment createFragment() {
        return new PresetListFragment();
    }

    /** Opens the per-preset editor as its own page (#279). */
    private void openEditor(String presetId) {
        startActivity(PowerPresetEditActivity.intent(this, presetId));
    }

    // ---------------------------------------------------------------------
    // Preset list
    // ---------------------------------------------------------------------

    /** Every preset, the active one marked; a tap opens it for editing. */
    public static class PresetListFragment extends PreferenceFragmentCompat {

        private PowerPresetStore mStore;
        private PreferenceCategory mCategory;
        private Preference mAddRow;
        private Preference mResetRow;
        private boolean mFirstResume = true;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = PowerPresetStore.get(requireContext());
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            mCategory = new PreferenceCategory(requireContext());
            mCategory.setTitle(R.string.power_editor_list_title);
            screen.addPreference(mCategory);

            mAddRow = new Preference(requireContext());
            mAddRow.setKey("power_preset_add");
            mAddRow.setTitle(R.string.power_editor_add_title);
            mAddRow.setSummary(R.string.power_editor_add_summary);
            mAddRow.setIcon(R.drawable.ic_ashfall_power);
            mAddRow.setOnPreferenceClickListener(preference -> {
                addPreset();
                return true;
            });

            mResetRow = new Preference(requireContext());
            mResetRow.setKey("power_preset_reset_all");
            mResetRow.setTitle(R.string.power_editor_reset_title);
            mResetRow.setSummary(R.string.power_editor_reset_summary);
            mResetRow.setOnPreferenceClickListener(preference -> {
                confirmResetAll();
                return true;
            });

            // Build the dynamic rows before the screen is attached, and rebuild
            // only after returning from the editor (see onResume).
            rebuild();
            setPreferenceScreen(screen);
        }

        @Override
        public void onResume() {
            super.onResume();
            if (mFirstResume) {
                mFirstResume = false;
            } else if (getListView() != null) {
                // Returning from the editor: rebuild after this layout pass.
                getListView().post(this::rebuild);
            }
        }

        private void rebuild() {
            if (mCategory == null) {
                return;
            }
            final PowerPreset active = Power.activePreset(mStore);
            final String activeId = active == null ? null : active.id;
            mCategory.removeAll();
            for (PowerPreset preset : mStore.all()) {
                final Preference row = new Preference(requireContext());
                row.setKey("power_editor_preset_" + preset.id);
                row.setTitle(preset.displayName(requireContext()));
                String summary = preset.summary(requireContext());
                if (preset.id.equals(activeId)) {
                    summary = getString(R.string.power_editor_active_note) + "\n" + summary;
                }
                row.setSummary(summary);
                row.setOnPreferenceClickListener(preference -> {
                    ((PowerPresetActivity) requireActivity()).openEditor(preset.id);
                    return true;
                });
                mCategory.addPreference(row);
            }
            // Reused rows keep their old order; reset it so they stay last.
            mAddRow.setOrder(Preference.DEFAULT_ORDER);
            mCategory.addPreference(mAddRow);
            mResetRow.setOrder(Preference.DEFAULT_ORDER);
            mCategory.addPreference(mResetRow);
        }

        /** A new user preset starts as a copy of the active one. */
        private void addPreset() {
            final PowerPreset active = Power.activePreset(mStore);
            if (active == null) {
                return;
            }
            final PowerPreset preset = mStore.add(active,
                    mStore.newPresetName(requireContext()));
            if (preset == null) {
                Toast.makeText(requireContext(), R.string.power_preset_limit,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            rebuild();
            ((PowerPresetActivity) requireActivity()).openEditor(preset.id);
        }

        private void confirmResetAll() {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.power_reset_presets_confirm)
                    .setMessage(R.string.power_reset_presets_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.reset, (dialog, which) -> {
                        mStore.resetAll();
                        rebuild();
                    })
                    .show();
        }
    }
}
