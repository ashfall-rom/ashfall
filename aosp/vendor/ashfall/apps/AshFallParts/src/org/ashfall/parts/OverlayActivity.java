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
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.widget.Toast;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import org.ashfall.parts.overlay.OverlayConfig;
import org.ashfall.parts.overlay.TouchMapProfile;
import org.ashfall.parts.overlay.TouchMapStore;
import org.ashfall.parts.ui.MainSwitchPreference;
import org.ashfall.parts.ui.SliderPreference;

import java.util.List;

/**
 * Side Overlay & Screen Button Mapper settings page.
 */
public class OverlayActivity extends PartsActivity {

    @Override
    protected int getPageTitle() {
        return R.string.overlay_title;
    }

    @Override
    protected Fragment createFragment() {
        return new OverlayFragment();
    }

    public static class OverlayFragment extends PreferenceFragmentCompat {

        private MainSwitchPreference mMainSwitch;
        private Preference mEdgeRow;
        private SliderPreference mHandleY;
        private SliderPreference mHandleSize;
        private SliderPreference mHandleOpacity;
        private Preference mToggleNow;
        private SwitchPreferenceCompat mShowUsage;
        private SwitchPreferenceCompat mShowTemp;
        private SwitchPreferenceCompat mShowFan;
        private SwitchPreferenceCompat mShowClocks;
        private SliderPreference mButtonOpacity;
        private PreferenceCategory mProfilesCategory;
        private Preference mResetAllRow;
        private TouchMapStore mStore;
        private final Runnable mStoreListener = () -> {
            if (isAdded() && getView() != null) {
                getView().post(this::rebuildProfiles);
            }
        };

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mStore = TouchMapStore.get(requireContext());
            final PreferenceScreen screen =
                    getPreferenceManager().createPreferenceScreen(requireContext());

            mMainSwitch = new MainSwitchPreference(requireContext());
            mMainSwitch.setKey("overlay_main_switch");
            mMainSwitch.setTitle(R.string.overlay_switch_title);
            mMainSwitch.setCheckedChangeListener((pref, checked) -> onMainToggle(checked));
            screen.addPreference(mMainSwitch);

            final PreferenceCategory handleCat = new PreferenceCategory(requireContext());
            handleCat.setTitle(R.string.overlay_handle_category);
            screen.addPreference(handleCat);

            mEdgeRow = new Preference(requireContext());
            mEdgeRow.setKey("overlay_edge");
            mEdgeRow.setTitle(R.string.overlay_edge_title);
            mEdgeRow.setOnPreferenceClickListener(p -> {
                showEdgeDialog();
                return true;
            });
            handleCat.addPreference(mEdgeRow);

            mHandleY = new SliderPreference(requireContext());
            mHandleY.setKey("overlay_handle_y");
            mHandleY.setTitle(R.string.overlay_handle_y_title);
            mHandleY.setSummaryText(getString(R.string.overlay_handle_y_summary));
            mHandleY.setRange(OverlayConfig.MIN_HANDLE_Y_PCT, OverlayConfig.MAX_HANDLE_Y_PCT);
            mHandleY.setValueFormat(getString(R.string.percent_value_format));
            mHandleY.setValueChangedListener((pref, value) -> {
                OverlayConfig.setHandleYPct(value);
                OverlayService.notifyConfigChanged(requireContext());
            });
            handleCat.addPreference(mHandleY);

            mHandleSize = new SliderPreference(requireContext());
            mHandleSize.setKey("overlay_handle_size");
            mHandleSize.setTitle(R.string.overlay_handle_size_title);
            mHandleSize.setRange(OverlayConfig.MIN_HANDLE_SIZE_DP,
                    OverlayConfig.MAX_HANDLE_SIZE_DP);
            mHandleSize.setValueFormat(getString(R.string.overlay_handle_size_format));
            mHandleSize.setValueChangedListener((pref, value) -> {
                OverlayConfig.setHandleSizeDp(value);
                OverlayService.notifyConfigChanged(requireContext());
            });
            handleCat.addPreference(mHandleSize);

