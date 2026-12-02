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
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import org.ashfall.parts.R;
import org.ashfall.parts.ui.Ui;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Full-screen interactive Screen Button Mapper editor over the dimmed active app.
 *
 * <p>Supports direct drag placement of virtual buttons, swipe macros, virtual
 * analog sticks and camera-swipe regions, plus M:N physical key/combo/trigger/stick
 * capture via {@code ashfall_rp5_input}'s {@code TMAP CAPTURE} stream.
 */
public final class ButtonMapperOverlay extends FrameLayout {

    private static final String TAG = "AshFallParts";

    public interface Callbacks {
        void onSaveAndExit(TouchMapProfile profile);

        void onCancelExit();
    }

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final TouchMapProfile mProfile;
    private final String mAppLabel;
    private final Callbacks mCallbacks;

    private final EditorCanvas mCanvas;
    private final TextView mEmptyHint;
    private final LinearLayout mConfirmBar;
    private final FrameLayout mInspectorHost;

    @Nullable
    private TouchMapProfile.ButtonWidget mSelectedBtn;
    @Nullable
    private TouchMapProfile.StickWidget mSelectedStick;

    private volatile boolean mListening;
    private boolean mComboMode;
    private final Set<Integer> mHeldCombo = new LinkedHashSet<>();
    @Nullable
    private Thread mCaptureThread;
    @Nullable
    private TouchMapClient mCaptureClient;

    // Live inspector views
    @Nullable
    private TextView mCapturePill;
    @Nullable
    private LinearLayout mChipsRow;

