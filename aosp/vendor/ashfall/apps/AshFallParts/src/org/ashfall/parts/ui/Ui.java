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

package org.ashfall.parts.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.ashfall.parts.R;
import org.ashfall.parts.hw.Curve;
import org.ashfall.parts.hw.Led;
import org.ashfall.parts.hw.PowerPreset;
import org.ashfall.parts.hw.PowerPresetStore;
import org.ashfall.parts.hw.Preset;
import org.ashfall.parts.hw.PresetStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Small formatting helpers shared by fragments, dialogs and tiles. */
public final class Ui {

    private Ui() {
    }

    public static final int[] PRESET_COLORS = {
            R.color.swatch_white,
            R.color.swatch_red,
            R.color.swatch_orange,
            R.color.swatch_amber,
            R.color.swatch_green,
            R.color.swatch_cyan,
            R.color.swatch_blue,
            R.color.swatch_violet,
    };

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static int sp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics()));
    }

    /**
     * The one width of the app's floating dialogs, from
     * {@code R.dimen.dialog_width}.
     *
     * <p>Every dialog root is {@code match_parent} and every window is sized
     * from this dimen, so the card (the window background) and the content it
     * holds always agree.  Before #166 each window passed a hardcoded 440 dp
     * while the roots were laid out at 480 dp: 40 dp of content, including the
     * whole end inset, sat outside the rounded card and was clipped.
     */
    public static int dialogWidth(Context context) {
        return context.getResources().getDimensionPixelSize(R.dimen.dialog_width);
    }

    public static String presetName(Context context, Preset preset) {
        if (preset == null) {
            return context.getString(R.string.fan_preset_none);
        }
        switch (preset.id) {
            case PresetStore.ID_OFF:
                return context.getString(R.string.fan_off_preset);
            case PresetStore.ID_QUIET:
                return "Quiet".equals(preset.name)
                        ? context.getString(R.string.fan_quiet_preset) : preset.name;
            case PresetStore.ID_BALANCED:
                return "Balanced".equals(preset.name)
                        ? context.getString(R.string.fan_balanced_preset) : preset.name;
            case PresetStore.ID_MAX:
                return "Performance".equals(preset.name)
                        ? context.getString(R.string.fan_max_preset) : preset.name;
            case PresetStore.ID_MANUAL:
                return "Manual".equals(preset.name)
                        ? context.getString(R.string.fan_manual_preset) : preset.name;
            case PresetStore.ID_SMART:
                return "Smart (default)".equals(preset.name)
                        ? context.getString(R.string.fan_smart_preset) : preset.name;
            default:
                return preset.name;
        }
    }

    public static String modeName(Context context, String mode) {
        switch (Preset.sanitizeMode(mode)) {
            case Preset.MODE_OFF:
                return context.getString(R.string.fan_mode_off);
            case Preset.MODE_QUIET:
                return context.getString(R.string.fan_mode_quiet);
            case Preset.MODE_BALANCED:
                return context.getString(R.string.fan_mode_balanced);
            case Preset.MODE_MAX:
                return context.getString(R.string.fan_mode_max);
            case Preset.MODE_MANUAL:
                return context.getString(R.string.fan_mode_manual);
            case Preset.MODE_SMART:
            default:
                return context.getString(R.string.fan_mode_smart);
        }
    }

    public static String presetModeSummary(Context context, Preset preset) {
        if (preset == null) {
            return "";
        }
        if (Preset.MODE_MANUAL.equals(preset.mode)) {
            return context.getString(R.string.fan_preset_manual_summary, preset.manualPct);
        }
        if (Preset.MODE_SMART.equals(preset.mode)) {
            final Curve curve = preset.parsedCurve();
            return context.getString(R.string.fan_preset_curve_summary, curve.size());
        }
        return modeName(context, preset.mode);
    }

    public interface PresetIconListener {
        void onIconSelected(@NonNull String iconKey);
    }

    public static final class PresetIconOption {
        public final String key;
        public final int drawableRes;
        public final int labelRes;

        PresetIconOption(String key, int drawableRes, int labelRes) {
            this.key = key;
            this.drawableRes = drawableRes;
            this.labelRes = labelRes;
        }
    }

    public static final PresetIconOption[] PRESET_ICONS = {
            new PresetIconOption("custom", R.drawable.ic_preset_custom, R.string.preset_icon_custom),
            new PresetIconOption("quiet", R.drawable.ic_preset_quiet, R.string.preset_icon_quiet),
            new PresetIconOption("balanced", R.drawable.ic_preset_balanced, R.string.preset_icon_balanced),
            new PresetIconOption("performance", R.drawable.ic_preset_performance, R.string.preset_icon_performance),
            new PresetIconOption("low_power", R.drawable.ic_preset_low_power, R.string.preset_icon_low_power),
            new PresetIconOption("manual", R.drawable.ic_preset_manual, R.string.preset_icon_manual),
            new PresetIconOption("smart", R.drawable.ic_preset_smart, R.string.preset_icon_smart),
            new PresetIconOption("curve", R.drawable.ic_preset_curve, R.string.preset_icon_curve),
            new PresetIconOption("fan", R.drawable.ic_ashfall_fan, R.string.preset_icon_fan),
            new PresetIconOption("power", R.drawable.ic_ashfall_power, R.string.preset_icon_power),
            new PresetIconOption("gaming", R.drawable.ic_gamepad, R.string.preset_icon_gaming),
            new PresetIconOption("cpu", R.drawable.ic_preset_cpu_prime, R.string.preset_icon_cpu),
            new PresetIconOption("gpu", R.drawable.ic_preset_gpu, R.string.preset_icon_gpu),
            new PresetIconOption("lighting", R.drawable.ic_ashfall_lighting, R.string.preset_icon_lighting),
            new PresetIconOption("memory", R.drawable.ic_ashfall_memory, R.string.preset_icon_memory),
    };

    @Nullable
    private static PresetIconOption findPresetIcon(@Nullable String key) {
        if (TextUtils.isEmpty(key)) {
            return null;
        }
        for (PresetIconOption option : PRESET_ICONS) {
            if (option.key.equals(key)) {
                return option;
            }
        }
        return null;
    }

    /** Default icon key for a Fan preset id. */
    @NonNull
    public static String defaultFanPresetIconKey(@Nullable String id) {
        if (id == null) {
            return "custom";
        }
        switch (id) {
            case PresetStore.ID_QUIET:
                return "quiet";
            case PresetStore.ID_BALANCED:
                return "balanced";
            case PresetStore.ID_MAX:
                return "performance";
            case PresetStore.ID_MANUAL:
                return "manual";
            case PresetStore.ID_SMART:
                return "smart";
            default:
                return "custom";
        }
    }

    /** Default icon key for a Power preset id. */
    @NonNull
    public static String defaultPowerPresetIconKey(@Nullable String id) {
        if (id == null) {
            return "custom";
        }
        switch (id) {
            case PowerPresetStore.ID_LOW_POWER:
                return "low_power";
            case PowerPresetStore.ID_BALANCED:
                return "balanced";
            case PowerPresetStore.ID_PERFORMANCE:
                return "performance";
            default:
                return "custom";
        }
    }

    @NonNull
    public static String effectiveFanIconKey(@Nullable Preset preset) {
        if (preset == null) {
            return "custom";
        }
        final PresetIconOption chosen = findPresetIcon(preset.icon);
        return chosen != null ? chosen.key : defaultFanPresetIconKey(preset.id);
    }

    @NonNull
    public static String effectivePowerIconKey(@Nullable PowerPreset preset) {
        if (preset == null) {
            return "custom";
        }
        final PresetIconOption chosen = findPresetIcon(preset.icon);
        return chosen != null ? chosen.key : defaultPowerPresetIconKey(preset.id);
    }

    public static int presetIconDrawable(@Nullable String key) {
        final PresetIconOption option = findPresetIcon(key);
        return option != null ? option.drawableRes : R.drawable.ic_preset_custom;
    }

    @NonNull
    public static String presetIconLabel(@NonNull Context context, @Nullable String key) {
        final PresetIconOption option = findPresetIcon(key);
        return context.getString(option != null ? option.labelRes : R.string.preset_icon_custom);
    }

    /** Returns the monochrome vector icon resource for a Fan preset. */
    public static int fanPresetIcon(@Nullable Preset preset) {
        if (preset == null) {
            return R.drawable.ic_preset_custom;
        }
        if (PresetStore.ID_OFF.equals(preset.id)) {
            return R.drawable.ic_preset_off;
        }
        return presetIconDrawable(effectiveFanIconKey(preset));
    }

    /** Returns the monochrome vector icon resource for a Power preset. */
    public static int powerPresetIcon(@Nullable PowerPreset preset) {
        if (preset == null) {
            return R.drawable.ic_preset_custom;
        }
        return presetIconDrawable(effectivePowerIconKey(preset));
    }

    @Nullable
    public static Drawable tintedPresetIcon(@NonNull Context context, int drawableRes) {
        final Drawable drawable = context.getDrawable(drawableRes);
        if (drawable == null) {
            return null;
        }
        final Drawable mutated = drawable.mutate();
        final int tint = themeColor(context, android.R.attr.colorControlNormal);
        if (tint != 0) {
            mutated.setTint(tint);
        }
        return mutated;
    }

    /** Opens a single-choice icon picker dialog with icon previews. */
    public static void showPresetIconDialog(@NonNull Context context,
            @Nullable String currentKey, @NonNull PresetIconListener listener) {
        final String effective = findPresetIcon(currentKey) != null ? currentKey : "custom";
        final int tint = themeColor(context, android.R.attr.colorControlNormal);
        final LayoutInflater inflater = LayoutInflater.from(context);
        final BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return PRESET_ICONS.length;
            }

            @Override
            public PresetIconOption getItem(int position) {
                return PRESET_ICONS[position];
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                final View row = convertView != null ? convertView
                        : inflater.inflate(R.layout.item_preset_icon, parent, false);
                final PresetIconOption option = PRESET_ICONS[position];
                final ImageView icon = row.findViewById(R.id.preset_icon_choice_icon);
                final TextView label = row.findViewById(R.id.preset_icon_choice_label);
                final RadioButton radio = row.findViewById(R.id.preset_icon_choice_radio);
                icon.setImageResource(option.drawableRes);
                if (tint != 0) {
                    icon.setImageTintList(ColorStateList.valueOf(tint));
                }
                label.setText(option.labelRes);
                radio.setChecked(option.key.equals(effective));
                return row;
            }
        };
        new AlertDialog.Builder(context)
                .setTitle(R.string.preset_icon_dialog_title)
                .setAdapter(adapter, (dialog, which) -> {
                    dialog.dismiss();
                    listener.onIconSelected(PRESET_ICONS[which].key);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Formats enabled Power preset boost flags for tabular rows and overviews. */
    public static String powerBoostFlagsSummary(@NonNull Context context,
            @NonNull PowerPreset preset) {
        final List<String> flags = new ArrayList<>(3);
        if (preset.keepGpuClocks) {
            flags.add(context.getString(R.string.preset_power_flag_gpu_hold));
        }
        if (preset.pinBigCores) {
            flags.add(context.getString(R.string.preset_power_flag_pin_cores));
        }
        if (preset.busBoost) {
            flags.add(context.getString(R.string.preset_power_flag_bus_boost));
        }
        if (flags.isEmpty()) {
            return context.getString(R.string.preset_power_flags_none);
        }
        return String.join(" · ", flags);
    }

    /** Binds an optional start icon slot inside custom preference layouts. */
    public static void bindPreferenceIcon(@Nullable View frame, @Nullable ImageView iconView,
            @Nullable Drawable icon, boolean enabled) {
        if (frame != null) {
            frame.setVisibility(icon != null ? View.VISIBLE : View.GONE);
        }
        if (iconView != null) {
            iconView.setImageDrawable(icon);
            iconView.setAlpha(enabled ? 1.0f : 0.38f);
        }
    }

    /** Resolves a theme color attribute, returning 0 if unavailable. */
    public static int themeColor(@NonNull Context context, int attrRes) {
        final TypedValue tv = new TypedValue();
        if (context.getTheme().resolveAttribute(attrRes, tv, true)) {
            if (tv.resourceId != 0) {
                return context.getColor(tv.resourceId);
            }
            return tv.data;
        }
        return 0;
    }

    /**
     * Keeps one screen of RecyclerView items laid out on either side so D-pad
     * focus search never stalls on a detached row at the viewport boundary.
     */
    public static void extendDpadFocusRange(@Nullable RecyclerView list) {
        if (list == null) {
            return;
        }
        final RecyclerView.LayoutManager manager = list.getLayoutManager();
        if (manager instanceof LinearLayoutManager) {
            final LinearLayoutManager linear = (LinearLayoutManager) manager;
            final int orientation = linear.getOrientation();
            final boolean reversed = linear.getReverseLayout();
            list.setLayoutManager(new LinearLayoutManager(list.getContext(), orientation, reversed) {
                @Override
                protected int getExtraLayoutSpace(RecyclerView.State state) {
                    return Math.max(super.getExtraLayoutSpace(state), getHeight());
                }
            });
        }
    }

    public static String ledModeName(Context context, String mode) {
        switch (mode) {
            case Led.MODE_OFF:
                return context.getString(R.string.off);
            case Led.MODE_BREATHING:
                return context.getString(R.string.lighting_effect_breathing);
            case Led.MODE_RAINBOW:
                return context.getString(R.string.lighting_effect_rainbow);
            case Led.MODE_SCREEN:
                return context.getString(R.string.lighting_effect_screen);
            case Led.MODE_STATIC:
            default:
                return context.getString(R.string.lighting_effect_static);
        }
    }

    public static String calibrationSourceName(Context context, String source) {
        if ("user".equals(source)) {
            return context.getString(R.string.controller_cal_source_user);
        }
        if ("factory".equals(source)) {
            return context.getString(R.string.controller_cal_source_factory);
        }
        return context.getString(R.string.controller_cal_source_default);
    }

    public static String hex(String rgb) {
        return String.format(Locale.US, "#%s", Led.sanitizeColor(rgb, Led.DEFAULT_COLOR));
    }

    public static int fade(int color, float alpha) {
        return (color & 0x00FFFFFF) | (Math.round(alpha * 255) << 24);
    }

    /** The app's versionName, or an empty string when it cannot be read. */
    public static String appVersion(Context context) {
        try {
            final android.content.pm.PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** {@code m:ss} for a countdown shown in the stress test footer. */
    public static String countdown(long millis) {
        final long seconds = Math.max(0, millis) / 1000L;
        return String.format(Locale.US, "%d:%02d", seconds / 60L, seconds % 60L);
    }

    /**
     * Sizes a floating dialog so its footer always stays on screen.
     *
     * <p>The root is measured with the requested width, the final height is the
     * natural content height clamped to [{@code minFraction} of the screen,
     * 85 %], and the given {@code scroll} view gets whatever the header and
     * footer leave over, so the Done/OK footer is pinned and visible while the
     * list scrolls.
     *
     * <p>The sizing is done twice, because a floating dialog does not know its
     * real height before the window manager has laid it out:
     *
     * <ol>
     *   <li>before the window is attached, with the display height as the
     *       bound.  This is right for a dialog whose window may be as tall as
     *       the screen (the colour picker, the Fan dialog);</li>
     *   <li>in a one-shot post-layout pass, with the height and width the window
     *       really got.  A Quick Settings tile dialog is hosted inside the QS
     *       panel, which clamps it, and the old code kept the content at the
     *       requested size: the last row and the Done button were laid out past
     *       the rounded card and clipped (#156 §15; the Fan, Lighting, Power and
     *       colour-picker dialogs share this helper).  The second pass
     *       recomputes the real chrome from an uncapped measure at the real
     *       width and gives the list exactly the space that is left.</li>
     * </ol>
     *
     * <p>The width is not a parameter: it is {@link #dialogWidth(Context)}, the
     * same dimen the layout roots are sized from (#166).
     */
    public static void fitDialog(@NonNull Window window, @NonNull View root,
            @Nullable View scroll, float minFraction) {
        final Context context = root.getContext();
        final int width = dialogWidth(context);
        final int screen = usableHeight(root);
        final int minHeight = Math.max(dp(context, 160),
                Math.round(screen * Math.max(0f, minFraction)));
        final int maxHeight = Math.max(minHeight, Math.round(screen * 0.85f));

        if (scroll != null) {
            // Start from the natural list height, not from a stale fixed one.
            setHeight(scroll, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        final int natural = measure(root, width, maxHeight);
        int target = Math.min(Math.max(natural, minHeight), maxHeight);
        if (scroll != null && natural > maxHeight) {
            final int chrome = Math.max(0, natural - scroll.getMeasuredHeight());
            setHeight(scroll, Math.max(dp(context, 96), target - chrome));
            target = Math.min(Math.max(measure(root, width, maxHeight), minHeight), maxHeight);
        }
        window.setLayout(width, target);
        fitToRealWindow(window, root, scroll, width, minHeight);
    }

    /**
     * One-shot post-attach pass: sizes the list to the height the window really
     * got.  A dialog is already laid out by the time {@code post} runs, so the
     * pass applies at once; if the window has no height yet it waits for the
     * first global layout and then applies once.
     */
    private static void fitToRealWindow(Window window, View root, @Nullable View scroll,
            int width, int minHeight) {
        if (scroll == null) {
            return;
        }
        final View decor = window.getDecorView();
        final ViewTreeObserver.OnGlobalLayoutListener listener =
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    private boolean mDone;

                    @Override
                    public void onGlobalLayout() {
                        final int actual = decor.getHeight();
                        if (mDone || actual <= 0) {
                            return;
                        }
                        mDone = true;
                        decor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        applyRealHeight(window, root, scroll, width, minHeight, actual);
                    }
                };
        root.post(() -> {
            if (decor.getHeight() > 0) {
                listener.onGlobalLayout();
            } else {
                decor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
            }
        });
    }

    /**
     * Fits the dialog to the real window size: the list gets
     * {@code actual - chrome} where the chrome is the header and footer measured
     * without a cap, so the footer is always inside the card.  A window the
     * window manager clamped narrower than {@code width} (a Quick Settings
     * dialog is hosted inside the panel) is measured at the width it really
     * got, because the root is {@code match_parent} and its text has re-wrapped
     * at that width (#166).
     */
    private static void applyRealHeight(Window window, View root, View scroll, int width,
            int minHeight, int actual) {
        final Context context = root.getContext();
        final View decor = window.getDecorView();
        final int decorWidth = decor.getWidth();
        if (decorWidth > 0) {
            width = decorWidth;
        }
        final int floor = dp(context, 96);
        final int tolerance = dp(context, 2);
        final int bound = root.getResources().getDisplayMetrics().heightPixels * 4;
        setHeight(scroll, ViewGroup.LayoutParams.WRAP_CONTENT);
        final int natural = measure(root, width, bound);
        final int scrollNatural = scroll.getMeasuredHeight();
        if (natural <= actual + tolerance) {
            window.setLayout(width, Math.max(minHeight, Math.min(natural, actual)));
            return;
        }
        final int chrome = Math.max(0, natural - scrollNatural);
        final int scrollHeight = Math.max(floor, actual - chrome);
        if (scrollHeight >= scrollNatural) {
            return;
        }
        setHeight(scroll, scrollHeight);
        final int laidOut = measure(root, width, actual);
        window.setLayout(width, Math.min(laidOut, actual));
    }

    /** Measures the root at the requested width and returns its height. */
    private static int measure(View root, int width, int maxHeight) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        return root.getMeasuredHeight();
    }

    private static void setHeight(View view, int height) {
        final ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null) {
            return;
        }
        params.height = height;
        view.setLayoutParams(params);
    }

    /**
     * The height a dialog may use: the display height minus the system bars and
     * a small margin, so the rounded card never touches them.  The real window
     * insets are not known before the window is attached, and a Quick Settings
     * dialog is attached only after {@code onCreate}, so this is a conservative
     * estimate refined later by {@link #fitToRealWindow}.
     */
    private static int usableHeight(View root) {
        final int screen = root.getResources().getDisplayMetrics().heightPixels;
        final int margin = dp(root.getContext(), 48);
        WindowInsets insets = root.getRootWindowInsets();
        if (insets != null) {
            final int bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()).top
                    + insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()).bottom;
            return Math.max(dp(root.getContext(), 320), screen - bars - margin);
        }
        return Math.max(dp(root.getContext(), 320), screen - margin);
    }
}