            mHandleOpacity = new SliderPreference(requireContext());
            mHandleOpacity.setKey("overlay_handle_opacity");
            mHandleOpacity.setTitle(R.string.overlay_handle_opacity_title);
            mHandleOpacity.setRange(OverlayConfig.MIN_HANDLE_OPACITY_PCT,
                    OverlayConfig.MAX_HANDLE_OPACITY_PCT);
            mHandleOpacity.setValueFormat(getString(R.string.percent_value_format));
            mHandleOpacity.setValueChangedListener((pref, value) -> {
                OverlayConfig.setHandleOpacityPct(value);
                OverlayService.notifyConfigChanged(requireContext());
            });
            handleCat.addPreference(mHandleOpacity);

            final PreferenceCategory shortcutCat = new PreferenceCategory(requireContext());
            shortcutCat.setTitle(R.string.overlay_shortcut_category);
            screen.addPreference(shortcutCat);

            final Preference shortcutNote = new Preference(requireContext());
            shortcutNote.setKey("overlay_shortcut_note");
            shortcutNote.setSelectable(false);
            shortcutNote.setTitle(R.string.overlay_shortcut_title);
            shortcutNote.setSummary(getString(R.string.overlay_shortcut_summary,
                    OverlayService.ACTION_TOGGLE_PANEL));
            shortcutCat.addPreference(shortcutNote);

            mToggleNow = new Preference(requireContext());
            mToggleNow.setKey("overlay_toggle_now");
            mToggleNow.setTitle(R.string.overlay_toggle_now_title);
            mToggleNow.setSummary(R.string.overlay_toggle_now_summary);
            mToggleNow.setOnPreferenceClickListener(p -> {
                if (!OverlayConfig.isEnabled()) {
                    Toast.makeText(requireContext(), R.string.overlay_toggle_need_enable,
                            Toast.LENGTH_SHORT).show();
                } else {
                    OverlayService.togglePanel(requireContext());
                }
                return true;
            });
            shortcutCat.addPreference(mToggleNow);

            final PreferenceCategory telemetryCat = new PreferenceCategory(requireContext());
            telemetryCat.setTitle(R.string.overlay_telemetry_category);
            screen.addPreference(telemetryCat);

            mShowUsage = new SwitchPreferenceCompat(requireContext());
            mShowUsage.setKey("overlay_filter_usage");
            mShowUsage.setPersistent(false);
            mShowUsage.setTitle(R.string.overlay_filter_usage_title);
            mShowUsage.setSummary(R.string.overlay_filter_usage_summary);
            mShowUsage.setOnPreferenceChangeListener((p, val) -> {
                OverlayConfig.setShowUsage(requireContext(), (Boolean) val);
                OverlayService.notifyConfigChanged(requireContext());
                return true;
            });
            telemetryCat.addPreference(mShowUsage);

            mShowTemp = new SwitchPreferenceCompat(requireContext());
            mShowTemp.setKey("overlay_filter_temp");
            mShowTemp.setPersistent(false);
            mShowTemp.setTitle(R.string.overlay_filter_temp_title);
            mShowTemp.setSummary(R.string.overlay_filter_temp_summary);
            mShowTemp.setOnPreferenceChangeListener((p, val) -> {
                OverlayConfig.setShowTemp(requireContext(), (Boolean) val);
                OverlayService.notifyConfigChanged(requireContext());
                return true;
            });
            telemetryCat.addPreference(mShowTemp);

            mShowFan = new SwitchPreferenceCompat(requireContext());
            mShowFan.setKey("overlay_filter_fan");
            mShowFan.setPersistent(false);
            mShowFan.setTitle(R.string.overlay_filter_fan_title);
            mShowFan.setSummary(R.string.overlay_filter_fan_summary);
            mShowFan.setOnPreferenceChangeListener((p, val) -> {
                OverlayConfig.setShowFan(requireContext(), (Boolean) val);
                OverlayService.notifyConfigChanged(requireContext());
                return true;
            });
            telemetryCat.addPreference(mShowFan);

