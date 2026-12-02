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
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import org.ashfall.parts.R;
import org.ashfall.parts.ui.Ui;

import java.util.Locale;

/**
 * Filterable real-time telemetry graph for the Side Overlay drawer.
 *
 * <p>Plots samples from a {@link MonitorRingBuffer} with independent filter
 * toggles for Usage % (CPU & GPU), Temperature (°C), Fan speed (% & RPM),
 * and Clocks (Silver/Gold/Prime/GPU MHz).
 */
public class MonitorGraphView extends View {

    private static final float TEMP_MIN_C = 20f;
    private static final float TEMP_MAX_C = 100f;
    private static final float RPM_REF = 16000f;
    private static final float MHZ_MAX = 3000f;

    private final Paint mSeriesPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mGridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEmptyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();

    private final int mColorCpu;
    private final int mColorGpu;
    private final int mColorTemp;
    private final int mColorFanPct;
    private final int mColorFanRpm;
    private final int mColorSilver;
    private final int mColorGold;
    private final int mColorPrime;
    private final int mColorGpuClk;
    private final float mLabelGap;

    @Nullable
    private MonitorRingBuffer mBuffer;
    private boolean mShowUsage = true;
    private boolean mShowTemp = true;
    private boolean mShowFan = true;
    private boolean mShowClocks;

    public MonitorGraphView(Context context) {
        this(context, null);
    }

    public MonitorGraphView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        mColorCpu = context.getColor(R.color.overlay_series_cpu);
        mColorGpu = context.getColor(R.color.overlay_series_gpu);
        mColorTemp = context.getColor(R.color.overlay_series_temp);
        mColorFanPct = context.getColor(R.color.overlay_series_fan_pct);
        mColorFanRpm = context.getColor(R.color.overlay_series_fan_rpm);
        mColorSilver = context.getColor(R.color.overlay_series_clk_silver);
        mColorGold = context.getColor(R.color.overlay_series_clk_gold);
        mColorPrime = context.getColor(R.color.overlay_series_clk_prime);
        mColorGpuClk = context.getColor(R.color.overlay_series_clk_gpu);

        mLabelGap = Ui.dp(context, 4f);

        mSeriesPaint.setStyle(Paint.Style.STROKE);
        mSeriesPaint.setStrokeWidth(Ui.dp(context, 1.6f));
        mSeriesPaint.setStrokeCap(Paint.Cap.ROUND);
        mSeriesPaint.setStrokeJoin(Paint.Join.ROUND);

        mGridPaint.setStyle(Paint.Style.STROKE);
        mGridPaint.setStrokeWidth(Ui.dp(context, 1f));
        mGridPaint.setColor(0x22A0A8B8);

        mLabelPaint.setTextSize(Ui.sp(context, 10f));
        mLabelPaint.setColor(context.getColor(R.color.overlay_text_secondary));

