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
import android.graphics.Paint;
import android.view.View;

import androidx.annotation.Nullable;

import org.ashfall.parts.R;
import org.ashfall.parts.ui.Ui;

/**
 * Non-touchable translucent overlay displaying mapped virtual buttons and sticks
 * over the active game when the global opacity slider is above 0%.
 */
public final class GhostOverlayView extends View {

    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSubTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @Nullable
    private TouchMapProfile mProfile;
    private int mOpacityPct;

    public GhostOverlayView(Context context) {
        super(context);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        mFillPaint.setStyle(Paint.Style.FILL);
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(Ui.dp(context, 1.5f));

        mTextPaint.setColor(context.getColor(R.color.overlay_text_primary));
        mTextPaint.setTextSize(Ui.sp(context, 12f));
        mTextPaint.setTextAlign(Paint.Align.CENTER);
        mTextPaint.setFakeBoldText(true);

        mSubTextPaint.setColor(context.getColor(R.color.overlay_text_secondary));
        mSubTextPaint.setTextSize(Ui.sp(context, 9f));
        mSubTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void update(@Nullable TouchMapProfile profile, int opacityPct) {
        mProfile = profile;
        mOpacityPct = Math.max(0, Math.min(100, opacityPct));
        setAlpha(mOpacityPct / 100f);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mProfile == null || mOpacityPct <= 0) {
            return;
        }
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        final Context ctx = getContext();
        final int btnFill = ctx.getColor(R.color.overlay_mapper_btn_fill);
        final int btnStroke = ctx.getColor(R.color.overlay_mapper_btn_stroke);
        final int stickFill = ctx.getColor(R.color.overlay_mapper_stick_fill);
        final int stickStroke = ctx.getColor(R.color.overlay_mapper_stick_stroke);

        for (TouchMapProfile.StickWidget st : mProfile.sticks) {
            final float cx = st.cxNorm * w;
            final float cy = st.cyNorm * h;
            final float r = Math.min(w, h) * (st.radiusNorm / 10000f);
            mFillPaint.setColor(stickFill);
            mStrokePaint.setColor(stickStroke);
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r, mStrokePaint);
            final String lbl = st.stickId == TouchMapProfile.STICK_LEFT
                    ? ctx.getString(R.string.mapper_stick_left)
                    : (st.stickId == TouchMapProfile.STICK_RIGHT
                            ? ctx.getString(R.string.mapper_stick_right)
                            : "?");
            canvas.drawText(lbl, cx, cy + mTextPaint.getTextSize() * 0.35f, mTextPaint);
        }

        for (TouchMapProfile.ButtonWidget btn : mProfile.buttons) {
            final float cx = btn.xNorm * w;
            final float cy = btn.yNorm * h;
            final float r = Ui.dp(ctx, btn.radiusDp);
            mFillPaint.setColor(btnFill);
            mStrokePaint.setColor(btnStroke);
            canvas.drawCircle(cx, cy, r, mFillPaint);
            canvas.drawCircle(cx, cy, r, mStrokePaint);
            canvas.drawText(btn.summaryLabel(), cx, cy + mTextPaint.getTextSize() * 0.35f,
                    mTextPaint);
        }
    }
}
