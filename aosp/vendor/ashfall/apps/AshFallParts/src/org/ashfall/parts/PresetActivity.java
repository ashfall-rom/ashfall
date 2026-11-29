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

import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;
import org.ashfall.parts.ui.Ui;

/**
 * The fan preset list (#265): lists every preset and opens
 * {@link PresetEditActivity} for each editable preset — the same shape as the
 * Power preset list ({@link PowerPresetActivity}).
 *
 * <p>{@code builtin.off} is the fan-off state, not a preset: its list row
 * activates the fan-off state directly and it has no editor.  Every other
 * preset — built-ins included — opens in {@link PresetEditActivity}.
 */
public class PresetActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.presets_title;
    }

    @Override
    protected Fragment createFragment() {
        return new PresetListFragment();
    }

    /** Opens the per-preset editor as its own page (#279). */
    private void openEditor(String presetId) {
        startActivity(PresetEditActivity.intent(this, presetId));
    }

    // ---------------------------------------------------------------------
    // Preset list
    // ---------------------------------------------------------------------

    /** Every preset, the active one marked; a tap opens it for editing. */
    public static class PresetListFragment extends PreferenceFragmentCompat {

        private PresetStore mStore;
        private PreferenceCategory mCategory;
        private Preference mAddRow;
        private Preference mResetRow;
        private boolean mFirstResume = true;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = PresetStore.get(requireContext());
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            mCategory = new PreferenceCategory(requireContext());
            mCategory.setTitle(R.string.presets_title);
            screen.addPreference(mCategory);

            final Preference add = new Preference(requireContext());
            add.setKey("preset_add");
            add.setTitle(R.string.fan_new_preset);
            add.setIcon(R.drawable.ic_ashfall_fan);
            add.setOnPreferenceClickListener(preference -> {
                final Preset preset = mStore.add(
                        mStore.newPresetName(requireContext()), Preset.MODE_SMART,
                        Fan.manualPct(), Fan.curve());
                if (preset == null) {
                    Toast.makeText(requireContext(), R.string.preset_limit,
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
                rebuild();
                ((PresetActivity) requireActivity()).openEditor(preset.id);
                return true;
            });

            final Preference reset = new Preference(requireContext());
            reset.setKey("preset_reset");
            reset.setTitle(R.string.preset_reset_title);
            reset.setSummary(R.string.preset_reset_summary);
            reset.setOnPreferenceClickListener(preference -> {
                new AlertDialog.Builder(requireContext())
                        .setTitle(R.string.preset_reset_title)
                        .setMessage(R.string.preset_reset_confirm)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.reset, (dialog, which) -> {
                            mStore.resetUserPresets();
                            rebuild();
                        })
                        .show();
                return true;
            });

            mAddRow = add;
            mResetRow = reset;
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
            final Preset active = Fan.activePreset(mStore);
            final String activeId = active == null ? null : active.id;
            mCategory.removeAll();
            for (Preset preset : mStore.all()) {
                final Preference row = new Preference(requireContext());
                row.setKey("preset_row_" + preset.id);
                row.setTitle(Ui.presetName(requireContext(), preset));
                final String mode = Ui.presetModeSummary(requireContext(), preset);
                String summary = preset.builtin
                        ? getString(R.string.preset_builtin_summary, mode)
                        : getString(R.string.preset_user_summary,
                                getString(R.string.fan_preset_none_custom), mode);
                if (preset.id.equals(activeId)) {
                    summary = getString(R.string.preset_editor_active_note) + "\n" + summary;
                }
                row.setSummary(summary);
                row.setOnPreferenceClickListener(preference -> {
                    if (preset.id.equals(PresetStore.ID_OFF)) {
                        // Off is the fan state, not an editable preset: a tap
                        // turns the fan off, exactly like the Fan page's row.
                        applyPreset(preset);
                        rebuild();
                    } else {
                        ((PresetActivity) requireActivity()).openEditor(preset.id);
                    }
                    return true;
                });
                mCategory.addPreference(row);
            }
            // Same ordering caveat as the Fan page: these rows are reused, so
            // reset their order before re-adding or they sort above the preset
            // rows that were just created.
            if (mAddRow != null) {
                mAddRow.setOrder(Preference.DEFAULT_ORDER);
                mCategory.addPreference(mAddRow);
            }
            if (mResetRow != null) {
                mResetRow.setOrder(Preference.DEFAULT_ORDER);
                mCategory.addPreference(mResetRow);
            }
        }

        /** Applies a preset and remembers it for the Fan page switch. */
        private void applyPreset(Preset preset) {
            Fan.apply(preset);
            Prefs.setLastPreset(requireContext(), preset.id);
        }
    }
}
