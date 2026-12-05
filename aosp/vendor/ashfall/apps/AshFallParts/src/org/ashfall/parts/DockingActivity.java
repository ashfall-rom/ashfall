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

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import org.ashfall.parts.hw.Dock;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;
import org.ashfall.parts.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Docking settings page: display lock/screen-off policy, preset automation on
 * dock/undock, automatic gamepad pointer mode, and docked ring LED policy.
 */
public class DockingActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.docking_title;
    }

    @Override
    protected Fragment createFragment() {
        return new DockingFragment();
    }

    public static class DockingFragment extends PreferenceFragmentCompat {

        private static final String[] DISPLAY_MODE_VALUES = {
                Dock.MODE_DEFAULT,
                Dock.MODE_KEEP_EXTERNAL_ON,
                Dock.MODE_EXTERNAL_ONLY,
        };
        private static final String[] AUDIO_OUTPUT_VALUES = {
                Dock.AUDIO_AUTO,
                Dock.AUDIO_EXTERNAL,
                Dock.AUDIO_DEVICE,
        };

        private Preference mDisplayModeRow;
        private Preference mAudioOutputRow;
        private Preference mDockFanRow;
        private Preference mUndockFanRow;
        private Preference mDockPowerRow;
        private Preference mUndockPowerRow;
        private SwitchPreferenceCompat mAutoPointer;
        private SwitchPreferenceCompat mInternalGamepad;
        private SwitchPreferenceCompat mLedOff;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            final PreferenceCategory displayCat = new PreferenceCategory(requireContext());
            displayCat.setTitle(R.string.docking_category_display);
            screen.addPreference(displayCat);

            mDisplayModeRow = new Preference(requireContext());
            mDisplayModeRow.setKey("docking_display_mode");
            mDisplayModeRow.setTitle(R.string.docking_display_mode_title);
            mDisplayModeRow.setOnPreferenceClickListener(pref -> {
                showDisplayModeDialog();
                return true;
            });
            displayCat.addPreference(mDisplayModeRow);

            mAudioOutputRow = new Preference(requireContext());
            mAudioOutputRow.setKey("docking_audio_output");
            mAudioOutputRow.setTitle(R.string.docking_audio_title);
            mAudioOutputRow.setOnPreferenceClickListener(pref -> {
                showAudioOutputDialog();
                return true;
            });
            displayCat.addPreference(mAudioOutputRow);

            final PreferenceCategory presetsCat = new PreferenceCategory(requireContext());
            presetsCat.setTitle(R.string.docking_category_presets);
            screen.addPreference(presetsCat);

            mDockFanRow = new Preference(requireContext());
            mDockFanRow.setKey("docking_dock_fan");
            mDockFanRow.setTitle(R.string.docking_fan_dock_title);
            mDockFanRow.setOnPreferenceClickListener(pref -> {
                showFanPresetDialog(false);
                return true;
            });
            presetsCat.addPreference(mDockFanRow);

            mUndockFanRow = new Preference(requireContext());
            mUndockFanRow.setKey("docking_undock_fan");
            mUndockFanRow.setTitle(R.string.docking_fan_undock_title);
            mUndockFanRow.setOnPreferenceClickListener(pref -> {
                showFanPresetDialog(true);
                return true;
            });
            presetsCat.addPreference(mUndockFanRow);

            mDockPowerRow = new Preference(requireContext());
            mDockPowerRow.setKey("docking_dock_power");
            mDockPowerRow.setTitle(R.string.docking_power_dock_title);
            mDockPowerRow.setOnPreferenceClickListener(pref -> {
                showPowerPresetDialog(false);
                return true;
            });
            presetsCat.addPreference(mDockPowerRow);

            mUndockPowerRow = new Preference(requireContext());
            mUndockPowerRow.setKey("docking_undock_power");
            mUndockPowerRow.setTitle(R.string.docking_power_undock_title);
            mUndockPowerRow.setOnPreferenceClickListener(pref -> {
                showPowerPresetDialog(true);
                return true;
            });
            presetsCat.addPreference(mUndockPowerRow);

            final PreferenceCategory accessoriesCat = new PreferenceCategory(requireContext());
            accessoriesCat.setTitle(R.string.docking_category_accessories);
            screen.addPreference(accessoriesCat);

            mAutoPointer = new SwitchPreferenceCompat(requireContext());
            mAutoPointer.setKey("docking_auto_pointer");
            mAutoPointer.setTitle(R.string.docking_auto_pointer_title);
            mAutoPointer.setSummary(R.string.docking_auto_pointer_summary);
            mAutoPointer.setOnPreferenceChangeListener((pref, newValue) -> {
                Dock.setAutoPointer(Boolean.TRUE.equals(newValue));
                DockController.onSettingsChanged(requireContext());
                return true;
            });
            accessoriesCat.addPreference(mAutoPointer);

            mInternalGamepad = new SwitchPreferenceCompat(requireContext());
            mInternalGamepad.setKey("docking_internal_gamepad");
            mInternalGamepad.setTitle(R.string.docking_internal_gamepad_title);
            mInternalGamepad.setSummary(R.string.docking_internal_gamepad_summary);
            mInternalGamepad.setOnPreferenceChangeListener((pref, newValue) -> {
                Dock.setInternalGamepad(Boolean.TRUE.equals(newValue));
                return true;
            });
            accessoriesCat.addPreference(mInternalGamepad);

            mLedOff = new SwitchPreferenceCompat(requireContext());
            mLedOff.setKey("docking_led_off");
            mLedOff.setTitle(R.string.docking_led_off_title);
            mLedOff.setSummary(R.string.docking_led_off_summary);
            mLedOff.setOnPreferenceChangeListener((pref, newValue) -> {
                Dock.setLedOff(Boolean.TRUE.equals(newValue));
                DockController.onSettingsChanged(requireContext());
                return true;
            });
            accessoriesCat.addPreference(mLedOff);

            setPreferenceScreen(screen);
            refresh();
        }

        @Override
        public void onResume() {
            super.onResume();
            refresh();
        }

        private void refresh() {
            final String mode = Dock.displayMode();
            mDisplayModeRow.setSummary(displayModeSummary(mode));
            mAudioOutputRow.setSummary(audioOutputSummary(Dock.audioOutput()));

            mDockFanRow.setSummary(fanPresetLabel(Prefs.dockFanPreset(requireContext()), false));
            mUndockFanRow.setSummary(fanPresetLabel(Prefs.undockFanPreset(requireContext()), true));

            mDockPowerRow.setSummary(powerPresetLabel(
                    Prefs.dockPowerPreset(requireContext()), false));
            mUndockPowerRow.setSummary(powerPresetLabel(
                    Prefs.undockPowerPreset(requireContext()), true));

            mAutoPointer.setChecked(Dock.autoPointer());
            mInternalGamepad.setChecked(Dock.internalGamepad());
            mLedOff.setChecked(Dock.ledOff());
        }

        private String audioOutputSummary(String mode) {
            if (Dock.AUDIO_EXTERNAL.equals(mode)) {
                return getString(R.string.docking_audio_external_title);
            }
            if (Dock.AUDIO_DEVICE.equals(mode)) {
                return getString(R.string.docking_audio_device_title);
            }
            return getString(R.string.docking_audio_auto_title);
        }

        private void showAudioOutputDialog() {
            final String[] labels = {
                    getString(R.string.docking_audio_auto_title),
                    getString(R.string.docking_audio_external_title),
                    getString(R.string.docking_audio_device_title),
            };
            final String current = Dock.audioOutput();
            int checked = 0;
            for (int i = 0; i < AUDIO_OUTPUT_VALUES.length; i++) {
                if (AUDIO_OUTPUT_VALUES[i].equals(current)) {
                    checked = i;
                    break;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.docking_audio_title)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        Dock.setAudioOutput(AUDIO_OUTPUT_VALUES[which]);
                        DockController.onSettingsChanged(requireContext());
                        refresh();
                        dialog.dismiss();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private String displayModeSummary(String mode) {
            return DockSummary.modeTitle(requireContext(), mode);
        }

        private void showDisplayModeDialog() {
            final String[] labels = {
                    getString(R.string.docking_mode_default_choice),
                    getString(R.string.docking_mode_keep_external_choice),
                    getString(R.string.docking_mode_external_only_choice),
            };
            final String current = Dock.displayMode();
            int checked = 0;
            for (int i = 0; i < DISPLAY_MODE_VALUES.length; i++) {
                if (DISPLAY_MODE_VALUES[i].equals(current)) {
                    checked = i;
                    break;
                }
            }
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.docking_display_mode_title)
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        Dock.setDisplayMode(DISPLAY_MODE_VALUES[which]);
                        DockController.onSettingsChanged(requireContext());
                        refresh();
                        dialog.dismiss();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void showFanPresetDialog(boolean forUndock) {
            final List<String> ids = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            ids.add(Dock.PRESET_UNCHANGED);
            labels.add(getString(R.string.docking_preset_unchanged));
            if (forUndock) {
                ids.add(Dock.PRESET_LAST_USED);
                labels.add(getString(R.string.docking_preset_last_used));
            }
            final PresetStore store = PresetStore.get(requireContext());
            for (Preset preset : store.all()) {
                ids.add(preset.id);
                labels.add(Ui.presetName(requireContext(), preset));
            }
            final String current = forUndock
                    ? Prefs.undockFanPreset(requireContext())
                    : Prefs.dockFanPreset(requireContext());
            final int checked = Math.max(0, ids.indexOf(current));
            new AlertDialog.Builder(requireContext())
                    .setTitle(forUndock
                            ? R.string.docking_fan_undock_title
                            : R.string.docking_fan_dock_title)
                    .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dialog, which) -> {
                        final String selected = ids.get(which);
                        if (forUndock) {
                            Prefs.setUndockFanPreset(requireContext(), selected);
                        } else {
                            Prefs.setDockFanPreset(requireContext(), selected);
                        }
                        refresh();
                        dialog.dismiss();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void showPowerPresetDialog(boolean forUndock) {
            final List<String> ids = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            ids.add(Dock.PRESET_UNCHANGED);
            labels.add(getString(R.string.docking_preset_unchanged));
            if (forUndock) {
                ids.add(Dock.PRESET_LAST_USED);
                labels.add(getString(R.string.docking_preset_last_used));
            }
            final PowerPresetStore store = PowerPresetStore.get(requireContext());
            for (PowerPreset preset : store.all()) {
                ids.add(preset.id);
                labels.add(preset.displayName(requireContext()));
            }
            final String current = forUndock
                    ? Prefs.undockPowerPreset(requireContext())
                    : Prefs.dockPowerPreset(requireContext());
            final int checked = Math.max(0, ids.indexOf(current));
            new AlertDialog.Builder(requireContext())
                    .setTitle(forUndock
                            ? R.string.docking_power_undock_title
                            : R.string.docking_power_dock_title)
                    .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dialog, which) -> {
                        final String selected = ids.get(which);
                        if (forUndock) {
                            Prefs.setUndockPowerPreset(requireContext(), selected);
                        } else {
                            Prefs.setDockPowerPreset(requireContext(), selected);
                        }
                        refresh();
                        dialog.dismiss();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private String fanPresetLabel(String id, boolean forUndock) {
            if (forUndock && Dock.PRESET_LAST_USED.equals(id)) {
                return getString(R.string.docking_preset_last_used);
            }
            if (id == null || id.isEmpty()) {
                return getString(R.string.docking_preset_unchanged);
            }
            final Preset preset = PresetStore.get(requireContext()).byId(id);
            return preset != null
                    ? Ui.presetName(requireContext(), preset)
                    : getString(R.string.docking_preset_unchanged);
        }

        private String powerPresetLabel(String id, boolean forUndock) {
            if (forUndock && Dock.PRESET_LAST_USED.equals(id)) {
                return getString(R.string.docking_preset_last_used);
            }
            if (id == null || id.isEmpty()) {
                return getString(R.string.docking_preset_unchanged);
            }
            final PowerPreset preset = PowerPresetStore.get(requireContext()).byId(id);
            return preset != null
                    ? preset.displayName(requireContext())
                    : getString(R.string.docking_preset_unchanged);
        }
    }
}
