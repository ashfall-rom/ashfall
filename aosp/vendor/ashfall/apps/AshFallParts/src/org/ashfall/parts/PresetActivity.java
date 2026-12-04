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
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;
import org.ashfall.parts.ui.PresetListRowPreference;
import org.ashfall.parts.ui.PresetOverviewPreference;
import org.ashfall.parts.ui.SliderPreference;
import org.ashfall.parts.ui.Ui;

/**
 * The fan preset editor (#265): a list of every preset and one screen per
 * preset with its mode, manual percentage and curve — the same shape as the
 * Power preset editor ({@link PowerPresetActivity}).
 *
 * <p>The Fan page keeps the live controls; this editor is the only place that
 * changes a preset's values.  An edit is saved immediately; when the edited
 * preset is the active one it is also applied to the daemon-visible
 * properties, so the fan follows at once.
 *
 * <p>{@code builtin.off} is the fan-off state, not a preset: its list row
 * activates the fan-off state directly and it has no editor.  Every other
 * preset — built-ins included — can change its mode, manual percentage and
 * curve, apply itself, be duplicated and deleted, and the stock ids can be
 * reset to their factory values.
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

    /** Opens the per-preset editor activity on top of the list. */
    private void openEditor(String presetId) {
        startActivity(PresetEditActivity.intent(this, presetId));
    }

    // ---------------------------------------------------------------------
    // Preset list
    // ---------------------------------------------------------------------

    /** Every preset, the active one marked; a tap opens it for editing. */
    public static class PresetListFragment extends PreferenceFragmentCompat {

        private PresetStore mStore;
        private PreferenceCategory mPresetsCategory;
        private PreferenceCategory mManageCategory;
        private boolean mFirstResume = true;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = PresetStore.get(requireContext());
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            mPresetsCategory = new PreferenceCategory(requireContext());
            mPresetsCategory.setKey("fan_presets_list");
            mPresetsCategory.setTitle(R.string.preset_list_category);
            mPresetsCategory.setIconSpaceReserved(false);
            screen.addPreference(mPresetsCategory);

            mManageCategory = new PreferenceCategory(requireContext());
            mManageCategory.setKey("fan_presets_manage");
            mManageCategory.setTitle(R.string.preset_manage_category);
            mManageCategory.setIconSpaceReserved(false);
            screen.addPreference(mManageCategory);

            final Preference add = new Preference(requireContext());
            add.setKey("preset_add");
            add.setTitle(R.string.fan_new_preset);
            add.setIconSpaceReserved(false);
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
            mManageCategory.addPreference(add);

            final Preference reset = new Preference(requireContext());
            reset.setKey("preset_reset");
            reset.setTitle(R.string.preset_reset_title);
            reset.setSummary(R.string.preset_reset_summary);
            reset.setIconSpaceReserved(false);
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
            mManageCategory.addPreference(reset);

            // Build the dynamic rows before the screen is attached, and rebuild
            // only after returning from the editor (see onResume).
            rebuild();
            setPreferenceScreen(screen);
        }

        @Override
        public void onViewCreated(View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            Ui.extendDpadFocusRange(getListView());
        }

        @Override
        public void onResume() {
            super.onResume();
            ((PresetActivity) requireActivity()).setTitle(R.string.presets_title);
            if (mFirstResume) {
                mFirstResume = false;
            } else if (getListView() != null) {
                // Returning from the editor: rebuild after this layout pass.
                getListView().post(this::rebuild);
            }
        }

        private void rebuild() {
            if (mPresetsCategory == null) {
                return;
            }
            final Preset active = Fan.activePreset(mStore);
            final String activeId = active == null ? null : active.id;
            mPresetsCategory.removeAll();
            for (Preset preset : mStore.all()) {
                final PresetListRowPreference row = new PresetListRowPreference(requireContext());
                row.setKey("preset_row_" + preset.id);
                row.setTitle(Ui.presetName(requireContext(), preset));
                row.setStatus(preset.builtin, preset.id.equals(activeId));
                row.setSpecs(
                        getString(R.string.preset_spec_mode),
                        Ui.modeName(requireContext(), preset.mode),
                        getString(R.string.preset_spec_profile),
                        fanProfileValue(preset));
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
                mPresetsCategory.addPreference(row);
            }
        }

        private String fanProfileValue(Preset preset) {
            if (Preset.MODE_OFF.equals(preset.mode)) {
                return getString(R.string.preset_fan_profile_off);
            }
            if (Preset.MODE_MANUAL.equals(preset.mode)) {
                return getString(R.string.percent_value, preset.manualPct);
            }
            if (Preset.MODE_SMART.equals(preset.mode)) {
                return getString(R.string.preset_fan_curve_points,
                        preset.parsedCurve().size());
            }
            return getString(R.string.preset_fan_profile_auto);
        }

        /** Applies a preset and remembers it for the Fan page switch. */
        private void applyPreset(Preset preset) {
            Fan.apply(preset);
            Prefs.setLastPreset(requireContext(), preset.id);
        }
    }

    // ---------------------------------------------------------------------
    // One preset
    // ---------------------------------------------------------------------

    /** The mode, manual percentage and curve of one preset. */
    public static class PresetEditFragment extends PreferenceFragmentCompat {

        private static final String ARG_ID = "org.ashfall.parts.extra.PRESET_ID";
        /** The editable modes, in display order.  Off is a state, not a mode. */
        private static final String[] MODES = {
                Preset.MODE_QUIET, Preset.MODE_BALANCED, Preset.MODE_MAX,
                Preset.MODE_MANUAL, Preset.MODE_SMART,
        };

        private PresetStore mStore;
        private Preset mPreset;
        private PresetOverviewPreference mOverview;
        private Preference mMode;
        private SliderPreference mManual;
        private Preference mCurve;
        private Preference mApply;
        private Preference mIcon;
        private Preference mRename;

        static PresetEditFragment newInstance(String presetId) {
            final PresetEditFragment fragment = new PresetEditFragment();
            final Bundle args = new Bundle();
            args.putString(ARG_ID, presetId);
            fragment.setArguments(args);
            return fragment;
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = PresetStore.get(requireContext());
            final String id = getArguments() == null ? null : getArguments().getString(ARG_ID);
            mPreset = id == null ? null : mStore.byId(id);
            if (mPreset == null || mPreset.id.equals(PresetStore.ID_OFF)) {
                requireActivity().finish();
                setPreferenceScreen(getPreferenceManager()
                        .createPreferenceScreen(requireContext()));
                return;
            }

            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            addOverviewCategory(screen);
            addTuningCategory(screen);
            addActionsCategory(screen);
            addManageCategory(screen);

            syncControls();
            setPreferenceScreen(screen);
        }

        @Override
        public void onViewCreated(View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            Ui.extendDpadFocusRange(getListView());
        }

        @Override
        public void onResume() {
            super.onResume();
            if (mPreset == null) {
                return;
            }
            final Preset stored = mStore.byId(mPreset.id);
            if (stored == null) {
                // Deleted while this screen was open; the list is underneath.
                requireActivity().finish();
                return;
            }
            mPreset = stored;
            syncControls();
        }

        // -----------------------------------------------------------------
        // Rows
        // -----------------------------------------------------------------

        private void addOverviewCategory(PreferenceScreen screen) {
            final PreferenceCategory category = new PreferenceCategory(requireContext());
            category.setKey("preset_editor_header");
            category.setTitle(R.string.preset_editor_overview_category);
            category.setIconSpaceReserved(false);
            screen.addPreference(category);

            mOverview = new PresetOverviewPreference(requireContext());
            mOverview.setKey("preset_editor_values");
            category.addPreference(mOverview);
        }

        private void addTuningCategory(PreferenceScreen screen) {
            final PreferenceCategory tuning = new PreferenceCategory(requireContext());
            tuning.setKey("preset_editor_tuning");
            tuning.setTitle(R.string.preset_fan_tuning_category);
            tuning.setIconSpaceReserved(false);
            screen.addPreference(tuning);

            mMode = new Preference(requireContext());
            mMode.setKey("preset_editor_mode");
            mMode.setTitle(R.string.preset_editor_mode_title);
            mMode.setIcon(R.drawable.ic_preset_mode);
            mMode.setSummary(Ui.modeName(requireContext(), mPreset.mode));
            mMode.setOnPreferenceClickListener(preference -> {
                showModeDialog();
                return true;
            });
            tuning.addPreference(mMode);

            mManual = new SliderPreference(requireContext());
            mManual.setKey("preset_editor_manual");
            mManual.setTitle(R.string.preset_editor_manual_title);
            mManual.setIcon(R.drawable.ic_preset_manual);
            mManual.setRange(0, 100);
            mManual.setValueFormat(getString(R.string.percent_value_format));
            mManual.setValue(mPreset.manualPct);
            mManual.setValueChangedListener((preference, value) -> {
                mPreset.manualPct = value;
                commit();
            });
            tuning.addPreference(mManual);

            mCurve = new Preference(requireContext());
            mCurve.setKey("preset_editor_curve");
            mCurve.setTitle(R.string.fan_curve_title);
            mCurve.setIcon(R.drawable.ic_preset_curve);
            mCurve.setSummary(getString(R.string.fan_preset_curve_summary,
                    mPreset.parsedCurve().size()));
            mCurve.setOnPreferenceClickListener(preference -> {
                startActivity(CurveActivity.intent(requireContext(), mPreset.id));
                return true;
            });
            tuning.addPreference(mCurve);
        }

        private void addActionsCategory(PreferenceScreen screen) {
            final PreferenceCategory actions = new PreferenceCategory(requireContext());
            actions.setKey("preset_editor_actions");
            actions.setTitle(R.string.preset_actions_category);
            actions.setIconSpaceReserved(false);
            screen.addPreference(actions);

            mApply = new Preference(requireContext());
            mApply.setKey("preset_editor_apply");
            mApply.setTitle(R.string.preset_editor_apply_title);
            mApply.setIcon(R.drawable.ic_preset_apply);
            mApply.setOnPreferenceClickListener(preference -> {
                applyPreset();
                Toast.makeText(requireContext(), R.string.preset_editor_applied,
                        Toast.LENGTH_SHORT).show();
                syncControls();
                return true;
            });
            actions.addPreference(mApply);

            final Preference duplicate = new Preference(requireContext());
            duplicate.setKey("preset_editor_duplicate");
            duplicate.setTitle(R.string.duplicate);
            duplicate.setSummary(R.string.preset_editor_duplicate_summary);
            duplicate.setIcon(R.drawable.ic_preset_duplicate);
            duplicate.setOnPreferenceClickListener(preference -> {
                final Preset copy = mStore.duplicate(mPreset);
                if (copy == null) {
                    Toast.makeText(requireContext(), R.string.preset_limit,
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
                startActivity(PresetEditActivity.intent(requireContext(), copy.id));
                return true;
            });
            actions.addPreference(duplicate);

            if (PresetStore.isStockId(mPreset.id)) {
                final Preference reset = new Preference(requireContext());
                reset.setKey("preset_editor_reset");
                reset.setTitle(R.string.preset_editor_reset_one_title);
                reset.setSummary(R.string.preset_editor_reset_one_summary);
                reset.setIcon(R.drawable.ic_preset_reset);
                reset.setOnPreferenceClickListener(preference -> {
                    if (!mStore.resetPreset(mPreset)) {
                        return true;
                    }
                    // A deleted stock id is re-created, so pick the stored object.
                    final Preset stored = mStore.byId(mPreset.id);
                    if (stored != null) {
                        mPreset = stored;
                    }
                    if (isActive()) {
                        Fan.apply(mPreset);
                    }
                    syncControls();
                    return true;
                });
                actions.addPreference(reset);
            }
        }

        private void addManageCategory(PreferenceScreen screen) {
            final PreferenceCategory manage = new PreferenceCategory(requireContext());
            manage.setKey("preset_editor_manage");
            manage.setTitle(R.string.preset_manage_category);
            manage.setIconSpaceReserved(false);
            screen.addPreference(manage);

            mIcon = new Preference(requireContext());
            mIcon.setKey("preset_editor_icon");
            mIcon.setTitle(R.string.preset_icon_title);
            mIcon.setOnPreferenceClickListener(preference -> {
                Ui.showPresetIconDialog(requireContext(), Ui.effectiveFanIconKey(mPreset), key -> {
                    mPreset.icon = key.equals(Ui.defaultFanPresetIconKey(mPreset.id)) ? "" : key;
                    commit();
                });
                return true;
            });
            manage.addPreference(mIcon);

            mRename = new Preference(requireContext());
            mRename.setKey("preset_editor_rename");
            mRename.setTitle(R.string.rename);
            mRename.setSummary(mPreset.name);
            mRename.setIcon(R.drawable.ic_preset_rename);
            mRename.setOnPreferenceClickListener(preference -> {
                showRenameDialog();
                return true;
            });
            manage.addPreference(mRename);

            final Preference delete = new Preference(requireContext());
            delete.setKey("preset_editor_delete");
            delete.setTitle(R.string.delete);
            delete.setSummary(R.string.preset_editor_delete_summary);
            delete.setIcon(R.drawable.ic_preset_delete);
            delete.setOnPreferenceClickListener(preference -> {
                confirmDelete();
                return true;
            });
            manage.addPreference(delete);
        }

        // -----------------------------------------------------------------
        // State
        // -----------------------------------------------------------------

        private boolean isActive() {
            final Preset active = Fan.activePreset(mStore);
            return active != null && active.id.equals(mPreset.id);
        }

        /** Applies a preset to the daemon and remembers it for the Fan switch. */
        private void applyPreset() {
            Fan.apply(mPreset);
            Prefs.setLastPreset(requireContext(), mPreset.id);
        }

        /**
         * Saves the edit and, when the preset is the active one, applies it so
         * the daemon and the Fan page follow immediately.
         */
        private void commit() {
            mStore.save(mPreset);
            if (isActive()) {
                applyPreset();
            }
            syncControls();
        }

        private void syncControls() {
            if (mPreset == null) {
                return;
            }
            final boolean active = isActive();
            final boolean manualMode = Preset.MODE_MANUAL.equals(mPreset.mode);
            final boolean smartMode = Preset.MODE_SMART.equals(mPreset.mode);
            if (mOverview != null) {
                final PresetOverviewPreference.Row statusRow = new PresetOverviewPreference.Row(
                        getString(R.string.preset_spec_status),
                        getString(active
                                ? R.string.preset_badge_active : R.string.preset_badge_inactive),
                        active);
                final PresetOverviewPreference.Row originRow = new PresetOverviewPreference.Row(
                        getString(R.string.preset_spec_origin),
                        getString(mPreset.builtin
                                ? R.string.preset_badge_builtin : R.string.preset_badge_custom));
                final PresetOverviewPreference.Row modeRow = new PresetOverviewPreference.Row(
                        getString(R.string.preset_spec_mode),
                        Ui.modeName(requireContext(), mPreset.mode));
                if (manualMode) {
                    mOverview.setOverview(Ui.presetName(requireContext(), mPreset),
                            mPreset.builtin, active, statusRow, originRow, modeRow,
                            new PresetOverviewPreference.Row(
                                    getString(R.string.preset_spec_profile),
                                    getString(R.string.percent_value, mPreset.manualPct)));
                } else if (smartMode) {
                    mOverview.setOverview(Ui.presetName(requireContext(), mPreset),
                            mPreset.builtin, active, statusRow, originRow, modeRow,
                            new PresetOverviewPreference.Row(
                                    getString(R.string.preset_spec_curve),
                                    getString(R.string.preset_fan_curve_points,
                                            mPreset.parsedCurve().size())));
                } else {
                    mOverview.setOverview(Ui.presetName(requireContext(), mPreset),
                            mPreset.builtin, active, statusRow, originRow, modeRow);
                }
            }
            if (mMode != null) {
                mMode.setSummary(Ui.modeName(requireContext(), mPreset.mode));
            }
            if (mManual != null) {
                // The output slider only means something in Manual mode.
                mManual.setVisible(manualMode);
                mManual.setValue(mPreset.manualPct);
            }
            if (mCurve != null) {
                mCurve.setVisible(smartMode);
                mCurve.setSummary(getString(R.string.fan_preset_curve_summary,
                        mPreset.parsedCurve().size()));
            }
            if (mIcon != null) {
                mIcon.setIcon(Ui.tintedPresetIcon(requireContext(), Ui.fanPresetIcon(mPreset)));
                mIcon.setSummary(Ui.presetIconLabel(requireContext(),
                        Ui.effectiveFanIconKey(mPreset)));
            }
            if (mRename != null) {
                mRename.setSummary(mPreset.name);
            }
            if (mApply != null) {
                updateApplyRow(mApply);
            }
        }

        private void updateApplyRow(Preference apply) {
            if (isActive()) {
                apply.setSummary(R.string.preset_editor_apply_active);
                apply.setEnabled(false);
            } else {
                apply.setSummary(R.string.preset_editor_apply_inactive);
                apply.setEnabled(true);
            }
        }

        // -----------------------------------------------------------------
        // Dialogs
        // -----------------------------------------------------------------

        /** Quiet / Balanced / Performance / Manual / Smart — never Off. */
        private void showModeDialog() {
            if (!isAdded()) {
                return;
            }
            final CharSequence[] labels = new CharSequence[MODES.length];
            int checked = 0;
            for (int i = 0; i < MODES.length; i++) {
                labels[i] = Ui.modeName(requireContext(), MODES[i]);
                if (MODES[i].equals(mPreset.mode)) {
                    checked = i;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preset_editor_mode_title)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        dialog.dismiss();
                        mPreset.mode = MODES[which];
                        commit();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        private void showRenameDialog() {
            if (!isAdded()) {
                return;
            }
            final EditText input = new EditText(requireContext());
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setText(mPreset.name);
            input.setSelectAllOnFocus(true);
            final int padding = Ui.dp(requireContext(), 20);
            input.setPadding(padding, padding / 2, padding, padding / 2);
            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.preset_rename_title)
                    .setView(input)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save, null)
                    .create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> {
                        final String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            input.setError(getString(R.string.preset_name_empty));
                            return;
                        }
                        if (!mStore.rename(mPreset, name)) {
                            input.setError(getString(R.string.preset_rename_failed));
                            return;
                        }
                        dialog.dismiss();
                        syncControls();
                    }));
            dialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            dialog.show();
            input.requestFocus();
        }

        private void confirmDelete() {
            if (!isAdded()) {
                return;
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.preset_delete_confirm,
                            Ui.presetName(requireContext(), mPreset)))
                    .setMessage(R.string.preset_delete_confirm_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, which) -> {
                        mStore.delete(mPreset);
                        requireActivity().finish();
                    })
                    .show();
        }
    }
}
