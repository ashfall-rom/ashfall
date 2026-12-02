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

package org.ashfall.parts.overlay;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.ashfall.parts.OverlayActivity;
import org.ashfall.parts.R;
import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Power;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;
import org.ashfall.parts.ui.Ui;

import java.util.List;
import java.util.Locale;

/**
 * Slide-out Side Drawer panel hosted inside a full-screen scrim container
 * ({@code TYPE_APPLICATION_OVERLAY}) so tapping outside or pressing Back
 * dismisses it cleanly.
 */
public final class SideDrawerView extends FrameLayout {

    public interface Callbacks {
        void onClose();

        void onEditButtonMap();

        void onAppMapToggled(boolean enabled);

        void onButtonOpacityChanged(int opacityPct);

        void onFreeRamClicked();
    }

    private final Callbacks mCallbacks;
    private final View mPanel;
    private final ImageView mAppIcon;
    private final TextView mAppName;
    private final TextView mAppPkg;
    private final TextView mMapBadge;
    private final LinearLayout mPowerChips;
    private final TextView mFilterUsage;
    private final TextView mFilterTemp;
    private final TextView mFilterFan;
    private final TextView mFilterClocks;
    private final TextView mStatCpu;
    private final TextView mStatGpu;
    private final TextView mStatTemp;
    private final TextView mStatFan;
    private final TextView mStatClocks;
    private final MonitorGraphView mGraph;
    private final TextView mRamText;
    private final TextView mRamFeedback;
    private final TextView mFreeRamBtn;
    private final Switch mMapperSwitch;
    private final TextView mOpacityLabel;
    private final SeekBar mOpacitySeek;
    private final TextView mEditMapBtn;

    private boolean mUpdatingUi;