    public ButtonMapperOverlay(Context context, TouchMapProfile profile,
            String appLabel, Callbacks callbacks) {
        super(context);
        mProfile = profile.copy();
        mProfile.enabled = true;
        mAppLabel = appLabel == null || appLabel.isEmpty() ? profile.packageName : appLabel;
        mCallbacks = callbacks;

        setBackgroundColor(context.getColor(R.color.overlay_mapper_scrim));
        setFocusableInTouchMode(true);

        mCanvas = new EditorCanvas(context);
        addView(mCanvas, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        mEmptyHint = new TextView(context);
        mEmptyHint.setText(R.string.mapper_empty_hint);
        mEmptyHint.setTextColor(context.getColor(R.color.overlay_text_primary));
        mEmptyHint.setTextSize(13f);
        mEmptyHint.setPadding(Ui.dp(context, 16), Ui.dp(context, 10),
                Ui.dp(context, 16), Ui.dp(context, 10));
        mEmptyHint.setBackground(makePill(context.getColor(R.color.overlay_panel_bg),
                context.getColor(R.color.overlay_panel_border), 14));
        final LayoutParams hintLp = new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        addView(mEmptyHint, hintLp);

        addView(buildToolbar(context));

        mConfirmBar = buildConfirmBar(context);
        mConfirmBar.setVisibility(GONE);
        addView(mConfirmBar, new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        mInspectorHost = new FrameLayout(context);
        mInspectorHost.setVisibility(GONE);
        addView(mInspectorHost, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));

        updateEmptyHint();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopCapture();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_UP) {
            if (mListening) {
                stopCapture();
                updateCapturePillState();
                return true;
            }
            if (mInspectorHost.getVisibility() == VISIBLE) {
                clearSelection();
                return true;
            }
            saveAndExit();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private View buildToolbar(Context ctx) {
        final LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        bar.setBackground(makePill(ctx.getColor(R.color.overlay_panel_bg),
                ctx.getColor(R.color.overlay_panel_border), 20));

        final TextView title = new TextView(ctx);
        title.setText(mAppLabel);
        title.setTextColor(ctx.getColor(R.color.overlay_text_primary));
        title.setTextSize(13f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setSingleLine(true);
        title.setMaxWidth(Ui.dp(ctx, 130));
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 8), 0);
        bar.addView(title);

        bar.addView(makeToolBtn(ctx, R.string.mapper_add_button,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_text_primary), v -> addButton()));
        bar.addView(makeToolBtn(ctx, R.string.mapper_add_stick,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_text_primary), v -> addStick()));
        bar.addView(makeToolBtn(ctx, R.string.mapper_clear,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_danger), v -> showClearConfirm()));
        bar.addView(makeToolBtn(ctx, R.string.mapper_save_exit,
                ctx.getColor(R.color.overlay_accent),
                ctx.getColor(R.color.overlay_chip_active_text), v -> saveAndExit()));

        final LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Ui.dp(ctx, 10);
        bar.setLayoutParams(lp);
        return bar;
    }

    private LinearLayout buildConfirmBar(Context ctx) {
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 8), Ui.dp(ctx, 14), Ui.dp(ctx, 8));
        box.setBackground(makePill(ctx.getColor(R.color.overlay_panel_bg),
                ctx.getColor(R.color.overlay_danger), 16));
        final LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Ui.dp(ctx, 60);
        box.setLayoutParams(lp);

        final TextView msg = new TextView(ctx);
        msg.setText(ctx.getString(R.string.mapper_clear_confirm_title, mAppLabel));
        msg.setTextColor(ctx.getColor(R.color.overlay_text_primary));
        msg.setTextSize(12f);
        msg.setPadding(0, 0, Ui.dp(ctx, 10), 0);
        box.addView(msg);

        box.addView(makeToolBtn(ctx, R.string.cancel,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_text_primary),
                v -> mConfirmBar.setVisibility(GONE)));
        box.addView(makeToolBtn(ctx, R.string.mapper_clear,
                ctx.getColor(R.color.overlay_danger),
                ctx.getColor(R.color.overlay_text_primary), v -> {
                    mConfirmBar.setVisibility(GONE);
                    clearSelection();
                    mProfile.buttons.clear();
                    mProfile.sticks.clear();
                    updateEmptyHint();
                    mCanvas.invalidate();
                }));
        return box;
    }

    private View makeToolBtn(Context ctx, int textRes, int bg, int fg, OnClickListener l) {
        final TextView tv = new TextView(ctx);
        tv.setText(textRes);
        tv.setTextColor(fg);
        tv.setTextSize(12f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        tv.setBackground(makePill(bg, 0, 12));
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(Ui.dp(ctx, 6));
        tv.setLayoutParams(lp);
        tv.setOnClickListener(l);
        return tv;
    }

    private void showClearConfirm() {
        if (mProfile.isEmpty()) {
            return;
        }
        mConfirmBar.setVisibility(mConfirmBar.getVisibility() == VISIBLE ? GONE : VISIBLE);
    }

    private void addButton() {
        final TouchMapProfile.ButtonWidget b = new TouchMapProfile.ButtonWidget();
        b.id = mProfile.allocateId();
        final int idx = mProfile.buttons.size();
        b.xNorm = clamp01(0.55f + (idx % 4) * 0.06f);
        b.yNorm = clamp01(0.50f + ((idx / 4) % 3) * 0.08f);
        b.x2Norm = clamp01(b.xNorm + 0.14f);
        b.y2Norm = b.yNorm;
        mProfile.buttons.add(b);
        selectButton(b);
        updateEmptyHint();
        mCanvas.invalidate();
        // Immediately enter listen mode so adding + pressing a button is 1-step smooth.
        startCapture();
    }

    private void addStick() {
        final TouchMapProfile.StickWidget s = new TouchMapProfile.StickWidget();
        s.id = mProfile.allocateId();
        final boolean hasLeft = hasStick(TouchMapProfile.STICK_LEFT);
        if (!hasLeft) {
            s.stickId = TouchMapProfile.STICK_LEFT;
            s.mode = TouchMapProfile.StickMode.PAD;
            s.cxNorm = 0.22f;
            s.cyNorm = 0.68f;
        } else {
            s.stickId = TouchMapProfile.STICK_RIGHT;
            s.mode = TouchMapProfile.StickMode.CAMERA;
            s.cxNorm = 0.75f;
            s.cyNorm = 0.50f;
        }
        mProfile.sticks.add(s);
        selectStick(s);
        updateEmptyHint();
        mCanvas.invalidate();
    }

    private boolean hasStick(int stickId) {
        for (TouchMapProfile.StickWidget s : mProfile.sticks) {
            if (s.stickId == stickId) {
                return true;
            }
        }
        return false;
    }

    private void saveAndExit() {
        stopCapture();
        Toast.makeText(getContext(),
                getContext().getString(R.string.mapper_saved_toast, mAppLabel),
                Toast.LENGTH_SHORT).show();
        if (mCallbacks != null) {
            mCallbacks.onSaveAndExit(mProfile);
        }
    }

    private void updateEmptyHint() {
        mEmptyHint.setVisibility(mProfile.isEmpty() ? VISIBLE : GONE);
    }

    private void clearSelection() {
        stopCapture();
        mSelectedBtn = null;
        mSelectedStick = null;
        mInspectorHost.removeAllViews();
        mInspectorHost.setVisibility(GONE);
        mCanvas.invalidate();
    }

    private void selectButton(TouchMapProfile.ButtonWidget btn) {
        stopCapture();
        mSelectedBtn = btn;
        mSelectedStick = null;
        showInspector(btn.xNorm);
        mCanvas.invalidate();
    }

    private void selectStick(TouchMapProfile.StickWidget stick) {
        stopCapture();
        mSelectedStick = stick;
        mSelectedBtn = null;
        showInspector(stick.cxNorm);
        mCanvas.invalidate();
    }

    private void showInspector(float widgetXNorm) {
        final Context ctx = getContext();
        mInspectorHost.removeAllViews();
        mInspectorHost.setVisibility(VISIBLE);

        final ScrollView scroll = new ScrollView(ctx);
        scroll.setBackground(makePill(ctx.getColor(R.color.overlay_panel_bg),
                ctx.getColor(R.color.overlay_panel_border), 16));
        scroll.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));

        final LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col);

        if (mSelectedBtn != null) {
            buildButtonInspector(ctx, col, mSelectedBtn);
        } else if (mSelectedStick != null) {
            buildStickInspector(ctx, col, mSelectedStick);
        }

        // Place inspector on the opposite side of the selected widget.
        final int gravity = Gravity.BOTTOM
                | (widgetXNorm < 0.5f ? Gravity.END : Gravity.START);
        final LayoutParams lp = new LayoutParams(Ui.dp(ctx, 300),
                LayoutParams.WRAP_CONTENT, gravity);
        final int margin = Ui.dp(ctx, 12);
        lp.setMargins(margin, Ui.dp(ctx, 58), margin, margin);
        mInspectorHost.addView(scroll, lp);
    }

    private void buildButtonInspector(Context ctx, LinearLayout col,
            TouchMapProfile.ButtonWidget btn) {
        // Capture pill
        mCapturePill = new TextView(ctx);
        mCapturePill.setTextSize(12f);
        mCapturePill.setTypeface(null, android.graphics.Typeface.BOLD);
        mCapturePill.setGravity(Gravity.CENTER);
        mCapturePill.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 8), Ui.dp(ctx, 10), Ui.dp(ctx, 8));
        mCapturePill.setOnClickListener(v -> {
            if (mListening) {
                stopCapture();
            } else {
                startCapture();
            }
            updateCapturePillState();
        });
        col.addView(mCapturePill);
        updateCapturePillState();

        // Combo chord toggle
        final LinearLayout comboRow = new LinearLayout(ctx);
        comboRow.setOrientation(LinearLayout.HORIZONTAL);
        comboRow.setGravity(Gravity.CENTER_VERTICAL);
        comboRow.setPadding(0, Ui.dp(ctx, 6), 0, 0);
        final TextView comboLbl = new TextView(ctx);
        comboLbl.setText(R.string.mapper_combo_mode);
        comboLbl.setTextColor(ctx.getColor(R.color.overlay_text_secondary));
        comboLbl.setTextSize(12f);
        comboLbl.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final Switch comboSw = new Switch(ctx);
        comboSw.setChecked(mComboMode);
        comboSw.setOnCheckedChangeListener((b, c) -> {
            mComboMode = c;
            mHeldCombo.clear();
        });
        comboRow.addView(comboLbl);
        comboRow.addView(comboSw);
        col.addView(comboRow);

        // Bound physical key chips (M:N removable)
        final HorizontalScrollView chipsScroll = new HorizontalScrollView(ctx);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 4));
        mChipsRow = new LinearLayout(ctx);
        mChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsScroll.addView(mChipsRow);
        col.addView(chipsScroll);
        rebuildChips(btn);

        // Mode selector
        addSectionLabel(ctx, col, R.string.mapper_mode_label);
        final LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        addModeChip(ctx, modeRow, R.string.mapper_mode_hold,
                btn.mode == TouchMapProfile.ButtonMode.HOLD, v -> {
                    btn.mode = TouchMapProfile.ButtonMode.HOLD;
                    showInspector(btn.xNorm);
                    mCanvas.invalidate();
                });
        addModeChip(ctx, modeRow, R.string.mapper_mode_turbo,
                btn.mode == TouchMapProfile.ButtonMode.TURBO, v -> {
                    btn.mode = TouchMapProfile.ButtonMode.TURBO;
                    if (btn.paramMs < 40) {
                        btn.paramMs = 100;
                    }
                    showInspector(btn.xNorm);
                    mCanvas.invalidate();
                });
        addModeChip(ctx, modeRow, R.string.mapper_mode_swipe,
                btn.mode == TouchMapProfile.ButtonMode.SWIPE, v -> {
                    btn.mode = TouchMapProfile.ButtonMode.SWIPE;
                    if (btn.paramMs < 50) {
                        btn.paramMs = 150;
                    }
                    showInspector(btn.xNorm);
                    mCanvas.invalidate();
                });
        col.addView(modeRow);

        // Size slider (18..64 dp)
        addSlider(ctx, col, R.string.mapper_size_label, 18, 64, btn.radiusDp, v -> {
            btn.radiusDp = v;
            mCanvas.invalidate();
        });

        // Turbo rate / Swipe duration
        if (btn.mode == TouchMapProfile.ButtonMode.TURBO) {
            addSlider(ctx, col, R.string.mapper_rate_label, 40, 500, btn.paramMs,
                    v -> btn.paramMs = v);
        } else if (btn.mode == TouchMapProfile.ButtonMode.SWIPE) {
            addSlider(ctx, col, R.string.mapper_swipe_ms_label, 50, 800, btn.paramMs,
                    v -> btn.paramMs = v);
        }

        // Trigger threshold (when L2/R2 bound)
        if (btn.hasTrigger()) {
            addSlider(ctx, col, R.string.mapper_thresh_label, 20, 240, btn.triggerThresh,
                    v -> btn.triggerThresh = v);
        }

        // Pass-through toggle
        addPassthroughRow(ctx, col, btn.passthrough, v -> btn.passthrough = v);

        // Actions: Duplicate / Delete / Done
        addActionRow(ctx, col,
                v -> {
                    final TouchMapProfile.ButtonWidget copy = btn.copy(mProfile.allocateId());
                    copy.xNorm = clamp01(copy.xNorm + 0.05f);
                    copy.yNorm = clamp01(copy.yNorm + 0.05f);
                    mProfile.buttons.add(copy);
                    selectButton(copy);
                    mCanvas.invalidate();
                },
                v -> {
                    mProfile.buttons.remove(btn);
                    clearSelection();
                    updateEmptyHint();
                },
                v -> clearSelection());
    }

    private void buildStickInspector(Context ctx, LinearLayout col,
            TouchMapProfile.StickWidget st) {
        mCapturePill = new TextView(ctx);
        mCapturePill.setTextSize(12f);
        mCapturePill.setTypeface(null, android.graphics.Typeface.BOLD);
        mCapturePill.setGravity(Gravity.CENTER);
        mCapturePill.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 8), Ui.dp(ctx, 10), Ui.dp(ctx, 8));
        mCapturePill.setOnClickListener(v -> {
            if (mListening) {
                stopCapture();
            } else {
                startCapture();
            }
            updateCapturePillState();
        });
        col.addView(mCapturePill);
        updateCapturePillState();

        // Quick Left / Right stick switch chips
        final LinearLayout stickRow = new LinearLayout(ctx);
        stickRow.setOrientation(LinearLayout.HORIZONTAL);
        stickRow.setPadding(0, Ui.dp(ctx, 6), 0, 0);
        addModeChip(ctx, stickRow, R.string.mapper_stick_left,
                st.stickId == TouchMapProfile.STICK_LEFT, v -> {
                    st.stickId = TouchMapProfile.STICK_LEFT;
                    showInspector(st.cxNorm);
                    mCanvas.invalidate();
                });
        addModeChip(ctx, stickRow, R.string.mapper_stick_right,
                st.stickId == TouchMapProfile.STICK_RIGHT, v -> {
                    st.stickId = TouchMapProfile.STICK_RIGHT;
                    showInspector(st.cxNorm);
                    mCanvas.invalidate();
                });
        col.addView(stickRow);

        // Mode: Virtual Stick vs Camera Swipe
        addSectionLabel(ctx, col, R.string.mapper_mode_label);
        final LinearLayout modeRow = new LinearLayout(ctx);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        addModeChip(ctx, modeRow, R.string.mapper_mode_stick_pad,
                st.mode == TouchMapProfile.StickMode.PAD, v -> {
                    st.mode = TouchMapProfile.StickMode.PAD;
                    showInspector(st.cxNorm);
                    mCanvas.invalidate();
                });
        addModeChip(ctx, modeRow, R.string.mapper_mode_stick_cam,
                st.mode == TouchMapProfile.StickMode.CAMERA, v -> {
                    st.mode = TouchMapProfile.StickMode.CAMERA;
                    showInspector(st.cxNorm);
                    mCanvas.invalidate();
                });
        col.addView(modeRow);

        addSlider(ctx, col, R.string.mapper_size_label, 400, 3500, st.radiusNorm, v -> {
            st.radiusNorm = v;
            mCanvas.invalidate();
        });
        addSlider(ctx, col, R.string.mapper_deadzone_label, 0, 40, st.deadzonePct,
                v -> st.deadzonePct = v);
        if (st.mode == TouchMapProfile.StickMode.CAMERA) {
            addSlider(ctx, col, R.string.mapper_sensitivity_label, 10, 200, st.sensitivity,
                    v -> st.sensitivity = v);
        }

        addPassthroughRow(ctx, col, st.passthrough, v -> st.passthrough = v);

        addActionRow(ctx, col,
                v -> {
                    final TouchMapProfile.StickWidget copy = st.copy(mProfile.allocateId());
                    copy.cxNorm = clamp01(copy.cxNorm + 0.05f);
                    mProfile.sticks.add(copy);
                    selectStick(copy);
                    mCanvas.invalidate();
                },
                v -> {
                    mProfile.sticks.remove(st);
                    clearSelection();
                    updateEmptyHint();
                },
                v -> clearSelection());
    }

    private void rebuildChips(TouchMapProfile.ButtonWidget btn) {
        if (mChipsRow == null) {
            return;
        }
        mChipsRow.removeAllViews();
        final Context ctx = getContext();
        for (int i = 0; i < btn.bindings.size(); i++) {
            final TouchMapProfile.KeyChord chord = btn.bindings.get(i);
            final int idx = i;
            final TextView chip = new TextView(ctx);
            chip.setText(chord.label() + "  ✕");
            chip.setTextColor(ctx.getColor(R.color.overlay_text_primary));
            chip.setTextSize(11f);
            chip.setTypeface(null, android.graphics.Typeface.BOLD);
            chip.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 4));
            chip.setBackground(makePill(ctx.getColor(R.color.overlay_accent_soft),
                    ctx.getColor(R.color.overlay_accent), 10));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.setMarginStart(Ui.dp(ctx, 6));
            }
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                btn.bindings.remove(idx);
                showInspector(btn.xNorm);
                mCanvas.invalidate();
            });
            mChipsRow.addView(chip);
        }
    }

    private void updateCapturePillState() {
        if (mCapturePill == null) {
            return;
        }
        final Context ctx = getContext();
        if (mListening) {
            mCapturePill.setText(R.string.mapper_listen_active);
            mCapturePill.setTextColor(ctx.getColor(R.color.overlay_accent));
            mCapturePill.setBackground(makePill(ctx.getColor(R.color.overlay_accent_soft),
                    ctx.getColor(R.color.overlay_accent), 12));
        } else {
            mCapturePill.setText(R.string.mapper_listen_prompt);
            mCapturePill.setTextColor(ctx.getColor(R.color.overlay_text_primary));
            mCapturePill.setBackground(makePill(ctx.getColor(R.color.overlay_chip_bg),
                    ctx.getColor(R.color.overlay_panel_border), 12));
        }
    }

    private void addSectionLabel(Context ctx, LinearLayout col, int textRes) {
        final TextView tv = new TextView(ctx);
        tv.setText(textRes);
        tv.setTextColor(ctx.getColor(R.color.overlay_text_secondary));
        tv.setTextSize(11f);
        tv.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 4));
        col.addView(tv);
    }

    private void addModeChip(Context ctx, LinearLayout row, int textRes,
            boolean active, OnClickListener l) {
        final TextView tv = new TextView(ctx);
        tv.setText(textRes);
        tv.setTextSize(11f);
        tv.setTypeface(null, active ? android.graphics.Typeface.BOLD
                : android.graphics.Typeface.NORMAL);
        tv.setTextColor(ctx.getColor(active
                ? R.color.overlay_chip_active_text : R.color.overlay_text_primary));
        tv.setBackground(makePill(ctx.getColor(active
                ? R.color.overlay_chip_active : R.color.overlay_chip_bg), 0, 10));
        tv.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 5), Ui.dp(ctx, 8), Ui.dp(ctx, 5));
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Ui.dp(ctx, 6));
        tv.setLayoutParams(lp);
        tv.setOnClickListener(l);
        row.addView(tv);
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private interface BoolConsumer {
        void accept(boolean value);
    }

    private void addSlider(Context ctx, LinearLayout col, int fmtRes, int min, int max,
            int current, IntConsumer onChange) {
        final TextView lbl = new TextView(ctx);
        lbl.setText(ctx.getString(fmtRes, current));
        lbl.setTextColor(ctx.getColor(R.color.overlay_text_secondary));
        lbl.setTextSize(11f);
        lbl.setPadding(0, Ui.dp(ctx, 6), 0, 0);
        col.addView(lbl);

        final SeekBar bar = new SeekBar(ctx);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, current - min)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                final int v = min + progress;
                lbl.setText(ctx.getString(fmtRes, v));
                if (fromUser) {
                    onChange.accept(v);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        col.addView(bar);
    }

    private void addPassthroughRow(Context ctx, LinearLayout col, boolean current,
            BoolConsumer onChange) {
        final LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6));
        final TextView lbl = new TextView(ctx);
        lbl.setText(R.string.mapper_passthrough);
        lbl.setTextColor(ctx.getColor(R.color.overlay_text_primary));
        lbl.setTextSize(12f);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(ctx);
        sw.setChecked(current);
        sw.setOnCheckedChangeListener((b, c) -> onChange.accept(c));
        row.addView(lbl);
        row.addView(sw);
        col.addView(row);
    }

    private void addActionRow(Context ctx, LinearLayout col, OnClickListener onDup,
            OnClickListener onDel, OnClickListener onDone) {
        final LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, Ui.dp(ctx, 6), 0, 0);
        row.addView(makeToolBtn(ctx, R.string.mapper_duplicate,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_text_primary), onDup));
        row.addView(makeToolBtn(ctx, R.string.mapper_delete,
                ctx.getColor(R.color.overlay_chip_bg),
                ctx.getColor(R.color.overlay_danger), onDel));
        row.addView(makeToolBtn(ctx, R.string.done,
                ctx.getColor(R.color.overlay_accent),
                ctx.getColor(R.color.overlay_chip_active_text), onDone));
        col.addView(row);
    }

    // ---- Hardware capture socket stream (TMAP CAPTURE ON/OFF) ----------------

    private void startCapture() {
        stopCapture();
        mHeldCombo.clear();
        mListening = true;
        updateCapturePillState();

        mCaptureThread = new Thread(() -> {
            try {
                final TouchMapClient client = TouchMapClient.open();
                mCaptureClient = client;
                client.command("TMAP CAPTURE ON");
                client.setTimeoutMs(400);
                while (mListening) {
                    try {
                        final String pkt = client.readPacket();
                        handleCapturePacket(pkt);
                    } catch (java.net.SocketTimeoutException ignored) {
                    }
                }
                try {
                    client.command("TMAP CAPTURE OFF");
                } catch (IOException ignored) {
                }
                client.close();
            } catch (IOException e) {
                Log.w(TAG, "touchmap: capture failed", e);
                mMain.post(() -> {
                    mListening = false;
                    updateCapturePillState();
                });
            } finally {
                mCaptureClient = null;
            }
        }, "ashfall-tmap-capture");
        mCaptureThread.start();
    }

    private void stopCapture() {
        mListening = false;
        final TouchMapClient client = mCaptureClient;
        if (client != null) {
            try {
                client.close();
            } catch (IOException ignored) {
            }
        }
        final Thread t = mCaptureThread;
        mCaptureThread = null;
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
        }
    }

    private void handleCapturePacket(String packet) {
        if (packet == null || packet.isEmpty()) {
            return;
        }
        for (String line : packet.split("\n")) {
            final String[] parts = line.trim().split("\\s+");
            if (parts.length >= 4 && "CAPTURE".equals(parts[0]) && "KEY".equals(parts[1])) {
                try {
                    final int code = Integer.parseInt(parts[2]);
                    final boolean down = Integer.parseInt(parts[3]) != 0;
                    mMain.post(() -> onCapturedKey(code, down));
                } catch (NumberFormatException ignored) {
                }
            } else if (parts.length >= 3 && "CAPTURE".equals(parts[0])
                    && "STICK".equals(parts[1])) {
                try {
                    final int stickId = Integer.parseInt(parts[2]);
                    mMain.post(() -> onCapturedStick(stickId));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    private void onCapturedKey(int code, boolean down) {
        if (!mListening || mSelectedBtn == null) {
            return;
        }
        if (!mComboMode) {
            if (!down) {
                return;
            }
            addChordIfMissing(mSelectedBtn, new TouchMapProfile.KeyChord(code));
            stopCapture();
            showInspector(mSelectedBtn.xNorm);
            mCanvas.invalidate();
            return;
        }

        // Combo chord mode: accumulate held keys, commit on first release.
        if (down) {
            if (mHeldCombo.size() < 4) {
                mHeldCombo.add(code);
            }
        } else if (!mHeldCombo.isEmpty()) {
            final int[] arr = new int[mHeldCombo.size()];
            int i = 0;
            for (int k : mHeldCombo) {
                arr[i++] = k;
            }
            mHeldCombo.clear();
            addChordIfMissing(mSelectedBtn, new TouchMapProfile.KeyChord(arr));
            stopCapture();
            showInspector(mSelectedBtn.xNorm);
            mCanvas.invalidate();
        }
    }

    private void onCapturedStick(int stickId) {
        if (!mListening || mSelectedStick == null) {
            return;
        }
        if (stickId != TouchMapProfile.STICK_LEFT && stickId != TouchMapProfile.STICK_RIGHT) {
            return;
        }
        mSelectedStick.stickId = stickId;
        stopCapture();
        showInspector(mSelectedStick.cxNorm);
        mCanvas.invalidate();
    }

    private static void addChordIfMissing(TouchMapProfile.ButtonWidget btn,
            TouchMapProfile.KeyChord chord) {
        final String target = chord.toProtocolCsv();
        for (TouchMapProfile.KeyChord existing : btn.bindings) {
            if (existing.toProtocolCsv().equals(target)) {
                return;
            }
        }
        btn.bindings.add(chord);
    }

    private GradientDrawable makePill(int fill, int stroke, int radiusDp) {
        final GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(Ui.dp(getContext(), radiusDp));
        if (stroke != 0) {
            d.setStroke(Ui.dp(getContext(), 1.5f), stroke);
        }
        return d;
    }

    private static float clamp01(float v) {
        return Math.max(0.03f, Math.min(0.97f, v));
    }

    // ---- Interactive Canvas --------------------------------------------------

    private final class EditorCanvas extends View {

        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mSubText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mSwipePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Nullable
        private TouchMapProfile.ButtonWidget mDragBtn;
        private boolean mDragSwipeEnd;
        @Nullable
        private TouchMapProfile.StickWidget mDragStick;
        private float mDownX, mDownY;
        private float mOffsetX, mOffsetY;
        private boolean mMoved;

        EditorCanvas(Context context) {
            super(context);
            mFill.setStyle(Paint.Style.FILL);
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setStrokeWidth(Ui.dp(context, 2f));

            mText.setColor(context.getColor(R.color.overlay_text_primary));
            mText.setTextSize(Ui.sp(context, 13f));
            mText.setTextAlign(Paint.Align.CENTER);
            mText.setFakeBoldText(true);

            mSubText.setColor(context.getColor(R.color.overlay_text_secondary));
            mSubText.setTextSize(Ui.sp(context, 9f));
            mSubText.setTextAlign(Paint.Align.CENTER);

            mSwipePaint.setStyle(Paint.Style.STROKE);
            mSwipePaint.setStrokeWidth(Ui.dp(context, 2.5f));
            mSwipePaint.setColor(context.getColor(R.color.overlay_mapper_swipe_line));
            mSwipePaint.setPathEffect(new DashPathEffect(
                    new float[] {Ui.dp(context, 6), Ui.dp(context, 4)}, 0));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            final int w = getWidth();
            final int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            final Context ctx = getContext();
            final int selectedColor = ctx.getColor(R.color.overlay_mapper_selected);

            for (TouchMapProfile.StickWidget st : mProfile.sticks) {
                final float cx = st.cxNorm * w;
                final float cy = st.cyNorm * h;
                final float r = Math.min(w, h) * (st.radiusNorm / 10000f);
                final boolean sel = st == mSelectedStick;

                mFill.setColor(ctx.getColor(R.color.overlay_mapper_stick_fill));
                mStroke.setColor(sel ? selectedColor
                        : ctx.getColor(R.color.overlay_mapper_stick_stroke));
                canvas.drawCircle(cx, cy, r, mFill);
                canvas.drawCircle(cx, cy, r, mStroke);

                final String lbl = st.stickId == TouchMapProfile.STICK_LEFT
                        ? ctx.getString(R.string.mapper_stick_left)
                        : ctx.getString(R.string.mapper_stick_right);
                final String modeStr = st.mode == TouchMapProfile.StickMode.CAMERA
                        ? ctx.getString(R.string.mapper_mode_stick_cam)
                        : ctx.getString(R.string.mapper_mode_stick_pad);
                canvas.drawText(lbl, cx, cy, mText);
                canvas.drawText(modeStr, cx, cy + Ui.sp(ctx, 13f), mSubText);
            }

            for (TouchMapProfile.ButtonWidget btn : mProfile.buttons) {
                final float cx = btn.xNorm * w;
                final float cy = btn.yNorm * h;
                final float r = Ui.dp(ctx, btn.radiusDp);
                final boolean sel = btn == mSelectedBtn;

                if (btn.mode == TouchMapProfile.ButtonMode.SWIPE) {
                    final float ex = btn.x2Norm * w;
                    final float ey = btn.y2Norm * h;
                    canvas.drawLine(cx, cy, ex, ey, mSwipePaint);
                    mFill.setColor(ctx.getColor(R.color.overlay_mapper_btn_fill));
                    mStroke.setColor(ctx.getColor(R.color.overlay_mapper_swipe_line));
                    final float er = Ui.dp(ctx, 16);
                    canvas.drawCircle(ex, ey, er, mFill);
                    canvas.drawCircle(ex, ey, er, mStroke);
                    canvas.drawText(ctx.getString(R.string.mapper_swipe_end), ex,
                            ey + Ui.sp(ctx, 3.5f), mSubText);
                }

                mFill.setColor(ctx.getColor(R.color.overlay_mapper_btn_fill));
                mStroke.setColor(sel ? selectedColor
                        : ctx.getColor(R.color.overlay_mapper_btn_stroke));
                canvas.drawCircle(cx, cy, r, mFill);
                canvas.drawCircle(cx, cy, r, mStroke);

                final String label = btn.bindings.isEmpty()
                        ? ctx.getString(R.string.mapper_unassigned)
                        : btn.summaryLabel();
                canvas.drawText(label, cx, cy + Ui.sp(ctx, 4f), mText);
                if (btn.mode != TouchMapProfile.ButtonMode.HOLD) {
                    canvas.drawText(btn.mode.name(), cx, cy + r - Ui.dp(ctx, 6), mSubText);
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            final int w = getWidth();
            final int h = getHeight();
            if (w <= 0 || h <= 0) {
                return false;
            }
            final float x = event.getX();
            final float y = event.getY();

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownX = x;
                    mDownY = y;
                    mMoved = false;
                    mDragBtn = null;
                    mDragStick = null;
                    mDragSwipeEnd = false;

                    if (hitTest(x, y, w, h)) {
                        return true;
                    }
                    clearSelection();
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (mDragBtn == null && mDragStick == null) {
                        return false;
                    }
                    if (Math.hypot(x - mDownX, y - mDownY) > Ui.dp(getContext(), 6)) {
                        mMoved = true;
                    }
                    final float nx = clamp01((x + mOffsetX) / w);
                    final float ny = clamp01((y + mOffsetY) / h);
                    if (mDragBtn != null) {
                        if (mDragSwipeEnd) {
                            mDragBtn.x2Norm = nx;
                            mDragBtn.y2Norm = ny;
                        } else {
                            mDragBtn.xNorm = nx;
                            mDragBtn.yNorm = ny;
                        }
                    } else if (mDragStick != null) {
                        mDragStick.cxNorm = nx;
                        mDragStick.cyNorm = ny;
                    }
                    invalidate();
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!mMoved) {
                        if (mDragBtn != null) {
                            selectButton(mDragBtn);
                        } else if (mDragStick != null) {
                            selectStick(mDragStick);
                        }
                    } else if (mDragBtn != null && mDragBtn == mSelectedBtn) {
                        showInspector(mDragBtn.xNorm);
                    } else if (mDragStick != null && mDragStick == mSelectedStick) {
                        showInspector(mDragStick.cxNorm);
                    }
                    mDragBtn = null;
                    mDragStick = null;
                    mDragSwipeEnd = false;
                    return true;
            }
            return super.onTouchEvent(event);
        }

        private boolean hitTest(float x, float y, int w, int h) {
            // Check buttons & swipe endpoints first (on top of sticks).
            for (int i = mProfile.buttons.size() - 1; i >= 0; i--) {
                final TouchMapProfile.ButtonWidget btn = mProfile.buttons.get(i);
                if (btn.mode == TouchMapProfile.ButtonMode.SWIPE) {
                    final float ex = btn.x2Norm * w;
                    final float ey = btn.y2Norm * h;
                    if (Math.hypot(x - ex, y - ey) <= Ui.dp(getContext(), 22)) {
                        mDragBtn = btn;
                        mDragSwipeEnd = true;
                        mOffsetX = ex - x;
                        mOffsetY = ey - y;
                        return true;
                    }
                }
                final float cx = btn.xNorm * w;
                final float cy = btn.yNorm * h;
                final float r = Math.max(Ui.dp(getContext(), btn.radiusDp), Ui.dp(getContext(), 28));
                if (Math.hypot(x - cx, y - cy) <= r) {
                    mDragBtn = btn;
                    mDragSwipeEnd = false;
                    mOffsetX = cx - x;
                    mOffsetY = cy - y;
                    return true;
                }
            }
            for (int i = mProfile.sticks.size() - 1; i >= 0; i--) {
                final TouchMapProfile.StickWidget st = mProfile.sticks.get(i);
                final float cx = st.cxNorm * w;
                final float cy = st.cyNorm * h;
                final float r = Math.min(w, h) * (st.radiusNorm / 10000f);
                if (Math.hypot(x - cx, y - cy) <= r) {
                    mDragStick = st;
                    mOffsetX = cx - x;
                    mOffsetY = cy - y;
                    return true;
                }
            }
            return false;
        }
    }
}
