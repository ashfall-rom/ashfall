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
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.Toast;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.ashfall.parts.hw.Pad;
import org.ashfall.parts.ipc.CalClient;
import org.ashfall.parts.ipc.CalData;
import org.ashfall.parts.ipc.FusionClient;
import org.ashfall.parts.ui.MainSwitchPreference;
import org.ashfall.parts.ui.SliderPreference;
import org.ashfall.parts.ui.Ui;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Controller page: fusion, tester, calibration wizard and deadzones.
 *
 * <p>The Fusion category is the gamepad menu the user asked for (#138): the
 * main switch writes {@code persist.ashfall.pad.fusion}, the connected-pad rows
 * come from {@code FUSION STATUS} on the control socket, and every layout or
 * custom-mapping change is persisted in {@code persist.ashfall.pad.layouts} /
 * {@code .remap} and then applied with the matching socket command.  No shell,
 * no root, no {@code dumpsys}.
 */
public class ControllerActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.controller_title;
    }

    @Override
    protected Fragment createFragment() {
        return new ControllerFragment();
    }

    public static class ControllerFragment extends PreferenceFragmentCompat {

        /** The daemon reports hotplug by itself; this only refreshes the list. */
        private static final long FUSION_TICK_MS = 3000;

        private Preference mCalibrationRow;
        private MainSwitchPreference mFusionSwitch;
        private SwitchPreferenceCompat mSeparateBuiltin;
        private PreferenceCategory mFusionPads;
        private Preference mClearSlots;
        private Preference mFusionState;
        private Preference mTriggerMode;
        private Preference mActionHomeShort;
        private Preference mActionHomeLong;
        private Preference mActionBackShort;
        private Preference mActionBackLong;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private volatile boolean mResumed;
        private volatile boolean mFusionFetching;
        private FusionClient.Status mLastStatus;
        /** The rendered pad list, so a tick never rebuilds an unchanged list. */
        private String mPadSignature = "";

        private final Runnable mFusionTick = new Runnable() {
            @Override
            public void run() {
                refreshFusion();
                mHandler.postDelayed(this, FUSION_TICK_MS);
            }
        };

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(
                    requireContext());

            buildFusionCategory(screen);

            final PreferenceCategory tools = new PreferenceCategory(requireContext());
            tools.setTitle(R.string.controller_title);
            screen.addPreference(tools);

            final Preference tester = new Preference(requireContext());
            tester.setKey("controller_tester");
            tester.setTitle(R.string.controller_tester_title);
            tester.setSummary(R.string.controller_tester_summary_v2);
            tester.setIcon(R.drawable.ic_gamepad);
            tester.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), TesterActivity.class));
                return true;
            });
            tools.addPreference(tester);

            mCalibrationRow = new Preference(requireContext());
            mCalibrationRow.setKey("controller_calibration");
            mCalibrationRow.setTitle(R.string.controller_calibration_title);
            mCalibrationRow.setIcon(R.drawable.ic_gamepad);
            mCalibrationRow.setOnPreferenceClickListener(preference -> {
                startActivity(new Intent(requireContext(), CalibrationActivity.class));
                return true;
            });
            tools.addPreference(mCalibrationRow);

            final Preference reset = new Preference(requireContext());
            reset.setKey("controller_reset");
            reset.setTitle(R.string.controller_reset_cal_title);
            reset.setSummary(R.string.controller_reset_cal_summary);
            reset.setOnPreferenceClickListener(preference -> {
                confirmReset();
                return true;
            });
            tools.addPreference(reset);

            buildTriggersCategory(screen);

            final PreferenceCategory deadzones = new PreferenceCategory(requireContext());
            deadzones.setTitle(R.string.controller_deadzone_category);
            screen.addPreference(deadzones);

            final SliderPreference inner = new SliderPreference(requireContext());
            inner.setKey("deadzone_inner");
            inner.setTitle(R.string.controller_deadzone_inner);
            inner.setRange(0, Pad.MAX_INNER);
            inner.setValue(Pad.inner());
            inner.setValueFormat(getString(R.string.percent_value_format));
            inner.setValueChangedListener((preference, value) -> {
                Pad.setInner(value);
                preference.setSummaryText(getString(
                        R.string.controller_deadzone_inner_summary, value));
            });
            inner.setSummaryText(getString(R.string.controller_deadzone_inner_summary,
                    Pad.inner()));
            deadzones.addPreference(inner);

            final SliderPreference outer = new SliderPreference(requireContext());
            outer.setKey("deadzone_outer");
            outer.setTitle(R.string.controller_deadzone_outer);
            outer.setRange(0, Pad.MAX_OUTER);
            outer.setValue(Pad.outer());
            outer.setValueFormat(getString(R.string.percent_value_format));
            outer.setValueChangedListener((preference, value) -> {
                Pad.setOuter(value);
                preference.setSummaryText(getString(
                        R.string.controller_deadzone_outer_summary, value));
            });
            outer.setSummaryText(getString(R.string.controller_deadzone_outer_summary,
                    Pad.outer()));
            deadzones.addPreference(outer);

            final SliderPreference trigger = new SliderPreference(requireContext());
            trigger.setKey("deadzone_trigger");
            trigger.setTitle(R.string.controller_deadzone_trigger);
            trigger.setRange(0, Pad.MAX_TRIGGER);
            trigger.setValue(Pad.trigger());
            trigger.setValueFormat(getString(R.string.percent_value_format));
            trigger.setValueChangedListener((preference, value) -> {
                Pad.setTrigger(value);
                preference.setSummaryText(getString(
                        R.string.controller_deadzone_trigger_summary, value));
            });
            trigger.setSummaryText(getString(R.string.controller_deadzone_trigger_summary,
                    Pad.trigger()));
            deadzones.addPreference(trigger);

            buildActionButtonsCategory(screen);
            buildVibrationCategory(screen);

            final Preference footer = new Preference(requireContext());
            footer.setKey("controller_footer");
            footer.setSelectable(false);
            footer.setSummary(R.string.controller_footer_v2);
            screen.addPreference(footer);

            setPreferenceScreen(screen);
        }

        private void buildFusionCategory(PreferenceScreen screen) {
            final PreferenceCategory fusion = new PreferenceCategory(requireContext());
            fusion.setTitle(R.string.fusion_category_title);
            screen.addPreference(fusion);

            mFusionSwitch = new MainSwitchPreference(requireContext());
            mFusionSwitch.setKey("fusion_switch");
            mFusionSwitch.setTitle(R.string.fusion_switch_title);
            mFusionSwitch.setSummary(R.string.fusion_switch_summary);
            mFusionSwitch.setChecked(FusionClient.isOn());
            mFusionSwitch.setCheckedChangeListener(
                    (preference, checked) -> setFusion(checked));
            fusion.addPreference(mFusionSwitch);

            mSeparateBuiltin = new SwitchPreferenceCompat(requireContext());
            mSeparateBuiltin.setKey("fusion_separate_builtin");
            mSeparateBuiltin.setTitle(R.string.fusion_separate_title);
            mSeparateBuiltin.setSummary(R.string.fusion_separate_summary);
            mSeparateBuiltin.setIconSpaceReserved(false);
            mSeparateBuiltin.setChecked(FusionClient.isSeparateBuiltin());
            mSeparateBuiltin.setEnabled(FusionClient.isOn());
            mSeparateBuiltin.setOnPreferenceChangeListener((preference, newValue) -> {
                final boolean sep = Boolean.TRUE.equals(newValue);
                FusionClient.setSeparateBuiltin(sep);
                sendFusion("FUSION SEPARATE " + (sep ? "1" : "0"), 0);
                return true;
            });
            fusion.addPreference(mSeparateBuiltin);

            mFusionPads = new PreferenceCategory(requireContext());
            mFusionPads.setTitle(R.string.fusion_pads_title);
            fusion.addPreference(mFusionPads);

            final Preference rescan = new Preference(requireContext());
            rescan.setKey("fusion_rescan");
            rescan.setTitle(R.string.fusion_rescan_title);
            rescan.setSummary(R.string.fusion_rescan_summary);
            rescan.setOnPreferenceClickListener(preference -> {
                sendFusion("FUSION RESCAN", R.string.fusion_rescan_done);
                return true;
            });
            fusion.addPreference(rescan);

            mClearSlots = new Preference(requireContext());
            mClearSlots.setKey("fusion_clear_slots");
            mClearSlots.setTitle(R.string.fusion_clear_slots_title);
            mClearSlots.setIconSpaceReserved(false);
            mClearSlots.setVisible(false);
            mClearSlots.setOnPreferenceClickListener(preference -> {
                sendFusion("FUSION CLEAR_SLOTS", R.string.fusion_clear_slots_done);
                return true;
            });
            fusion.addPreference(mClearSlots);

            mFusionState = new Preference(requireContext());
            mFusionState.setKey("fusion_state");
            mFusionState.setTitle(R.string.fusion_state_title);
            mFusionState.setSelectable(false);
            mFusionState.setSummary(FusionClient.stateText(requireContext(), null));
            fusion.addPreference(mFusionState);

            final Preference fusionFooter = new Preference(requireContext());
            fusionFooter.setKey("fusion_footer");
            fusionFooter.setSelectable(false);
            fusionFooter.setSummary(R.string.fusion_footer);
            fusion.addPreference(fusionFooter);

            showPads(null);
        }

        @Override
        public void onViewCreated(View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            final RecyclerView list = getListView();
            if (list == null) {
                return;
            }
            final RecyclerView.LayoutManager manager = list.getLayoutManager();
            if (manager instanceof LinearLayoutManager) {
                final LinearLayoutManager linear = (LinearLayoutManager) manager;
                list.setLayoutManager(new LinearLayoutManager(list.getContext(),
                        linear.getOrientation(), linear.getReverseLayout()) {
                    @Override
                    protected int getExtraLayoutSpace(RecyclerView.State state) {
                        return Math.max(super.getExtraLayoutSpace(state), getHeight());
                    }
                });
            }
        }

        @Override
        public void onResume() {
            super.onResume();
            mResumed = true;
            refreshCalibration();
            refreshTriggerMode();
            mHandler.removeCallbacks(mFusionTick);
            mHandler.post(mFusionTick);
        }

        @Override
        public void onPause() {
            super.onPause();
            mResumed = false;
            mHandler.removeCallbacks(mFusionTick);
        }

        private void setFusion(boolean on) {
            // The property is the setting; FUSION ON/OFF applies it without
            // waiting for the daemon's next property read.
            FusionClient.setOn(on);
            if (mSeparateBuiltin != null) {
                mSeparateBuiltin.setEnabled(on);
            }
            sendFusion(on ? "FUSION ON" : "FUSION OFF", 0);
            mFusionState.setSummary(FusionClient.stateText(requireContext(),
                    FusionClient.cache()));
        }

        private void refreshFusion() {
            if (mFusionFetching || mFusionSwitch == null) {
                return;
            }
            mFusionFetching = true;
            mFusionSwitch.setChecked(FusionClient.isOn());
            if (mSeparateBuiltin != null) {
                mSeparateBuiltin.setEnabled(FusionClient.isOn());
                mSeparateBuiltin.setChecked(FusionClient.isSeparateBuiltin());
            }
            new Thread(() -> {
                final FusionClient.Status status = FusionClient.query();
                mHandler.post(() -> {
                    mFusionFetching = false;
                    if (!mResumed || mFusionState == null) {
                        return;
                    }
                    mLastStatus = status;
                    mFusionSwitch.setChecked(FusionClient.isOn());
                    if (mSeparateBuiltin != null) {
                        mSeparateBuiltin.setEnabled(FusionClient.isOn());
                        mSeparateBuiltin.setChecked(FusionClient.isSeparateBuiltin());
                    }
                    if (mClearSlots != null) {
                        final boolean showClear = FusionClient.isOn()
                                && status != null && status.available
                                && status.hasWarmIdleSlots();
                        mClearSlots.setVisible(showClear);
                        if (showClear) {
                            mClearSlots.setSummary(getString(
                                    R.string.fusion_clear_slots_summary,
                                    status.warmIdleSlotsLabel()));
                        }
                    }
                    mFusionState.setSummary(FusionClient.stateText(requireContext(), status));
                    showPads(status);
                });
            }, "ashfall-fusion-status").start();
        }

        /** Rebuilds the connected-pad rows, but only when the list changed. */
        private void showPads(FusionClient.Status status) {
            if (mFusionPads == null) {
                return;
            }
            final boolean available = status != null && status.available;
            final boolean fusionOn = FusionClient.isOn();
            final List<FusionClient.Pad> pads = available
                    ? status.pads : Collections.emptyList();
            final StringBuilder signature = new StringBuilder(available ? "ok" : "down");
            signature.append('|').append(fusionOn);
            if (available) {
                signature.append('|').append(status.fusion)
                        .append('|').append(status.separateBuiltin);
                for (int s : status.slotStates) {
                    signature.append(',').append(s);
                }
            }
            for (FusionClient.Pad pad : pads) {
                signature.append('|').append(pad.key).append(':')
                        .append(pad.layout).append(':')
                        .append(pad.slot).append(':').append(pad.pinned)
                        .append(':').append(pad.remap).append(':').append(pad.name);
            }
            if (signature.toString().equals(mPadSignature)) {
                return;
            }
            mPadSignature = signature.toString();

            mFusionPads.removeAll();
            if (pads.isEmpty()) {
                final Preference none = new Preference(requireContext());
                none.setKey("fusion_pads_none");
                none.setSelectable(false);
                int resId = FusionClient.padListMessage(status, fusionOn);
                none.setSummary(resId);
                mFusionPads.addPreference(none);
                return;
            }
            for (FusionClient.Pad pad : pads) {
                final Preference row = new Preference(requireContext());
                row.setKey("fusion_pad_" + pad.key);
                row.setTitle(pad.name);
                row.setIcon(R.drawable.ic_gamepad);
                final String modeName = FusionClient.modeName(requireContext(), pad.layout);
                row.setSummary(getString(pad.pinned
                                ? R.string.fusion_pad_slot_pinned_summary
                                : R.string.fusion_pad_slot_summary,
                        pad.slot, modeName));
                row.setOnPreferenceClickListener(preference -> {
                    showPadOptionsDialog(pad);
                    return true;
                });
                mFusionPads.addPreference(row);
            }
        }

        private void showPadOptionsDialog(FusionClient.Pad pad) {
            final String slotLabel = pad.pinned
                    ? "P" + pad.slot + " (" + getString(R.string.fusion_slot_title) + ")"
                    : "P" + pad.slot + " (" + getString(R.string.fusion_slot_auto) + ")";
            final String modeLabel = FusionClient.modeName(requireContext(), pad.layout);
            final String[] items = {
                    getString(R.string.fusion_slot_option, slotLabel),
                    getString(R.string.fusion_layout_option, modeLabel),
            };
            new AlertDialog.Builder(requireContext())
                    .setTitle(pad.name)
                    .setItems(items, (d, which) -> {
                        if (which == 0) {
                            showSlotDialog(pad);
                        } else {
                            showLayoutDialog(pad);
                        }
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        private void showSlotDialog(FusionClient.Pad pad) {
            final String[] labels = {
                    getString(R.string.fusion_slot_auto),
                    getString(R.string.fusion_slot_p1),
                    getString(R.string.fusion_slot_p2),
                    getString(R.string.fusion_slot_p3),
                    getString(R.string.fusion_slot_p4),
            };
            final int checked = pad.pinned ? pad.slot : 0;
            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.fusion_slot_title)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        d.dismiss();
                        sendFusion("FUSION SLOT " + pad.key + " " + which,
                                R.string.fusion_slot_saved);
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            showClippedListDialog(dialog);
        }

        /** Default / Xbox / Nintendo / swap A-B / swap X-Y / Custom. */
        private void showLayoutDialog(FusionClient.Pad pad) {
            final String[] labels = new String[FusionClient.MODES.length];
            for (int i = 0; i < labels.length; i++) {
                labels[i] = getString(FusionClient.MODE_LABELS[i]);
            }
            // The daemon's reply is the truth; the property only covers the
            // moment before the first status arrives.
            final String current = pad.layout != null
                    ? pad.layout : FusionClient.layoutFor(pad.key);
            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(pad.name)
                    .setSingleChoiceItems(labels, FusionClient.modeIndex(current),
                            (d, which) -> {
                                d.dismiss();
                                applyLayout(pad, FusionClient.MODES[which]);
                            })
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            showClippedListDialog(dialog);
        }

        private void applyLayout(FusionClient.Pad pad, String mode) {
            if (FusionClient.MODE_CUSTOM.equals(mode)) {
                // v1: the raw from->to code list (record-a-button is a
                // follow-up, docs/phase6.md §9.7).  Saving the map is what
                // makes the pad Custom, so cancelling changes nothing.
                showRemapDialog(pad);
            } else {
                FusionClient.setLayoutFor(pad.key, mode);
                sendFusion("FUSION LAYOUT " + pad.key + " " + mode,
                        R.string.fusion_layout_saved);
            }
            refreshFusion();
        }

        private void showRemapDialog(FusionClient.Pad pad) {
            final EditText input = new EditText(requireContext());
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setHint(R.string.fusion_remap_hint);
            input.setText(FusionClient.remapFor(mLastStatus, pad.key));
            input.setSelection(input.getText().length());

            final FrameLayout container = new FrameLayout(requireContext());
            final int padding = Ui.dp(requireContext(), 20);
            container.setPadding(padding, Ui.dp(requireContext(), 8), padding, 0);
            container.addView(input, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.fusion_remap_title)
                    .setMessage(R.string.fusion_remap_body)
                    .setView(container)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save, null)
                    .create();
            // An invalid list must keep the field and the dialog: the built-in
            // positive button would dismiss and silently drop the edit.
            dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> {
                        final String map = input.getText().toString().trim();
                        if (!map.isEmpty() && !FusionClient.isValidMap(map)) {
                            Toast.makeText(requireContext(), R.string.fusion_remap_invalid,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        dialog.dismiss();
                        saveRemap(pad, map);
                    }));
            dialog.show();
        }

        private void saveRemap(FusionClient.Pad pad, String text) {
            final String map = text == null ? "" : text.trim();
            FusionClient.setRemapFor(pad.key, map);
            FusionClient.setLayoutFor(pad.key, FusionClient.MODE_CUSTOM);
            if (map.isEmpty()) {
                Toast.makeText(requireContext(), R.string.fusion_remap_empty,
                        Toast.LENGTH_LONG).show();
                sendFusion("FUSION LAYOUT " + pad.key + " " + FusionClient.MODE_CUSTOM, 0);
            } else {
                sendFusion("FUSION REMAP " + pad.key + " " + map,
                        R.string.fusion_remap_saved);
            }
            refreshFusion();
        }

        /** One write command; a daemon that is gone is not an error path. */
        private void sendFusion(String command, int doneMessage) {
            new Thread(() -> {
                String error = null;
                FusionClient client = null;
                try {
                    client = FusionClient.open();
                    client.command(command);
                } catch (Exception e) {
                    error = e.getMessage();
                } finally {
                    FusionClient.closeQuietly(client);
                }
                final boolean failed = error != null;
                mHandler.post(() -> {
                    if (!mResumed || getContext() == null) {
                        return;
                    }
                    if (failed) {
                        Toast.makeText(requireContext(), R.string.not_connected,
                                Toast.LENGTH_SHORT).show();
                    } else if (doneMessage != 0) {
                        Toast.makeText(requireContext(), doneMessage,
                                Toast.LENGTH_SHORT).show();
                    }
                    refreshFusion();
                });
            }, "ashfall-fusion-command").start();
        }

        private void refreshCalibration() {
            mCalibrationRow.setSummary(R.string.controller_calibration_missing);
            new Thread(() -> {
                String source = null;
                CalClient client = null;
                try {
                    client = CalClient.open();
                    final CalData data = client.getCal();
                    source = data.source();
                } catch (Exception ignored) {
                    // Reported below.
                } finally {
                    CalClient.closeQuietly(client);
                }
                final String result = source;
                mHandler.post(() -> {
                    if (!mResumed || mCalibrationRow == null) {
                        return;
                    }
                    mCalibrationRow.setSummary(result == null
                            ? getString(R.string.controller_calibration_missing)
                            : getString(R.string.controller_calibration_summary,
                                    Ui.calibrationSourceName(requireContext(), result)));
                });
            }, "ashfall-cal-source").start();
        }

        private void confirmReset() {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.controller_reset_cal_title)
                    .setMessage(R.string.controller_reset_cal_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.reset, (dialog, which) -> reset())
                    .show();
        }

        private void reset() {
            new Thread(() -> {
                String error = null;
                CalClient client = null;
                try {
                    client = CalClient.open();
                    client.reset();
                } catch (Exception e) {
                    error = e.getMessage();
                } finally {
                    CalClient.closeQuietly(client);
                }
                final String message = error;
                mHandler.post(() -> {
                    if (getContext() == null) {
                        return;
                    }
                    Toast.makeText(requireContext(), message == null
                            ? R.string.controller_cal_reset_done
                            : R.string.not_connected, Toast.LENGTH_SHORT).show();
                    refreshCalibration();
                });
            }, "ashfall-cal-reset").start();
        }

        // ---- L2/R2 trigger behavior (analog / digital / both) --------------

        private static final String[] TRIGGER_MODES = {
                Pad.TRIGGER_ANALOG, Pad.TRIGGER_DIGITAL, Pad.TRIGGER_BOTH,
        };

        private static final int[] TRIGGER_MODE_LABELS = {
                R.string.controller_trigger_mode_analog,
                R.string.controller_trigger_mode_digital,
                R.string.controller_trigger_mode_both,
        };

        private static final int[] TRIGGER_MODE_SUMMARIES = {
                R.string.controller_trigger_mode_analog_summary,
                R.string.controller_trigger_mode_digital_summary,
                R.string.controller_trigger_mode_both_summary,
        };

        private void buildTriggersCategory(PreferenceScreen screen) {
            final PreferenceCategory triggers = new PreferenceCategory(requireContext());
            triggers.setTitle(R.string.controller_triggers_category);
            screen.addPreference(triggers);

            mTriggerMode = new Preference(requireContext());
            mTriggerMode.setKey("controller_trigger_mode");
            mTriggerMode.setTitle(R.string.controller_trigger_mode_title);
            mTriggerMode.setIconSpaceReserved(false);
            mTriggerMode.setOnPreferenceClickListener(preference -> {
                showTriggerModeDialog();
                return true;
            });
            triggers.addPreference(mTriggerMode);
            refreshTriggerMode();
        }

        private void refreshTriggerMode() {
            if (mTriggerMode == null) {
                return;
            }
            final String mode = Pad.triggerMode();
            int index = 0;
            for (int i = 0; i < TRIGGER_MODES.length; i++) {
                if (TRIGGER_MODES[i].equals(mode)) {
                    index = i;
                    break;
                }
            }
            mTriggerMode.setSummary(TRIGGER_MODE_SUMMARIES[index]);
        }

        private void showTriggerModeDialog() {
            final String current = Pad.triggerMode();
            final CharSequence[] labels = new CharSequence[TRIGGER_MODES.length];
            int checked = 0;
            for (int i = 0; i < TRIGGER_MODES.length; i++) {
                labels[i] = getString(TRIGGER_MODE_LABELS[i]);
                if (TRIGGER_MODES[i].equals(current)) {
                    checked = i;
                }
            }
            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.controller_trigger_mode_title)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        d.dismiss();
                        Pad.setTriggerMode(TRIGGER_MODES[which]);
                        refreshTriggerMode();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            showClippedListDialog(dialog);
        }

        // ---- Action button remapping --------------------------------------

        private static final String MCU_INTERNAL_KEY = "2020:3001:mcu";

        private static final String[] ACTION_VALUES = {
                "NONE", "HOME", "BACK", "LAUNCHER_SWITCHER", "RECENTS", "MENU",
                "SCREENSHOT", "PLAY_PAUSE", "VOL_UP", "VOL_DOWN", "MUTE",
                "SEARCH", "ASSIST", "PAD_MODE", "PAD_START", "PAD_SELECT",
                "PAD_L3", "PAD_R3",
        };

        private static final int[] ACTION_LABELS = {
                R.string.action_none,
                R.string.action_home,
                R.string.action_back,
                R.string.action_launcher_switcher,
                R.string.action_recents,
                R.string.action_menu,
                R.string.action_screenshot,
                R.string.action_play_pause,
                R.string.action_vol_up,
                R.string.action_vol_down,
                R.string.action_mute,
                R.string.action_search,
                R.string.action_assist,
                R.string.action_pad_mode,
                R.string.action_pad_start,
                R.string.action_pad_select,
                R.string.action_pad_l3,
                R.string.action_pad_r3,
        };

        private void buildActionButtonsCategory(PreferenceScreen screen) {
            final PreferenceCategory actions = new PreferenceCategory(requireContext());
            actions.setTitle(R.string.controller_actions_category);
            screen.addPreference(actions);

            mActionHomeShort = newActionRow(actions, "btn_home_short",
                    R.string.controller_btn_home_short, Pad.BTN_HOME, Pad.DEFAULT_HOME);
            mActionHomeLong = newActionRow(actions, "btn_home_long",
                    R.string.controller_btn_home_long, Pad.BTN_HOME_LONG, Pad.DEFAULT_HOME_LONG);
            mActionBackShort = newActionRow(actions, "btn_back_short",
                    R.string.controller_btn_back_short, Pad.BTN_BACK, Pad.DEFAULT_BACK);
            mActionBackLong = newActionRow(actions, "btn_back_long",
                    R.string.controller_btn_back_long, Pad.BTN_BACK_LONG, Pad.DEFAULT_BACK_LONG);
            refreshActionSummaries();
        }

        private Preference newActionRow(PreferenceCategory parent, String key, int titleRes,
                String prop, String defaultVal) {
            final Preference row = new Preference(requireContext());
            row.setKey(key);
            row.setTitle(titleRes);
            row.setIconSpaceReserved(false);
            row.setOnPreferenceClickListener(p -> {
                showActionDialog(titleRes, prop, defaultVal);
                return true;
            });
            parent.addPreference(row);
            return row;
        }

        private void refreshActionSummaries() {
            if (mActionHomeShort != null) {
                mActionHomeShort.setSummary(actionLabel(
                        Pad.buttonAction(Pad.BTN_HOME, Pad.DEFAULT_HOME)));
            }
            if (mActionHomeLong != null) {
                mActionHomeLong.setSummary(actionLabel(
                        Pad.buttonAction(Pad.BTN_HOME_LONG, Pad.DEFAULT_HOME_LONG)));
            }
            if (mActionBackShort != null) {
                mActionBackShort.setSummary(actionLabel(
                        Pad.buttonAction(Pad.BTN_BACK, Pad.DEFAULT_BACK)));
            }
            if (mActionBackLong != null) {
                mActionBackLong.setSummary(actionLabel(
                        Pad.buttonAction(Pad.BTN_BACK_LONG, Pad.DEFAULT_BACK_LONG)));
            }
        }

        private CharSequence actionLabel(String action) {
            for (int i = 0; i < ACTION_VALUES.length; i++) {
                if (ACTION_VALUES[i].equalsIgnoreCase(action)) {
                    return getString(ACTION_LABELS[i]);
                }
            }
            return getString(R.string.action_custom_label, action);
        }

        private void showActionDialog(int titleRes, String prop, String defaultVal) {
            final String current = Pad.buttonAction(prop, defaultVal);
            final CharSequence[] labels = new CharSequence[ACTION_LABELS.length + 1];
            int checked = labels.length - 1;
            for (int i = 0; i < ACTION_LABELS.length; i++) {
                labels[i] = getString(ACTION_LABELS[i]);
                if (ACTION_VALUES[i].equalsIgnoreCase(current)) {
                    checked = i;
                }
            }
            labels[labels.length - 1] = getString(R.string.action_custom);

            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(titleRes)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        d.dismiss();
                        if (which == labels.length - 1) {
                            showCustomActionDialog(prop, current);
                        } else {
                            Pad.setButtonAction(prop, ACTION_VALUES[which]);
                            refreshActionSummaries();
                        }
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            showClippedListDialog(dialog);
        }

        private static void showClippedListDialog(AlertDialog dialog) {
            dialog.show();
            final ListView list = dialog.getListView();
            if (list == null) {
                return;
            }
            list.setClipToPadding(true);
            list.setClipChildren(true);
            if (list.getParent() instanceof ViewGroup) {
                final ViewGroup parent = (ViewGroup) list.getParent();
                parent.setClipChildren(true);
                parent.setClipToPadding(true);
            }
        }

        private void showCustomActionDialog(String prop, String current) {
            final EditText input = new EditText(requireContext());
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            input.setHint(R.string.action_custom_hint);
            input.setText(current);
            input.setSelection(input.getText().length());

            final FrameLayout container = new FrameLayout(requireContext());
            final int padding = Ui.dp(requireContext(), 20);
            container.setPadding(padding, Ui.dp(requireContext(), 8), padding, 0);
            container.addView(input, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.action_custom_title)
                    .setMessage(R.string.action_custom_body)
                    .setView(container)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.save, null)
                    .create();
            dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> {
                        final String text = input.getText().toString().trim()
                                .toUpperCase(Locale.US);
                        if (!isValidCustomBind(text)) {
                            Toast.makeText(requireContext(), R.string.action_custom_invalid,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        dialog.dismiss();
                        Pad.setButtonAction(prop, text);
                        refreshActionSummaries();
                    }));
            dialog.show();
        }

        private static boolean isValidCustomBind(String text) {
            if (text.startsWith("KEY:")) {
                try {
                    final int code = Integer.parseInt(text.substring(4));
                    return isAllowedSysKeyCode(code);
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            if (text.startsWith("PAD:")) {
                try {
                    final int code = Integer.parseInt(text.substring(4));
                    return code >= 256 && code <= 767;
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            return false;
        }

        private static boolean isAllowedSysKeyCode(int code) {
            switch (code) {
                case 1:
                case 15:
                case 28:
                case 57:
                case 59:
                case 60:
                case 61:
                case 62:
                case 63:
                case 64:
                case 65:
                case 66:
                case 67:
                case 68:
                case 87:
                case 88:
                case 99:
                case 102:
                case 104:
                case 107:
                case 109:
                case 113:
                case 114:
                case 115:
                case 139:
                case 148:
                case 149:
                case 158:
                case 163:
                case 164:
                case 165:
                case 166:
                case 172:
                case 212:
                case 217:
                case 580:
                case 582:
                case 583:
                    return true;
                default:
                    return false;
            }
        }

        // ---- Device haptics strength (0% - 100%, step 5%) -----------------

        private void buildVibrationCategory(PreferenceScreen screen) {
            final PreferenceCategory vibration = new PreferenceCategory(requireContext());
            vibration.setTitle(R.string.controller_vibration_category);
            screen.addPreference(vibration);

            final SliderPreference haptics = new SliderPreference(requireContext());
            haptics.setKey("vibrator_strength");
            haptics.setTitle(R.string.controller_haptics_strength_title);
            haptics.setSummaryText(getString(R.string.controller_haptics_strength_summary));
            haptics.setRange(0, 100);
            haptics.setStep(Pad.VIBRATOR_STEP);
            haptics.setValue(Pad.vibratorStrength());
            haptics.setValueFormat(getString(R.string.percent_value_format));
            haptics.setValueChangedListener((pref, value) -> Pad.setVibratorStrength(value));
            haptics.setOnValueCommittedListener((pref, value) -> {
                Pad.setVibratorStrength(value);
                pulseHapticsPreview();
            });
            vibration.addPreference(haptics);
        }

        private void pulseHapticsPreview() {
            final Context ctx = getContext();
            if (ctx == null || Pad.vibratorStrength() <= 0) {
                return;
            }
            final Vibrator vibrator = ctx.getSystemService(Vibrator.class);
            if (vibrator != null && vibrator.hasVibrator()) {
                final VibrationAttributes attrs = new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                        .build();
                vibrator.vibrate(VibrationEffect.createOneShot(180, 255), attrs);
            }
        }
    }
}