    public SideDrawerView(Context context, MonitorRingBuffer buffer, Callbacks callbacks) {
        super(context);
        mCallbacks = callbacks;
        setBackgroundColor(context.getColor(R.color.overlay_scrim));
        setFocusableInTouchMode(true);
        setOnClickListener(v -> {
            if (mCallbacks != null) {
                mCallbacks.onClose();
            }
        });

        final View content = LayoutInflater.from(context).inflate(R.layout.overlay_drawer, this, false);
        mPanel = content;
        mPanel.setClickable(true);
        mPanel.setBackground(makePanelBackground(context));
        addView(mPanel);

        mAppIcon = content.findViewById(R.id.drawer_app_icon);
        mAppName = content.findViewById(R.id.drawer_app_name);
        mAppPkg = content.findViewById(R.id.drawer_app_pkg);
        mMapBadge = content.findViewById(R.id.drawer_map_badge);
        mPowerChips = content.findViewById(R.id.drawer_power_chips);
        mFilterUsage = content.findViewById(R.id.drawer_filter_usage);
        mFilterTemp = content.findViewById(R.id.drawer_filter_temp);
        mFilterFan = content.findViewById(R.id.drawer_filter_fan);
        mFilterClocks = content.findViewById(R.id.drawer_filter_clocks);
        mStatCpu = content.findViewById(R.id.drawer_stat_cpu);
        mStatGpu = content.findViewById(R.id.drawer_stat_gpu);
        mStatTemp = content.findViewById(R.id.drawer_stat_temp);
        mStatFan = content.findViewById(R.id.drawer_stat_fan);
        mStatClocks = content.findViewById(R.id.drawer_stat_clocks);
        mGraph = content.findViewById(R.id.drawer_monitor_graph);
        mRamText = content.findViewById(R.id.drawer_ram_text);
        mRamFeedback = content.findViewById(R.id.drawer_ram_feedback);
        mFreeRamBtn = content.findViewById(R.id.drawer_btn_free_ram);
        mMapperSwitch = content.findViewById(R.id.drawer_mapper_switch);
        mOpacityLabel = content.findViewById(R.id.drawer_opacity_label);
        mOpacitySeek = content.findViewById(R.id.drawer_opacity_seekbar);
        mEditMapBtn = content.findViewById(R.id.drawer_btn_edit_map);

        styleCard(content.findViewById(R.id.drawer_card_power));
        styleCard(content.findViewById(R.id.drawer_card_telemetry));
        styleCard(content.findViewById(R.id.drawer_card_ram));
        styleCard(content.findViewById(R.id.drawer_card_mapper));
        mFreeRamBtn.setBackground(makePill(context.getColor(R.color.overlay_chip_bg),
                context.getColor(R.color.overlay_panel_border), 12));
        mEditMapBtn.setBackground(makePill(context.getColor(R.color.overlay_accent), 0, 12));

        content.findViewById(R.id.drawer_btn_close).setOnClickListener(v -> {
            if (mCallbacks != null) {
                mCallbacks.onClose();
            }
        });
        content.findViewById(R.id.drawer_btn_settings).setOnClickListener(v -> {
            if (mCallbacks != null) {
                mCallbacks.onClose();
            }
            final Intent intent = new Intent(context, OverlayActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        });

        mGraph.setBuffer(buffer);

        mFilterUsage.setOnClickListener(v -> {
            OverlayConfig.setShowUsage(context, !OverlayConfig.showUsage(context));
            refreshFilterChips();
        });
        mFilterTemp.setOnClickListener(v -> {
            OverlayConfig.setShowTemp(context, !OverlayConfig.showTemp(context));
            refreshFilterChips();
        });
        mFilterFan.setOnClickListener(v -> {
            OverlayConfig.setShowFan(context, !OverlayConfig.showFan(context));
            refreshFilterChips();
        });
        mFilterClocks.setOnClickListener(v -> {
            OverlayConfig.setShowClocks(context, !OverlayConfig.showClocks(context));
            refreshFilterChips();
        });

        mFreeRamBtn.setOnClickListener(v -> {
            if (mCallbacks != null) {
                mCallbacks.onFreeRamClicked();
            }
        });

        mMapperSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!mUpdatingUi && mCallbacks != null) {
                mCallbacks.onAppMapToggled(checked);
            }
        });

        mOpacitySeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                updateOpacityLabel(progress);
                if (fromUser && !mUpdatingUi && mCallbacks != null) {
                    mCallbacks.onButtonOpacityChanged(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });

        mEditMapBtn.setOnClickListener(v -> {
            if (mCallbacks != null) {
                mCallbacks.onEditButtonMap();
            }
        });

        applyEdgeAlignment();
        refreshFilterChips();
        rebuildPowerPresets();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_UP) {
            if (mCallbacks != null) {
                mCallbacks.onClose();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    public void applyEdgeAlignment() {
        final int margin = Ui.dp(getContext(), 10);
        final int width = Ui.dp(getContext(), 340);
        final LayoutParams lp = new LayoutParams(width, LayoutParams.MATCH_PARENT);
        lp.gravity = OverlayConfig.isLeftEdge() ? Gravity.START : Gravity.END;
        lp.setMargins(margin, margin, margin, margin);
        mPanel.setLayoutParams(lp);
    }

    public void animateIn() {
        final float offset = Ui.dp(getContext(), 360)
                * (OverlayConfig.isLeftEdge() ? -1f : 1f);
        mPanel.setTranslationX(offset);
        mPanel.animate().translationX(0f).setDuration(180).start();
    }

    public void updateHeader(String pkg, String label, Drawable icon,
            TouchMapProfile profile) {
        mAppName.setText(label != null && !label.isEmpty()
                ? label : getContext().getString(R.string.overlay_drawer_app_unknown));
        mAppPkg.setText(pkg == null ? "" : pkg);
        if (icon != null) {
            mAppIcon.setImageDrawable(icon);
            mAppIcon.setVisibility(VISIBLE);
        } else {
            mAppIcon.setImageResource(R.drawable.ic_ashfall_overlay);
        }

        final int totalWidgets = profile == null
                ? 0 : (profile.buttons.size() + profile.sticks.size());
        if (profile == null || totalWidgets == 0) {
            mMapBadge.setText(R.string.overlay_drawer_map_none);
            mMapBadge.setBackground(makePill(getContext().getColor(R.color.overlay_chip_bg),
                    0, 8));
            mMapBadge.setTextColor(getContext().getColor(R.color.overlay_text_secondary));
        } else if (profile.enabled) {
            mMapBadge.setText(getContext().getString(R.string.overlay_drawer_map_active,
                    totalWidgets));
            mMapBadge.setBackground(makePill(getContext().getColor(R.color.overlay_accent_soft),
                    getContext().getColor(R.color.overlay_accent), 8));
            mMapBadge.setTextColor(getContext().getColor(R.color.overlay_accent));
        } else {
            mMapBadge.setText(getContext().getString(R.string.overlay_drawer_map_paused,
                    totalWidgets));
            mMapBadge.setBackground(makePill(getContext().getColor(R.color.overlay_chip_bg),
                    0, 8));
            mMapBadge.setTextColor(getContext().getColor(R.color.overlay_text_secondary));
        }

        mUpdatingUi = true;
        try {
            mMapperSwitch.setEnabled(totalWidgets > 0);
            mMapperSwitch.setChecked(profile != null && profile.enabled && totalWidgets > 0);
            final int opacity = OverlayConfig.buttonOpacityPct();
            mOpacitySeek.setProgress(opacity);
            updateOpacityLabel(opacity);
        } finally {
            mUpdatingUi = false;
        }
    }

    public void rebuildPowerPresets() {
        mPowerChips.removeAllViews();
        final Context ctx = getContext();
        final PowerPresetStore store = PowerPresetStore.get(ctx);
        final PowerPreset active = Power.activePreset(store);
        final String activeId = active == null ? null : active.id;
        final List<PowerPreset> presets = store.all();

        for (int i = 0; i < presets.size(); i++) {
            final PowerPreset preset = presets.get(i);
            final boolean isActive = preset.id.equals(activeId);
            final TextView chip = new TextView(ctx);
            chip.setText(preset.displayName(ctx));
            chip.setTextSize(12f);
            chip.setSingleLine(true);
            chip.setTypeface(null, isActive
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            chip.setPadding(Ui.dp(ctx, 11), Ui.dp(ctx, 6), Ui.dp(ctx, 11), Ui.dp(ctx, 6));
            chip.setTextColor(ctx.getColor(isActive
                    ? R.color.overlay_chip_active_text : R.color.overlay_text_primary));
            chip.setBackground(makePill(ctx.getColor(isActive
                    ? R.color.overlay_chip_active : R.color.overlay_chip_bg), 0, 14));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.setMarginStart(Ui.dp(ctx, 6));
            }
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                Power.apply(preset);
                rebuildPowerPresets();
            });
            mPowerChips.addView(chip);
        }
    }

    public void refreshFilterChips() {
        final Context ctx = getContext();
        final boolean usage = OverlayConfig.showUsage(ctx);
        final boolean temp = OverlayConfig.showTemp(ctx);
        final boolean fan = OverlayConfig.showFan(ctx);
        final boolean clocks = OverlayConfig.showClocks(ctx);

        styleFilterChip(mFilterUsage, usage, ctx.getColor(R.color.overlay_series_cpu));
        styleFilterChip(mFilterTemp, temp, ctx.getColor(R.color.overlay_series_temp));
        styleFilterChip(mFilterFan, fan, ctx.getColor(R.color.overlay_series_fan_pct));
        styleFilterChip(mFilterClocks, clocks, ctx.getColor(R.color.overlay_series_clk_prime));
        mStatClocks.setVisibility(clocks ? VISIBLE : GONE);
        mGraph.setFilters(usage, temp, fan, clocks);
    }

    public void updateTelemetry(int cpuPct, int gpuPct, int tempTenthsC,
            int fanPct, int fanRpm, int silverMhz, int goldMhz, int primeMhz, int gpuMhz) {
        final String dash = getContext().getString(R.string.overlay_drawer_dash);
        mStatCpu.setText(getContext().getString(R.string.overlay_drawer_cpu_fmt,
                cpuPct < 0 ? dash : Integer.toString(cpuPct)));
        mStatGpu.setText(getContext().getString(R.string.overlay_drawer_gpu_fmt,
                gpuPct < 0 ? dash : Integer.toString(gpuPct)));
        mStatTemp.setText(getContext().getString(R.string.overlay_drawer_temp_fmt,
                tempTenthsC < 0 ? dash
                        : Integer.toString(Math.round(tempTenthsC / 10f))));
        final String rpmStr = fanRpm < 0 ? dash
                : getContext().getString(R.string.overlay_drawer_rpm_fmt, fanRpm);
        mStatFan.setText(getContext().getString(R.string.overlay_drawer_fan_fmt,
                fanPct < 0 ? dash : Integer.toString(fanPct), rpmStr));

        if (mStatClocks.getVisibility() == VISIBLE) {
            mStatClocks.setText(getContext().getString(R.string.overlay_drawer_clocks_fmt,
                    mhzStr(silverMhz, dash), mhzStr(goldMhz, dash),
                    mhzStr(primeMhz, dash), mhzStr(gpuMhz, dash)));
        }
        mGraph.invalidate();
    }

    public void updateRam(RamCleaner.MemorySnapshot snap) {
        if (snap == null) {
            return;
        }
        mRamText.setText(getContext().getString(R.string.overlay_drawer_ram_fmt,
                formatGb(snap.usedBytes), formatGb(snap.totalBytes),
                formatGb(snap.availBytes)));
    }

    public void showRamResult(RamCleaner.CleanResult res) {
        updateRam(res.after);
        mRamFeedback.setVisibility(VISIBLE);
        if (res.freedMb > 0) {
            mRamFeedback.setText(getContext().getString(R.string.overlay_drawer_ram_freed,
                    res.freedMb));
        } else {
            mRamFeedback.setText(R.string.overlay_drawer_ram_clean);
        }
    }

    public void clearRamFeedback() {
        mRamFeedback.setVisibility(GONE);
    }

    private void updateOpacityLabel(int pct) {
        mOpacityLabel.setText(getContext().getString(
                R.string.overlay_drawer_mapper_opacity, pct));
    }

    private void styleFilterChip(TextView chip, boolean active, int accentColor) {
        final Context ctx = getContext();
        chip.setTextColor(active
                ? ctx.getColor(R.color.overlay_text_primary)
                : ctx.getColor(R.color.overlay_text_secondary));
        chip.setBackground(makePill(
                active ? Ui.fade(accentColor, 0.25f) : ctx.getColor(R.color.overlay_chip_bg),
                active ? accentColor : 0, 10));
    }

    private void styleCard(View card) {
        card.setBackground(makePill(getContext().getColor(R.color.overlay_card_bg),
                getContext().getColor(R.color.overlay_panel_border), 14));
    }

    private GradientDrawable makePanelBackground(Context ctx) {
        final GradientDrawable d = new GradientDrawable();
        d.setColor(ctx.getColor(R.color.overlay_panel_bg));
        d.setCornerRadius(Ui.dp(ctx, 20));
        d.setStroke(Ui.dp(ctx, 1), ctx.getColor(R.color.overlay_panel_border));
        return d;
    }

    private GradientDrawable makePill(int fill, int stroke, int radiusDp) {
        final GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(Ui.dp(getContext(), radiusDp));
        if (stroke != 0) {
            d.setStroke(Ui.dp(getContext(), 1), stroke);
        }
        return d;
    }

    private static String mhzStr(int mhz, String dash) {
        return mhz > 0 ? Integer.toString(mhz) : dash;
    }

    private static String formatGb(long bytes) {
        return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