        mEmptyPaint.setTextSize(Ui.sp(context, 11f));
        mEmptyPaint.setTextAlign(Paint.Align.CENTER);
        mEmptyPaint.setColor(context.getColor(R.color.overlay_text_secondary));
    }

    public void setBuffer(@Nullable MonitorRingBuffer buffer) {
        mBuffer = buffer;
        invalidate();
    }

    public void setFilters(boolean usage, boolean temp, boolean fan, boolean clocks) {
        mShowUsage = usage;
        mShowTemp = temp;
        mShowFan = fan;
        mShowClocks = clocks;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth() - getPaddingLeft() - getPaddingRight();
        final int h = getHeight() - getPaddingTop() - getPaddingBottom();
        if (w <= 0 || h <= 0) {
            return;
        }

        final Paint.FontMetrics fm = mLabelPaint.getFontMetrics();
        final float labelH = fm.descent - fm.ascent;
        final boolean hasPercent = mShowUsage || mShowFan;
        final String leftSample = hasPercent ? "100%" : (mShowTemp ? "100°C" : "3000");
        final boolean showRightTemp = mShowTemp && hasPercent;
        final boolean showRightMhz = mShowClocks && (hasPercent || mShowTemp);
        final String rightSample = showRightTemp ? "100°C" : (showRightMhz ? "3.0G" : "");

        final float plotLeft = getPaddingLeft() + mLabelPaint.measureText(leftSample) + mLabelGap;
        final float plotRight = getWidth() - getPaddingRight()
                - (rightSample.isEmpty() ? 0f : mLabelPaint.measureText(rightSample) + mLabelGap);
        final float plotTop = getPaddingTop() + labelH * 0.6f;
        final float plotBottom = getHeight() - getPaddingBottom() - labelH * 0.6f;
        if (plotRight <= plotLeft || plotBottom <= plotTop) {
            return;
        }

        // Grid + left axis labels.
        mLabelPaint.setTextAlign(Paint.Align.RIGHT);
        final float[] gridFracs = {0f, 0.5f, 1f};
        for (float f : gridFracs) {
            final float y = plotBottom - f * (plotBottom - plotTop);
            canvas.drawLine(plotLeft, y, plotRight, y, mGridPaint);
            final String lbl;
            if (hasPercent) {
                lbl = String.format(Locale.US, "%d%%", Math.round(f * 100f));
            } else if (mShowTemp) {
                lbl = String.format(Locale.US, "%d°C",
                        Math.round(TEMP_MIN_C + f * (TEMP_MAX_C - TEMP_MIN_C)));
            } else if (mShowClocks) {
                lbl = String.format(Locale.US, "%.1fG", (f * MHZ_MAX) / 1000f);
            } else {
                lbl = "";
            }
            if (!lbl.isEmpty()) {
                canvas.drawText(lbl, plotLeft - mLabelGap, y - (fm.ascent + fm.descent) / 2f,
                        mLabelPaint);
            }
        }

        // Right axis labels (Temp °C or Clocks GHz).
        if (showRightTemp || showRightMhz) {
            mLabelPaint.setTextAlign(Paint.Align.LEFT);
            for (float f : gridFracs) {
                final float y = plotBottom - f * (plotBottom - plotTop);
                final String lbl = showRightTemp
                        ? String.format(Locale.US, "%d°C",
                                Math.round(TEMP_MIN_C + f * (TEMP_MAX_C - TEMP_MIN_C)))
                        : String.format(Locale.US, "%.1fG", (f * MHZ_MAX) / 1000f);
                canvas.drawText(lbl, plotRight + mLabelGap, y - (fm.ascent + fm.descent) / 2f,
                        mLabelPaint);
            }
        }

        if (mBuffer == null) {
            return;
        }
        final int count = mBuffer.size();
        if (count == 0) {
            canvas.drawText(getContext().getString(R.string.overlay_drawer_no_data),
                    (plotLeft + plotRight) / 2f, (plotTop + plotBottom) / 2f, mEmptyPaint);
            return;
        }

        final float step = (plotRight - plotLeft) / (MonitorRingBuffer.CAPACITY - 1);
        synchronized (mBuffer) {
            if (mShowClocks) {
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, MHZ_MAX, mColorSilver, mBuffer::silverMhz);
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, MHZ_MAX, mColorGold, mBuffer::goldMhz);
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, MHZ_MAX, mColorPrime, mBuffer::primeMhz);
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, MHZ_MAX, mColorGpuClk, mBuffer::gpuMhz);
            }
            if (mShowFan) {
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, RPM_REF, mColorFanRpm, mBuffer::fanRpm);
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, 100f, mColorFanPct, mBuffer::fanPct);
            }
            if (mShowTemp) {
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        TEMP_MIN_C, TEMP_MAX_C, mColorTemp, mBuffer::tempC);
            }
            if (mShowUsage) {
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, 100f, mColorCpu, mBuffer::cpuPct);
                drawSeries(canvas, count, step, plotRight, plotTop, plotBottom,
                        0f, 100f, mColorGpu, mBuffer::gpuPct);
            }
        }
    }

    private interface ValueAt {
        float get(int index);
    }

    private void drawSeries(Canvas canvas, int count, float step, float plotRight,
            float plotTop, float plotBottom, float min, float max, int color,
            ValueAt getter) {
        mSeriesPaint.setColor(color);
        mPath.reset();
        boolean started = false;
        float lastX = 0f;
        float lastY = 0f;
        int run = 0;

        for (int i = 0; i < count; i++) {
            final float v = getter.get(i);
            final float x = plotRight - (count - 1 - i) * step;
            if (Float.isNaN(v)) {
                if (run == 1) {
                    canvas.drawPoint(lastX, lastY, mSeriesPaint);
                }
                run = 0;
                started = false;
                continue;
            }
            final float clamped = Math.max(min, Math.min(max, v));
            final float frac = (clamped - min) / (max - min);
            final float y = plotBottom - frac * (plotBottom - plotTop);
            if (started) {
                mPath.lineTo(x, y);
                run++;
            } else {
                mPath.moveTo(x, y);
                started = true;
                lastX = x;
                lastY = y;
                run = 1;
            }
        }
        if (run == 1) {
            canvas.drawPoint(lastX, lastY, mSeriesPaint);
        }
        canvas.drawPath(mPath, mSeriesPaint);
    }
}
