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

package org.ashfall.parts.qs;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import org.ashfall.parts.PointerService;
import org.ashfall.parts.R;
import org.ashfall.parts.hw.Displays;
import org.ashfall.parts.hw.Pad;
import org.ashfall.parts.ipc.FusionClient;
import org.ashfall.parts.ui.Ui;

import java.util.Collections;
import java.util.List;

/**
 * The Fusion Quick Settings dialog: the main switch, the connected pads with
 * their layout picker, Rescan and a link to the Controller page.
 *
 * <p>The pad rows come from {@code FUSION STATUS} (docs/phase6.md §9.8).  The
 * layout options expand in place: a second dialog window would be drawn behind
 * the Quick Settings window and could not be reached (the Lighting dialog keeps
 * its picker inline for the same reason).
 *
 * <p>The last row is the external-display **desktop pointer** switch (#131): it
 * is not a Fusion setting, it writes {@code persist.ashfall.pad.pointer}, the
 * only switch the input daemon reads for the second uinput pointer device.  It
 * has no target on the internal panel, so it is only enabled while a real
 * presentation display is attached and awake ({@link Displays#hasExternal},
 * which excludes this app's own virtual capture display, overlays and casts,
 * #237); a stale "on" value is cleared instead of turning the pad into a mouse
 * with nothing to point at.
 *
 * <p>While the switch is on, {@link PointerService} keeps enforcing that: the
 * dialog is not the only guard any more (#238).
 */
public class FusionDialog extends Dialog {

    public interface Listener {
        /** A setting changed; the tile refreshes its label and state. */
        void onChanged();

        /** "More settings": open the Controller page. */
        void onMoreSettings();
    }

    private static final long TICK_MS = 2000;

