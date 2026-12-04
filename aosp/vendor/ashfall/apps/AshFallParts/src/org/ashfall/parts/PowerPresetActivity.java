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
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;

import org.ashfall.parts.hw.Power;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;
import org.ashfall.parts.ui.PresetListRowPreference;
import org.ashfall.parts.ui.PresetOverviewPreference;
import org.ashfall.parts.ui.SliderPreference;
import org.ashfall.parts.ui.TogglePreference;
import org.ashfall.parts.ui.Ui;

/**
 * The Power preset editor (#156 §5, §6, §12): a list of every preset — the
 * built-ins included — and one screen per preset with its CPU caps, governor
 * and GPU cap.
 *
 * <p>The Power page keeps the live graph and the preset list; this editor is
 * the only place that changes a preset's values, so the page cannot silently
 * edit the active preset while the user is looking at another one.  An edit is
 * saved immediately; when the edited preset is the active one it is also
 * written to the {@code persist.ashfall.perf.*} properties, so the device
 * follows at once.  "Apply" makes any preset the active one.
 *
 * <p>Built-ins keep their id and name, can be edited and are restored by
 * "Reset to factory values"; user presets can be duplicated, renamed and
 * deleted, and every GPU step (940 and 1000 MHz included) can be stored in a
 * preset.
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

    /** Opens the per-preset editor activity on top of the list. */
    private void openEditor(String presetId) {
        startActivity(PowerPresetEditActivity.intent(this, presetId));
    }

    // ---------------------------------------------------------------------
    // Preset list
    // ---------------------------------------------------------------------

    /** Every preset, the active one marked; a tap opens it for editing. */
    public static class PresetListFragment extends PreferenceFragmentCompat {

        private PowerPresetStore mStore;
        private PreferenceCategory mPresetsCategory;
        private PreferenceCategory mManageCategory;
        private boolean mFirstResume = true;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = PowerPresetStore.get(requireContext());
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            mPresetsCategory = new PreferenceCategory(requireContext());
            mPresetsCategory.setKey("power_presets_list");
            mPresetsCategory.setTitle(R.string.preset_list_category);
            mPresetsCategory.setIconSpaceReserved(false);
            screen.addPreference(mPresetsCategory);

            mManageCategory = new PreferenceCategory(requireContext());
            mManageCategory.setKey("power_presets_manage");
            mManageCategory.setTitle(R.string.preset_manage_category);
            mManageCategory.setIconSpaceReserved(false);
            screen.addPreference(mManageCategory);

            final Preference addRow = new Preference(requireContext());
            addRow.setKey("power_preset_add");
            addRow.setTitle(R.string.power_editor_add_title);
            addRow.setSummary(R.string.power_editor_add_summary);
            addRow.setIconSpaceReserved(false);
            addRow.setOnPreferenceClickListener(preference -> {
                addPreset();
                return true;
            });
            mManageCategory.addPreference(addRow);

            final Preference resetRow = new Preference(requireContext());
            resetRow.setKey("power_preset_reset_all");
            resetRow.setTitle(R.string.power_editor_reset_title);
            resetRow.setSummary(R.string.power_editor_reset_summary);
            resetRow.setIconSpaceReserved(false);
            resetRow.setOnPreferenceClickListener(preference -> {
                confirmResetAll();
                return true;
            });
            mManageCategory.addPreference(resetRow);

            // Build the dynamic rows before the screen is attached.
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
            ((PowerPresetActivity) requireActivity()).setTitle(R.string.power_editor_title);
            if (mFirstResume) {
                mFirstResume = false;
            } else if (getListView() != null) {
                // Returning from the editor: rebuild after the current layout pass.
                getListView().post(this::rebuild);
            }
        }

        private void rebuild() {
            if (mPresetsCategory == null) {
                return;
            }
            final PowerPreset active = Power.activePreset(mStore);
            final String activeId = active == null ? null : active.id;
            mPresetsCategory.removeAll();
            for (PowerPreset preset : mStore.all()) {
                final PresetListRowPreference row = new PresetListRowPreference(requireContext());
                row.setKey("power_editor_preset_" + preset.id);
                row.setTitle(preset.displayName(requireContext()));
                row.setStatus(preset.builtin, preset.id.equals(activeId));
                row.setSpecs(
                        getString(R.string.preset_spec_cpu),
                        getString(R.string.preset_power_caps_value,
                                preset.silverMhz, preset.goldMhz, preset.primeMhz),
                        getString(R.string.preset_spec_gpu),
                        getString(R.string.preset_power_gpu_value, preset.gpuMhz),
                        getString(R.string.preset_spec_governor),
                        Power.sanitizeGovernor(preset.governor),
                        getString(R.string.preset_spec_tuning),
                        Ui.powerBoostFlagsSummary(requireContext(), preset));
                row.setOnPreferenceClickListener(preference -> {
                    ((PowerPresetActivity) requireActivity()).openEditor(preset.id);
                    return true;
                });
                mPresetsCategory.addPreference(row);
            }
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

    // ---------------------------------------------------------------------
    // One preset
    // ---------------------------------------------------------------------

    /** The CPU caps, the governor and the GPU cap of one preset. */
    public static class PresetEditFragment extends PreferenceFragmentCompat {

        private static final String ARG_ID = "org.ashfall.parts.extra.POWER_PRESET_ID";
        /** One D-pad press moves a cap slider by this many MHz. */
        private static final int CAP_STEP_MHZ = 50;

        private PowerPresetStore mStore;
        private PowerPreset mPreset;
        private PresetOverviewPreference mOverview;
        private CapSliderPreference mSilver;
        private CapSliderPreference mGold;
        private CapSliderPreference mPrime;
        private Preference mGovernor;
        private Preference mGpu;
        private TogglePreference mGpuIdle;
        private TogglePreference mPinBigCores;
        private TogglePreference mBusBoost;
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
            mStore = PowerPresetStore.get(requireContext());
            final String id = getArguments() == null ? null : getArguments().getString(ARG_ID);
            mPreset = id == null ? null : mStore.byId(id);
            if (mPreset == null) {
                requireActivity().finish();
                setPreferenceScreen(getPreferenceManager()
                        .createPreferenceScreen(requireContext()));
                return;
            }

            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            addOverviewCategory(screen);
            addCpuCategory(screen);
            addGpuSchedulerCategory(screen);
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
            final PowerPreset stored = mStore.byId(mPreset.id);
            if (stored == null) {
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
            category.setKey("power_editor_header");
            category.setTitle(R.string.preset_editor_overview_category);
            category.setIconSpaceReserved(false);
            screen.addPreference(category);

            mOverview = new PresetOverviewPreference(requireContext());
            mOverview.setKey("power_editor_preset_summary");
            category.addPreference(mOverview);
        }

        private void addCpuCategory(PreferenceScreen screen) {
            final PreferenceCategory cpu = new PreferenceCategory(requireContext());
            cpu.setKey("power_editor_cpu");
            cpu.setTitle(R.string.power_cpu_category);
            cpu.setIconSpaceReserved(false);
            screen.addPreference(cpu);

            mSilver = newCapSlider("power_editor_cpu_silver", R.string.power_cpu_silver_title,
                    R.drawable.ic_preset_cpu_silver, Power.SILVER_MIN_MHZ, Power.SILVER_STOCK_MHZ);
            mSilver.setValueChangedListener((preference, value) -> {
                mPreset.silverMhz = value;
                commit();
            });
            cpu.addPreference(mSilver);

            mGold = newCapSlider("power_editor_cpu_gold", R.string.power_cpu_gold_title,
                    R.drawable.ic_preset_cpu_gold, Power.GOLD_MIN_MHZ, Power.GOLD_STOCK_MHZ);
            mGold.setValueChangedListener((preference, value) -> {
                mPreset.goldMhz = value;
                commit();
            });
            cpu.addPreference(mGold);

            mPrime = newCapSlider("power_editor_cpu_prime", R.string.power_cpu_prime_title,
                    R.drawable.ic_preset_cpu_prime, Power.PRIME_MIN_MHZ, Power.PRIME_STOCK_MHZ);
            mPrime.setValueChangedListener((preference, value) -> {
                mPreset.primeMhz = value;
                commit();
            });
            cpu.addPreference(mPrime);
        }

        private void addGpuSchedulerCategory(PreferenceScreen screen) {
            final PreferenceCategory gpuScheduler = new PreferenceCategory(requireContext());
            gpuScheduler.setKey("power_editor_gpu_scheduler");
            gpuScheduler.setTitle(R.string.preset_power_gpu_scheduler_category);
            gpuScheduler.setIconSpaceReserved(false);
            screen.addPreference(gpuScheduler);

            mGovernor = new Preference(requireContext());
            mGovernor.setKey("power_editor_governor");
            mGovernor.setTitle(R.string.power_governor_title);
            mGovernor.setIcon(R.drawable.ic_preset_governor);
            mGovernor.setOnPreferenceClickListener(preference -> {
                showGovernorDialog();
                return true;
            });
            gpuScheduler.addPreference(mGovernor);

            mGpu = new Preference(requireContext());
            mGpu.setKey("power_editor_gpu");
            mGpu.setTitle(R.string.power_gpu_title);
            mGpu.setIcon(R.drawable.ic_preset_gpu);
            mGpu.setOnPreferenceClickListener(preference -> {
                showGpuDialog();
                return true;
            });
            gpuScheduler.addPreference(mGpu);

            /** Keep the GPU clock between short bursts (#130). */
            mGpuIdle = new TogglePreference(requireContext());
            mGpuIdle.setKey("power_editor_gpu_idle");
            mGpuIdle.setTitle(R.string.power_gpu_idle_title);
            mGpuIdle.setSummaryText(getString(R.string.power_gpu_idle_summary));
            mGpuIdle.setIcon(R.drawable.ic_preset_gpu_hold);
            mGpuIdle.setOnToggleRequestedListener((preference, desired) -> {
                mPreset.keepGpuClocks = desired;
                commit();
            });
            gpuScheduler.addPreference(mGpuIdle);

            /** Keep all Gold and Prime cores online via core_ctl/min_cpus (#277). */
            mPinBigCores = new TogglePreference(requireContext());
            mPinBigCores.setKey("power_editor_pin_big_cores");
            mPinBigCores.setTitle(R.string.power_pin_big_cores_title);
            mPinBigCores.setSummaryText(getString(R.string.power_pin_big_cores_summary));
            mPinBigCores.setIcon(R.drawable.ic_preset_pin_cores);
            mPinBigCores.setOnToggleRequestedListener((preference, desired) -> {
                mPreset.pinBigCores = desired;
                commit();
            });
            gpuScheduler.addPreference(mPinBigCores);

            /** Unlock DDR/LLCC bus_dcvs and disable KGSL bus split (#277). */
            mBusBoost = new TogglePreference(requireContext());
            mBusBoost.setKey("power_editor_bus_boost");
            mBusBoost.setTitle(R.string.power_bus_boost_title);
            mBusBoost.setSummaryText(getString(R.string.power_bus_boost_summary));
            mBusBoost.setIcon(R.drawable.ic_preset_bus_boost);
            mBusBoost.setOnToggleRequestedListener((preference, desired) -> {
                mPreset.busBoost = desired;
                commit();
            });
            gpuScheduler.addPreference(mBusBoost);
        }

        private void addActionsCategory(PreferenceScreen screen) {
            final PreferenceCategory actions = new PreferenceCategory(requireContext());
            actions.setKey("power_editor_actions");
            actions.setTitle(R.string.preset_actions_category);
            actions.setIconSpaceReserved(false);
            screen.addPreference(actions);

            mApply = new Preference(requireContext());
            mApply.setKey("power_editor_apply");
            mApply.setTitle(R.string.power_editor_apply_title);
            mApply.setIcon(R.drawable.ic_preset_apply);
            mApply.setOnPreferenceClickListener(preference -> {
                Power.apply(mPreset);
                Toast.makeText(requireContext(), R.string.power_editor_applied,
                        Toast.LENGTH_SHORT).show();
                syncControls();
                return true;
            });
            actions.addPreference(mApply);

            final Preference duplicate = new Preference(requireContext());
            duplicate.setKey("power_editor_duplicate");
            duplicate.setTitle(R.string.duplicate);
            duplicate.setSummary(R.string.power_editor_duplicate_summary);
            duplicate.setIcon(R.drawable.ic_preset_duplicate);
            duplicate.setOnPreferenceClickListener(preference -> {
                final PowerPreset copy = mStore.duplicate(mPreset);
                if (copy == null) {
                    Toast.makeText(requireContext(), R.string.power_preset_limit,
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
                startActivity(PowerPresetEditActivity.intent(requireContext(), copy.id));
                return true;
            });
            actions.addPreference(duplicate);

            if (PowerPresetStore.isStockId(mPreset.id)) {
                final Preference reset = new Preference(requireContext());
                reset.setKey("power_editor_reset");
                reset.setTitle(R.string.power_editor_reset_one_title);
                reset.setSummary(R.string.power_editor_reset_one_summary);
                reset.setIcon(R.drawable.ic_preset_reset);
                reset.setOnPreferenceClickListener(preference -> {
                    if (!mStore.resetPreset(mPreset)) {
                        return true;
                    }
                    final PowerPreset stored = mStore.byId(mPreset.id);
                    if (stored != null) {
                        mPreset = stored;
                    }
                    if (isActive()) {
                        Power.apply(mPreset);
                    }
                    syncControls();
                    return true;
                });
                actions.addPreference(reset);
            }
        }

        private void addManageCategory(PreferenceScreen screen) {
            final PreferenceCategory manage = new PreferenceCategory(requireContext());
            manage.setKey("power_editor_manage");
            manage.setTitle(R.string.preset_manage_category);
            manage.setIconSpaceReserved(false);
            screen.addPreference(manage);

            mIcon = new Preference(requireContext());
            mIcon.setKey("power_editor_icon");
            mIcon.setTitle(R.string.preset_icon_title);
            mIcon.setOnPreferenceClickListener(preference -> {
                Ui.showPresetIconDialog(requireContext(), Ui.effectivePowerIconKey(mPreset), key -> {
                    mPreset.icon = key.equals(Ui.defaultPowerPresetIconKey(mPreset.id)) ? "" : key;
                    commit();
                });
                return true;
            });
            manage.addPreference(mIcon);

            mRename = new Preference(requireContext());
            mRename.setKey("power_editor_rename");
            mRename.setTitle(R.string.rename);
            mRename.setSummary(mPreset.name);
            mRename.setIcon(R.drawable.ic_preset_rename);
            mRename.setOnPreferenceClickListener(preference -> {
                showRenameDialog();
                return true;
            });
            manage.addPreference(mRename);

            final Preference delete = new Preference(requireContext());
            delete.setKey("power_editor_delete");
            delete.setTitle(R.string.delete);
            delete.setSummary(R.string.power_editor_delete_summary);
            delete.setIcon(R.drawable.ic_preset_delete);
            delete.setOnPreferenceClickListener(preference -> {
                confirmDelete();
                return true;
            });
            manage.addPreference(delete);
        }

        private CapSliderPreference newCapSlider(String key, int title, int iconRes,
                int min, int max) {
            final CapSliderPreference slider =
                    new CapSliderPreference(requireContext(), CAP_STEP_MHZ);
            slider.setKey(key);
            slider.setTitle(title);
            slider.setIcon(iconRes);
            slider.setRange(min, max);
            slider.setValueFormat(getString(R.string.power_mhz_format));
            return slider;
        }

        // -----------------------------------------------------------------
        // State
        // -----------------------------------------------------------------

        private boolean isActive() {
            final PowerPreset active = Power.activePreset(mStore);
            return active != null && active.id.equals(mPreset.id);
        }

        /**
         * Saves the edit and, when the preset is the active one, applies it so
         * the daemon and the Power page follow immediately.
         */
        private void commit() {
            mStore.save(mPreset);
            if (isActive()) {
                Power.apply(mPreset);
            }
            syncControls();
        }

        private void syncControls() {
            if (mPreset == null) {
                return;
            }
            final boolean inert = Power.GOV_POWERSAVE.equals(mPreset.governor);
            if (mSilver != null) {
                mSilver.setValue(mPreset.silverMhz);
                mGold.setValue(mPreset.goldMhz);
                mPrime.setValue(mPreset.primeMhz);
                // powersave pins every policy to its lowest step and ignores
                // scaling_max_freq, so the caps cannot do anything (#124).
                mSilver.setEnabled(!inert);
                mGold.setEnabled(!inert);
                mPrime.setEnabled(!inert);
                final CharSequence capSummary = inert
                        ? getString(R.string.power_cpu_powersave_note)
                        : null;
                mSilver.setSummaryText(capSummary);
                mGold.setSummaryText(capSummary);
                mPrime.setSummaryText(capSummary);
            }
            if (mGovernor != null) {
                String summary = getString(R.string.power_governor_summary,
                        Power.sanitizeGovernor(mPreset.governor));
                if (Power.GOV_POWERSAVE.equals(mPreset.governor)) {
                    summary += "\n" + getString(R.string.power_governor_powersave_note);
                } else if (Power.GOV_PERFORMANCE.equals(mPreset.governor)) {
                    summary += "\n" + getString(R.string.power_governor_performance_note);
                }
                mGovernor.setSummary(summary);
            }
            if (mGpu != null) {
                String summary = getString(R.string.power_editor_gpu_summary,
                        mPreset.gpuMhz);
                if (mPreset.gpuMhz > Power.GPU_STOCK_MHZ) {
                    summary += "\n" + getString(R.string.power_gpu_warning_fan);
                }
                mGpu.setSummary(summary);
            }
            if (mGpuIdle != null) {
                mGpuIdle.setChecked(mPreset.keepGpuClocks);
            }
            if (mPinBigCores != null) {
                mPinBigCores.setChecked(mPreset.pinBigCores);
            }
            if (mBusBoost != null) {
                mBusBoost.setChecked(mPreset.busBoost);
            }
            if (mOverview != null) {
                final boolean active = isActive();
                mOverview.setOverview(
                        mPreset.displayName(requireContext()),
                        mPreset.builtin,
                        active,
                        new PresetOverviewPreference.Row(
                                getString(R.string.preset_spec_status),
                                getString(active
                                        ? R.string.preset_badge_active
                                        : R.string.preset_badge_inactive),
                                active),
                        new PresetOverviewPreference.Row(
                                getString(R.string.preset_spec_governor),
                                Power.sanitizeGovernor(mPreset.governor)),
                        new PresetOverviewPreference.Row(
                                getString(R.string.preset_spec_cpu),
                                getString(R.string.preset_power_caps_value,
                                        mPreset.silverMhz, mPreset.goldMhz, mPreset.primeMhz)),
                        new PresetOverviewPreference.Row(
                                getString(R.string.preset_spec_gpu),
                                getString(R.string.preset_power_gpu_value, mPreset.gpuMhz)),
                        new PresetOverviewPreference.Row(
                                getString(R.string.preset_spec_tuning),
                                Ui.powerBoostFlagsSummary(requireContext(), mPreset)));
            }
            if (mIcon != null) {
                mIcon.setIcon(Ui.tintedPresetIcon(requireContext(), Ui.powerPresetIcon(mPreset)));
                mIcon.setSummary(Ui.presetIconLabel(requireContext(),
                        Ui.effectivePowerIconKey(mPreset)));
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
                apply.setSummary(R.string.power_editor_apply_active);
                apply.setEnabled(false);
            } else {
                apply.setSummary(R.string.power_editor_apply_inactive);
                apply.setEnabled(true);
            }
        }

        // -----------------------------------------------------------------
        // Dialogs
        // -----------------------------------------------------------------

        private void showGovernorDialog() {
            if (!isAdded()) {
                return;
            }
            final String[] governors = Power.GOVERNORS;
            final CharSequence[] labels = new CharSequence[governors.length];
            for (int i = 0; i < governors.length; i++) {
                labels[i] = governorLabel(governors[i]);
            }
            int checked = 0;
            for (int i = 0; i < governors.length; i++) {
                if (governors[i].equals(mPreset.governor)) {
                    checked = i;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.power_governor_title)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        dialog.dismiss();
                        mPreset.governor = governors[which];
                        commit();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        /** The governor list, with `performance` added in #156 §6. */
        private CharSequence governorLabel(String governor) {
            switch (governor) {
                case Power.GOV_CONSERVATIVE:
                    return getString(R.string.power_governor_conservative);
                case Power.GOV_POWERSAVE:
                    return getString(R.string.power_governor_powersave);
                case Power.GOV_PERFORMANCE:
                    return getString(R.string.power_governor_performance);
                case Power.GOV_SCHEDUTIL:
                default:
                    return getString(R.string.power_governor_schedutil);
            }
        }

        private void showGpuDialog() {
            if (!isAdded()) {
                return;
            }
            final int[] values = Power.GPU_STEPS;
            final CharSequence[] labels = {
                    getString(R.string.power_gpu_value_305),
                    getString(R.string.power_gpu_value_670),
                    getString(R.string.power_gpu_value_765),
                    getString(R.string.power_gpu_value_850),
                    getString(R.string.power_gpu_value_940),
                    getString(R.string.power_gpu_value_experimental),
            };
            int checked = -1;
            for (int i = 0; i < values.length; i++) {
                if (values[i] == mPreset.gpuMhz) {
                    checked = i;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.power_gpu_title)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        dialog.dismiss();
                        onGpuStepSelected(values[which]);
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        private void onGpuStepSelected(int mhz) {
            if (mhz == Power.GPU_EXPERIMENTAL_MHZ) {
                confirmGpuExperimental(mhz);
                return;
            }
            applyGpuStep(mhz);
        }

        /** 1000 MHz is opt-in and always goes through the thermal warning. */
        private void confirmGpuExperimental(int mhz) {
            if (!isAdded()) {
                return;
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.power_gpu_confirm_title)
                    .setMessage(R.string.power_gpu_confirm_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.power_gpu_confirm_enable,
                            (dialog, which) -> applyGpuStep(mhz))
                    .show();
        }

        /** 940 and 1000 MHz are ordinary preset values since #156 §5. */
        private void applyGpuStep(int mhz) {
            mPreset.gpuMhz = Power.sanitizePresetGpuMhz(mhz);
            commit();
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
                    .setTitle(R.string.power_rename_title)
                    .setView(input)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save, null)
                    .create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> {
                        final String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            input.setError(getString(R.string.power_name_empty));
                            return;
                        }
                        mStore.rename(mPreset, name);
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
                    .setTitle(getString(R.string.power_delete_confirm,
                            mPreset.displayName(requireContext())))
                    .setMessage(R.string.power_delete_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (dialog, which) -> {
                        mStore.delete(mPreset);
                        requireActivity().finish();
                    })
                    .show();
        }
    }

    /**
     * A cap slider whose D-pad step is coarser than its value domain: one MHz
     * per press over a 1500-step slider would be unusable, so left/right move
     * by {@code step} and the touch drag keeps the full range.
     */
    private static final class CapSliderPreference extends SliderPreference {

        private final int mStep;
        private int mMin;
        private int mMax;
        private OnValueChangedListener mListener;

        CapSliderPreference(android.content.Context context, int step) {
            super(context);
            mStep = step;
        }

        @Override
        public void setRange(int min, int max) {
            mMin = min;
            mMax = max;
            super.setRange(min, max);
        }

        @Override
        public void setValueChangedListener(OnValueChangedListener listener) {
            // The base class keeps its listener private and only calls it from
            // the SeekBar, so the D-pad path keeps its own copy.
            super.setValueChangedListener(listener);
            mListener = listener;
        }

        @Override
        public void onBindViewHolder(PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            final View item = holder.itemView;
            item.setOnKeyListener((view, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN || !isEnabled()) {
                    return false;
                }
                final int delta;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    delta = -mStep;
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    delta = mStep;
                } else {
                    return false;
                }
                final int next = Math.max(mMin, Math.min(mMax, getValue() + delta));
                if (next == getValue()) {
                    return true;
                }
                setValue(next);
                if (mListener != null) {
                    mListener.onValueChanged(this, next);
                }
                return true;
            });
        }
    }
}
