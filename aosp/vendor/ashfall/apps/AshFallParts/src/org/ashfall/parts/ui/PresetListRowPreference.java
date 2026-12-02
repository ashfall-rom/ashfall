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

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import org.ashfall.parts.R;

/**
 * Icon-free preset list row with origin/active badges and a two-column
 * tabular specification summary.
 */
public class PresetListRowPreference extends Preference {

    private boolean mBuiltin;
    private boolean mActive;
    private CharSequence mLabel1;
    private CharSequence mValue1;
    private CharSequence mLabel2;
    private CharSequence mValue2;
    private CharSequence mLabel3;
    private CharSequence mValue3;
    private CharSequence mLabel4;
    private CharSequence mValue4;

    public PresetListRowPreference(Context context) {
        super(context);
        setLayoutResource(R.layout.preference_preset_row);
        setPersistent(false);
        setIconSpaceReserved(false);
    }

    /** Sets the header origin/active badge flags. */
    public void setStatus(boolean builtin, boolean active) {
        mBuiltin = builtin;
        mActive = active;
        notifyChanged();
    }

    /** Sets one row (two columns) of tabular specifications. */
    public void setSpecs(@Nullable CharSequence label1, @Nullable CharSequence value1,
            @Nullable CharSequence label2, @Nullable CharSequence value2) {
        setSpecs(label1, value1, label2, value2, null, null, null, null);
    }

    /** Sets up to two rows (four cells) of tabular specifications. */
    public void setSpecs(@Nullable CharSequence label1, @Nullable CharSequence value1,
            @Nullable CharSequence label2, @Nullable CharSequence value2,
            @Nullable CharSequence label3, @Nullable CharSequence value3,
            @Nullable CharSequence label4, @Nullable CharSequence value4) {
        mLabel1 = label1;
        mValue1 = value1;
        mLabel2 = label2;
        mValue2 = value2;
        mLabel3 = label3;
        mValue3 = value3;
        mLabel4 = label4;
        mValue4 = value4;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        final View item = holder.itemView;
        final TextView title = item.findViewById(R.id.preset_row_title);
        final TextView originBadge = item.findViewById(R.id.preset_row_badge_origin);
        final TextView activeBadge = item.findViewById(R.id.preset_row_badge_active);
        if (title != null) {
            title.setText(getTitle());
        }
        if (originBadge != null) {
            originBadge.setText(mBuiltin
                    ? R.string.preset_badge_builtin : R.string.preset_badge_custom);
        }
        if (activeBadge != null) {
            activeBadge.setVisibility(mActive ? View.VISIBLE : View.GONE);
        }

        final View row1 = item.findViewById(R.id.preset_row_spec_row1);
        final View row2 = item.findViewById(R.id.preset_row_spec_row2);
        final boolean hasRow1 = !TextUtils.isEmpty(mLabel1) || !TextUtils.isEmpty(mLabel2);
        final boolean hasRow2 = !TextUtils.isEmpty(mLabel3) || !TextUtils.isEmpty(mLabel4);
        if (row1 != null) {
            row1.setVisibility(hasRow1 ? View.VISIBLE : View.GONE);
        }
        if (row2 != null) {
            row2.setVisibility(hasRow2 ? View.VISIBLE : View.GONE);
        }

        bindCell(item, R.id.preset_row_label1, R.id.preset_row_value1, mLabel1, mValue1);
        bindCell(item, R.id.preset_row_label2, R.id.preset_row_value2, mLabel2, mValue2);
        bindCell(item, R.id.preset_row_label3, R.id.preset_row_value3, mLabel3, mValue3);
        bindCell(item, R.id.preset_row_label4, R.id.preset_row_value4, mLabel4, mValue4);
    }

    private static void bindCell(View item, int labelId, int valueId,
            @Nullable CharSequence label, @Nullable CharSequence value) {
        final TextView labelView = item.findViewById(labelId);
        final TextView valueView = item.findViewById(valueId);
        if (labelView != null) {
            labelView.setText(label);
        }
        if (valueView != null) {
            valueView.setText(value);
        }
    }
}