            mShowClocks = new SwitchPreferenceCompat(requireContext());
            mShowClocks.setKey("overlay_filter_clocks");
            mShowClocks.setPersistent(false);
            mShowClocks.setTitle(R.string.overlay_filter_clocks_title);
            mShowClocks.setSummary(R.string.overlay_filter_clocks_summary);
            mShowClocks.setOnPreferenceChangeListener((p, val) -> {
                OverlayConfig.setShowClocks(requireContext(), (Boolean) val);
                OverlayService.notifyConfigChanged(requireContext());
                return true;
            });
            telemetryCat.addPreference(mShowClocks);

            final PreferenceCategory mapperCat = new PreferenceCategory(requireContext());
            mapperCat.setTitle(R.string.overlay_mapper_category);
            screen.addPreference(mapperCat);

            mButtonOpacity = new SliderPreference(requireContext());
            mButtonOpacity.setKey("overlay_btn_opacity");
            mButtonOpacity.setTitle(R.string.overlay_btn_opacity_title);
            mButtonOpacity.setRange(0, 100);
            mButtonOpacity.setValueFormat(getString(R.string.percent_value_format));
            mButtonOpacity.setValueChangedListener((pref, value) -> {
                OverlayConfig.setButtonOpacityPct(value);
                updateButtonOpacitySummary(value);
                OverlayService.notifyConfigChanged(requireContext());
            });
            mapperCat.addPreference(mButtonOpacity);

            mProfilesCategory = new PreferenceCategory(requireContext());
            mProfilesCategory.setTitle(R.string.overlay_profiles_category);
            screen.addPreference(mProfilesCategory);

            mResetAllRow = new Preference(requireContext());
            mResetAllRow.setKey("overlay_profiles_reset");
            mResetAllRow.setTitle(R.string.overlay_profiles_reset_title);
            mResetAllRow.setSummary(R.string.overlay_profiles_reset_summary);
            mResetAllRow.setOnPreferenceClickListener(p -> {
                confirmResetAll();
                return true;
            });

            rebuildProfiles();
            setPreferenceScreen(screen);
            refresh();
        }

        @Override
        public void onResume() {
            super.onResume();
            mStore.addListener(mStoreListener);
            refresh();
            rebuildProfiles();
        }

        @Override
        public void onPause() {
            super.onPause();
            mStore.removeListener(mStoreListener);
        }

        private void onMainToggle(boolean desired) {
            if (!desired) {
                OverlayConfig.setEnabled(false);
                OverlayService.stop(requireContext());
                refresh();
                return;
            }
            if (!OverlayConfig.ensureOverlayPermission(requireContext())) {
                mMainSwitch.setChecked(false);
                OverlayConfig.setEnabled(false);
                showPermissionDialog();
                return;
            }
            OverlayConfig.setEnabled(true);
            if (!OverlayService.start(requireContext())) {
                OverlayConfig.setEnabled(false);
                mMainSwitch.setChecked(false);
                Toast.makeText(requireContext(), R.string.overlay_start_failed,
                        Toast.LENGTH_LONG).show();
            }
            refresh();
        }