    private final Listener mListener;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            refreshAsync();
            mHandler.postDelayed(this, TICK_MS);
        }
    };

    private Switch mSwitch;
    private Switch mSeparateSwitch;
    private View mClearSlots;
    private Switch mPointerSwitch;
    private TextView mPointerSummary;
    private TextView mState;
    private RadioGroup mTriggerGroup;
    private LinearLayout mPads;
    private boolean mUpdating;
    private volatile boolean mFetching;
    private String mSignature = "";
    private String mExpandedKey;

    public FusionDialog(@NonNull Context context, Listener listener) {
        super(context, R.style.Theme_AshFall_QsDialog);
        mListener = listener;
        setCanceledOnTouchOutside(true);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setContentView(R.layout.fusion_qs_dialog);

        mSwitch = findViewById(R.id.fusion_qs_switch);
        mState = findViewById(R.id.fusion_qs_state);
        mTriggerGroup = findViewById(R.id.fusion_qs_trigger_mode);
        mSeparateSwitch = findViewById(R.id.fusion_qs_separate_switch);
        mPads = findViewById(R.id.fusion_qs_pads);
        mClearSlots = findViewById(R.id.fusion_qs_clear_slots);
        mPointerSwitch = findViewById(R.id.fusion_qs_pointer_switch);
        mPointerSummary = findViewById(R.id.fusion_qs_pointer_summary);

        mSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (mUpdating) {
                return;
            }
            FusionClient.setOn(checked);
            updateState(null);
            apply(checked ? "FUSION ON" : "FUSION OFF", 0);
        });
        if (mSeparateSwitch != null) {
            mSeparateSwitch.setOnCheckedChangeListener((button, checked) -> {
                if (mUpdating) {
                    return;
                }
                FusionClient.setSeparateBuiltin(checked);
                apply("FUSION SEPARATE " + (checked ? "1" : "0"), 0);
            });
        }
        if (mClearSlots != null) {
            mClearSlots.setOnClickListener(view ->
                    apply("FUSION CLEAR_SLOTS", R.string.fusion_clear_slots_done));
        }
        findViewById(R.id.fusion_qs_rescan).setOnClickListener(
                view -> apply("FUSION RESCAN", R.string.fusion_rescan_done));
        findViewById(R.id.fusion_qs_more).setOnClickListener(view -> {
            if (mListener != null) {
                mListener.onMoreSettings();
            }
            dismiss();
        });
        findViewById(R.id.fusion_qs_done).setOnClickListener(view -> dismiss());

        mPointerSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (mUpdating) {
                return;
            }
            if (checked && !Displays.hasExternal(getContext())) {
                /* No target: refuse the switch instead of consuming the pad's
                 * sticks with nothing to point at. */
                updatePointer();
                return;
            }
            Pad.setPointer(checked);
            if (checked) {
                /* Keep guarding after the dialog closes: the service clears the
                 * switch if the display goes away (#238).  A refused start
                 * clears it here. */
                PointerService.start(getContext());
            } else {
                PointerService.stop(getContext());
            }
            if (mListener != null) {
                mListener.onChanged();
            }
            updatePointer();
        });

        if (mTriggerGroup != null) {
            mTriggerGroup.setOnCheckedChangeListener((group, checkedId) -> {
                if (mUpdating) {
                    return;
                }
                final String mode;
                if (checkedId == R.id.fusion_qs_trigger_digital) {
                    mode = Pad.TRIGGER_DIGITAL;
                } else if (checkedId == R.id.fusion_qs_trigger_both) {
                    mode = Pad.TRIGGER_BOTH;
                } else {
                    mode = Pad.TRIGGER_ANALOG;
                }
                Pad.setTriggerMode(mode);
                if (mListener != null) {
                    mListener.onChanged();
                }
            });
        }

        updateState(FusionClient.cache());
        updateTriggerMode();
        rebuild(FusionClient.cache());
        updatePointer();
        fitWindow();
        mSwitch.requestFocus();
    }

    /**
     * Sizes the dialog after the runtime rows exist (and again whenever one
     * expands), with the same contract as {@code Ui.fitDialog()}: the card is
     * measured at its natural height, clamped to 85 % of the display, and only
     * the {@code ScrollView} gets the space the fixed header and footer leave
     * over.
     *
     * <p>Unlike {@code Ui.fitDialog()} it measures the natural height without
     * the cap first.  That helper measures the root at the 85 % cap, so once the
     * expanded pad list reaches the cap the measured height equals the target
     * and the {@code ScrollView} keeps {@code wrap_content}, which pushes the
     * footer out of the window (#156 §16).
     *
     * <p>The width comes from {@code R.dimen.dialog_width}, the same dimen the
     * layout root is sized from, so the card and its content agree (#166).
     *
     * <p>The display height comes from the window manager's maximum window
     * metrics, not from the dialog context's {@code DisplayMetrics}.  A
     * {@code TileService} context can keep the orientation it was created in;
     * when that reports the portrait height while the dialog is drawn in
     * landscape, the 85 % cap is larger than the screen and the centred card is
     * clipped at the top (switch) and bottom (Done) — the #156 §16 report.
     */
    private void fitWindow() {
        final Window window = getWindow();
        if (window == null) {
            return;
        }
        final View root = findViewById(R.id.fusion_qs_root);
        final View scroll = findViewById(R.id.fusion_qs_scroll);
        if (root == null || scroll == null) {
            return;
        }
        final Context context = getContext();
        final int width = Ui.dialogWidth(context);
        final int screen = displayHeightPx();
        final int minHeight = Ui.dp(context, 280);
        final int maxHeight = Math.max(minHeight, Math.round(screen * 0.85f));

        final ViewGroup.LayoutParams params = scroll.getLayoutParams();
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        scroll.setLayoutParams(params);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int natural = root.getMeasuredHeight();
        final int target = Math.min(Math.max(natural, minHeight), maxHeight);
        if (natural > maxHeight) {
            final int chrome = Math.max(0, natural - scroll.getMeasuredHeight());
            params.height = Math.max(Ui.dp(context, 120), target - chrome);
            scroll.setLayoutParams(params);
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(target, View.MeasureSpec.AT_MOST));
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        window.setLayout(width, target);
    }

    /**
     * The display height in the window's current rotation.  The service
     * context's resources are not authoritative here (see {@link #fitWindow()}).
     */
    private int displayHeightPx() {
        try {
            final WindowManager wm =
                    (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                return wm.getMaximumWindowMetrics().getBounds().height();
            }
        } catch (RuntimeException ignored) {
            // Fall back to the context metrics below.
        }
        return getContext().getResources().getDisplayMetrics().heightPixels;
    }

    @Override
    protected void onStart() {
        super.onStart();
        mHandler.removeCallbacks(mTick);
        mHandler.post(mTick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        mHandler.removeCallbacks(mTick);
    }

    private void refreshAsync() {
        if (mFetching) {
            return;
        }
        mFetching = true;
        new Thread(() -> {
            final FusionClient.Status status = FusionClient.query();
            mHandler.post(() -> {
                mFetching = false;
                if (!isShowing()) {
                    return;
                }
                updateState(status);
                updateTriggerMode();
                rebuild(status);
                updatePointer();
            });
        }, "ashfall-fusion-dialog").start();
    }

    private void updateState(FusionClient.Status status) {
        if (mSwitch == null) {
            return;
        }
        mUpdating = true;
        try {
            final boolean on = FusionClient.isOn();
            mSwitch.setChecked(on);
            if (mSeparateSwitch != null) {
                mSeparateSwitch.setEnabled(on);
                mSeparateSwitch.setChecked(FusionClient.isSeparateBuiltin());
            }
        } finally {
            mUpdating = false;
        }
        mState.setText(FusionClient.stateText(getContext(), status));
    }

    private void updateTriggerMode() {
        if (mTriggerGroup == null) {
            return;
        }
        final String mode = Pad.triggerMode();
        final int targetId;
        if (Pad.TRIGGER_DIGITAL.equals(mode)) {
            targetId = R.id.fusion_qs_trigger_digital;
        } else if (Pad.TRIGGER_BOTH.equals(mode)) {
            targetId = R.id.fusion_qs_trigger_both;
        } else {
            targetId = R.id.fusion_qs_trigger_analog;
        }
        if (mTriggerGroup.getCheckedRadioButtonId() == targetId) {
            return;
        }
        mUpdating = true;
        try {
            mTriggerGroup.check(targetId);
        } finally {
            mUpdating = false;
        }
    }

    /**
     * Mirrors {@code persist.ashfall.pad.pointer} and the display state into the
     * row.  Without a presentation display the switch is disabled and a stored
     * "on" is cleared, so unplugging the display cannot leave the pad's sticks
     * consumed with no cursor target.
     */
    private void updatePointer() {
        if (mPointerSwitch == null) {
            return;
        }
        final boolean external = Displays.hasExternal(getContext());
        if (!external && Pad.pointer()) {
            Pad.setPointer(false);
            PointerService.stop(getContext());
            if (mListener != null) {
                mListener.onChanged();
            }
        }
        mUpdating = true;
        try {
            mPointerSwitch.setEnabled(external);
            mPointerSwitch.setChecked(Pad.pointer());
        } finally {
            mUpdating = false;
        }
        mPointerSummary.setText(external
                ? R.string.fusion_pointer_summary
                : R.string.fusion_pointer_no_display);
    }

    /** Rebuilds the pad rows, but only when the daemon's list changed. */
    private void rebuild(FusionClient.Status status) {
        if (mPads == null) {
            return;
        }
        final boolean available = status != null && status.available;
        final boolean fusionOn = FusionClient.isOn();
        if (mClearSlots != null) {
            mClearSlots.setVisibility(available && fusionOn && status.hasWarmIdleSlots()
                    ? View.VISIBLE : View.GONE);
        }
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
            signature.append('|').append(pad.key).append(':').append(pad.layout)
                    .append(':').append(pad.slot).append(':').append(pad.pinned)
                    .append(':').append(pad.name);
        }
        if (signature.toString().equals(mSignature)) {
            return;
        }
        mSignature = signature.toString();

        mPads.removeAllViews();
        if (pads.isEmpty()) {
            final TextView note = new TextView(getContext());
            note.setText(FusionClient.padListMessage(status, fusionOn));
            note.setTextAppearance(R.style.AshFallDialogSecondary);
            mPads.addView(note);
            fitWindow();
            return;
        }
        final LayoutInflater inflater = LayoutInflater.from(getContext());
        for (FusionClient.Pad pad : pads) {
            mPads.addView(buildPadRow(inflater, pad));
        }
        fitWindow();
    }

    private View buildPadRow(LayoutInflater inflater, FusionClient.Pad pad) {
        final View row = inflater.inflate(R.layout.fusion_qs_pad, mPads, false);
        final TextView title = row.findViewById(R.id.fusion_qs_pad_title);
        final TextView summary = row.findViewById(R.id.fusion_qs_pad_summary);
        final View expand = row.findViewById(R.id.fusion_qs_pad_expand);
        final RadioGroup slotGroup = row.findViewById(R.id.fusion_qs_pad_slots);
        final RadioGroup group = row.findViewById(R.id.fusion_qs_pad_layouts);
        final TextView hint = row.findViewById(R.id.fusion_qs_pad_hint);

        title.setText(pad.name);
        final String layoutLabel = FusionClient.modeName(getContext(), pad.layout);
        summary.setText(getContext().getString(pad.pinned
                        ? R.string.fusion_qs_pad_slot_pinned_summary
                        : R.string.fusion_qs_pad_slot_summary,
                pad.slot, layoutLabel));

        final int[] slotLabels = {
                R.string.fusion_slot_auto,
                R.string.fusion_slot_p1,
                R.string.fusion_slot_p2,
                R.string.fusion_slot_p3,
                R.string.fusion_slot_p4,
        };
        final int currentSlot = pad.pinned ? pad.slot : 0;
        for (int i = 0; i < slotLabels.length; i++) {
            final RadioButton option = new RadioButton(getContext());
            option.setId(View.generateViewId());
            option.setTag(i);
            option.setText(slotLabels[i]);
            option.setTextSize(12);
            option.setPadding(0, 0, 0, 0);
            option.setChecked(i == currentSlot);
            option.setLayoutParams(new RadioGroup.LayoutParams(
                    0, Ui.dp(getContext(), 40), 1f));
            slotGroup.addView(option);
        }
        slotGroup.setOnCheckedChangeListener((radioGroup, checkedId) -> {
            if (mUpdating) {
                return;
            }
            final View checked = radioGroup.findViewById(checkedId);
            if (checked == null || !(checked.getTag() instanceof Integer)) {
                return;
            }
            final int slotVal = (Integer) checked.getTag();
            apply("FUSION SLOT " + pad.key + " " + slotVal, R.string.fusion_slot_saved);
        });

        for (int i = 0; i < FusionClient.MODES.length; i++) {
            final RadioButton option = new RadioButton(getContext());
            option.setId(View.generateViewId());
            option.setTag(FusionClient.MODES[i]);
            option.setText(FusionClient.MODE_LABELS[i]);
            option.setChecked(FusionClient.MODES[i].equals(pad.layout));
            option.setLayoutParams(new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 40)));
            group.addView(option);
        }
        group.setOnCheckedChangeListener((radioGroup, checkedId) -> {
            if (mUpdating) {
                return;
            }
            final View checked = radioGroup.findViewById(checkedId);
            if (checked == null || !(checked.getTag() instanceof String)) {
                return;
            }
            final String mode = (String) checked.getTag();
            hint.setVisibility(FusionClient.MODE_CUSTOM.equals(mode)
                    ? View.VISIBLE : View.GONE);
            final String modeLabel = getContext().getString(
                    FusionClient.MODE_LABELS[FusionClient.modeIndex(mode)]);
            summary.setText(getContext().getString(pad.pinned
                            ? R.string.fusion_qs_pad_slot_pinned_summary
                            : R.string.fusion_qs_pad_slot_summary,
                    pad.slot, modeLabel));
            FusionClient.setLayoutFor(pad.key, mode);
            apply("FUSION LAYOUT " + pad.key + " " + mode, R.string.fusion_layout_saved);
        });

        final boolean expanded = pad.key.equals(mExpandedKey);
        expand.setVisibility(expanded ? View.VISIBLE : View.GONE);
        hint.setVisibility(expanded && FusionClient.MODE_CUSTOM.equals(pad.layout)
                ? View.VISIBLE : View.GONE);
        row.findViewById(R.id.fusion_qs_pad_header).setOnClickListener(view -> {
            final boolean show = expand.getVisibility() != View.VISIBLE;
            expand.setVisibility(show ? View.VISIBLE : View.GONE);
            hint.setVisibility(show && FusionClient.MODE_CUSTOM.equals(pad.layout)
                    ? View.VISIBLE : View.GONE);
            mExpandedKey = show ? pad.key : null;
            if (show) {
                focusChecked(group);
            }
            fitWindow();
        });
        return row;
    }

    private void focusChecked(RadioGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            final View child = group.getChildAt(i);
            if (child instanceof RadioButton && ((RadioButton) child).isChecked()) {
                child.requestFocus();
                return;
            }
        }
        if (group.getChildCount() > 0) {
            group.getChildAt(0).requestFocus();
        }
    }

    /** Sends one write command and refreshes what it changed. */
    private void apply(String command, int doneMessage) {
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
                if (failed) {
                    Toast.makeText(getContext(), R.string.not_connected,
                            Toast.LENGTH_SHORT).show();
                } else if (doneMessage != 0) {
                    Toast.makeText(getContext(), doneMessage, Toast.LENGTH_SHORT).show();
                }
                if (mListener != null) {
                    mListener.onChanged();
                }
                refreshAsync();
            });
        }, "ashfall-fusion-command").start();
    }
}