        private void showPermissionDialog() {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.overlay_permission_title)
                    .setMessage(R.string.overlay_permission_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.overlay_permission_grant, (d, w) ->
                            OverlayConfig.openOverlayPermissionSettings(requireContext()))
                    .show();
        }

        private void showEdgeDialog() {
            final String[] labels = {
                    getString(R.string.overlay_edge_left),
                    getString(R.string.overlay_edge_right),
            };
            final int current = OverlayConfig.isLeftEdge() ? 0 : 1;
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.overlay_edge_title)
                    .setSingleChoiceItems(labels, current, (dialog, which) -> {
                        OverlayConfig.setEdge(which == 0
                                ? OverlayConfig.EDGE_LEFT : OverlayConfig.EDGE_RIGHT);
                        OverlayService.notifyConfigChanged(requireContext());
                        refresh();
                        dialog.dismiss();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        }

        private void refresh() {
            final boolean enabled = OverlayConfig.isEnabled();
            final String edgeLabel = getString(OverlayConfig.isLeftEdge()
                    ? R.string.overlay_edge_left : R.string.overlay_edge_right);
            mMainSwitch.setChecked(enabled);
            mMainSwitch.setSummaryText(enabled
                    ? getString(R.string.overlay_switch_summary_on, edgeLabel)
                    : getString(R.string.overlay_switch_summary_off));

            mEdgeRow.setSummary(edgeLabel);
            mHandleY.setValue(OverlayConfig.handleYPct());
            mHandleSize.setValue(OverlayConfig.handleSizeDp());
            mHandleOpacity.setValue(OverlayConfig.handleOpacityPct());
            mToggleNow.setEnabled(enabled);

            mShowUsage.setChecked(OverlayConfig.showUsage(requireContext()));
            mShowTemp.setChecked(OverlayConfig.showTemp(requireContext()));
            mShowFan.setChecked(OverlayConfig.showFan(requireContext()));
            mShowClocks.setChecked(OverlayConfig.showClocks(requireContext()));

            final int opacity = OverlayConfig.buttonOpacityPct();
            mButtonOpacity.setValue(opacity);
            updateButtonOpacitySummary(opacity);
        }

        private void updateButtonOpacitySummary(int opacity) {
            mButtonOpacity.setSummaryText(opacity <= 0
                    ? getString(R.string.overlay_btn_opacity_summary_hidden)
                    : getString(R.string.overlay_btn_opacity_summary_visible, opacity));
        }

        private void rebuildProfiles() {
            if (mProfilesCategory == null || !isAdded()) {
                return;
            }
            mProfilesCategory.removeAll();
            final List<TouchMapProfile> profiles = mStore.all();
            if (profiles.isEmpty()) {
                final Preference empty = new Preference(requireContext());
                empty.setKey("overlay_profiles_empty");
                empty.setSelectable(false);
                empty.setSummary(R.string.overlay_profiles_none);
                mProfilesCategory.addPreference(empty);
                return;
            }
            final PackageManager pm = requireContext().getPackageManager();
            for (TouchMapProfile profile : profiles) {
                final Preference row = new Preference(requireContext());
                row.setKey("overlay_profile_" + profile.packageName);
                final String appName = resolveAppLabel(pm, profile.packageName);
                final Drawable icon = resolveAppIcon(pm, profile.packageName);
                row.setTitle(appName);
                if (icon != null) {
                    row.setIcon(icon);
                }
                row.setSummary(getString(R.string.overlay_profile_summary,
                        profile.buttons.size(), profile.sticks.size()));
                row.setOnPreferenceClickListener(p -> {
                    confirmDeleteProfile(profile.packageName, appName);
                    return true;
                });
                mProfilesCategory.addPreference(row);
            }
            mResetAllRow.setOrder(Preference.DEFAULT_ORDER);
            mProfilesCategory.addPreference(mResetAllRow);
        }

        private void confirmDeleteProfile(String pkg, String label) {
            new AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.overlay_profile_delete_title, label))
                    .setMessage(getString(R.string.overlay_profile_delete_body, pkg))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete, (d, w) -> {
                        mStore.delete(pkg);
                        OverlayService.notifyConfigChanged(requireContext());
                        rebuildProfiles();
                        Toast.makeText(requireContext(),
                                getString(R.string.overlay_profile_deleted, label),
                                Toast.LENGTH_SHORT).show();
                    })
                    .show();
        }

        private void confirmResetAll() {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.overlay_profiles_reset_confirm_title)
                    .setMessage(R.string.overlay_profiles_reset_confirm_body)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.reset, (d, w) -> {
                        mStore.clearAll();
                        OverlayService.notifyConfigChanged(requireContext());
                        rebuildProfiles();
                        Toast.makeText(requireContext(), R.string.overlay_profiles_reset_done,
                                Toast.LENGTH_SHORT).show();
                    })
                    .show();
        }

        private static String resolveAppLabel(PackageManager pm, String pkg) {
            try {
                final ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                final CharSequence label = pm.getApplicationLabel(info);
                if (label != null && label.length() > 0) {
                    return label.toString();
                }
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            return pkg;
        }

        private static Drawable resolveAppIcon(PackageManager pm, String pkg) {
            try {
                return pm.getApplicationIcon(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
                return null;
            }
        }
    }
}
