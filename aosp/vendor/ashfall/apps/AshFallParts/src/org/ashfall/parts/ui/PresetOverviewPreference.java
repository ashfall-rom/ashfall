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
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import org.ashfall.parts.R;

/**
 * Read-only two-column tabular overview card shown at the top of per-preset
 * edit screens.
 */
public class PresetOverviewPreference extends Preference {

    /** One key-value line in the overview card. */
    public static final class Row {
        public final CharSequence label;
        public final CharSequence value;
        public final boolean accent;

        public Row(@NonNull CharSequence label, @NonNull CharSequence value) {
            this(label, value, false);
        }

        public Row(@NonNull CharSequence label, @NonNull CharSequence value, boolean accent) {
            this.label = label;
            this.value = value;
            this.accent = accent;
        }
    }

    private static final int[] ROW_IDS = {
            R.id.overview_row_1,
            R.id.overview_row_2,
            R.id.overview_row_3,
            R.id.overview_row_4,
            R.id.overview_row_5,
    };
    private static final int[] LABEL_IDS = {
            R.id.overview_label_1,
            R.id.overview_label_2,
            R.id.overview_label_3,
            R.id.overview_label_4,
            R.id.overview_label_5,
    };
    private static final int[] VALUE_IDS = {
            R.id.overview_value_1,
            R.id.overview_value_2,
            R.id.overview_value_3,
            R.id.overview_value_4,
            R.id.overview_value_5,
    };

    private CharSequence mTitle;
    private boolean mBuiltin;
    private boolean mActive;
    private Row[] mRows = new Row[0];

    public PresetOverviewPreference(Context context) {
        super(context);
        setLayoutResource(R.layout.preference_preset_overview);
        setSelectable(false);
        setPersistent(false);
        setIconSpaceReserved(false);
    }

    /** Replaces the overview card header and tabular key-value rows. */
    public void setOverview(@NonNull CharSequence title, boolean builtin, boolean active,
            @NonNull Row... rows) {
        mTitle = title;
        mBuiltin = builtin;
        mActive = active;
        mRows = rows;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        final View item = holder.itemView;
        item.setFocusable(false);
        item.setFocusableInTouchMode(false);
        item.setClickable(false);
        item.setLongClickable(false);
        if (item instanceof ViewGroup) {
            ((ViewGroup) item).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        final TextView title = item.findViewById(R.id.overview_title);
        final TextView originBadge = item.findViewById(R.id.overview_badge_origin);
        final TextView activeBadge = item.findViewById(R.id.overview_badge_active);
        if (title != null) {
            title.setText(mTitle);
        }
        if (originBadge != null) {
            originBadge.setText(mBuiltin
                    ? R.string.preset_badge_builtin : R.string.preset_badge_custom);
        }
        if (activeBadge != null) {
            activeBadge.setVisibility(mActive ? View.VISIBLE : View.GONE);
        }

        final int primaryColor = Ui.themeColor(getContext(), android.R.attr.textColorPrimary);
        final int accentColor = Ui.themeColor(getContext(), android.R.attr.colorAccent);

        for (int i = 0; i < ROW_IDS.length; i++) {
            final View rowView = item.findViewById(ROW_IDS[i]);
            if (rowView == null) {
                continue;
            }
            if (i >= mRows.length || mRows[i] == null) {
                rowView.setVisibility(View.GONE);
                continue;
            }
            rowView.setVisibility(View.VISIBLE);
            final TextView labelView = item.findViewById(LABEL_IDS[i]);
            final TextView valueView = item.findViewById(VALUE_IDS[i]);
            if (labelView != null) {
                labelView.setText(mRows[i].label);
            }
            if (valueView != null) {
                valueView.setText(mRows[i].value);
                final int color = mRows[i].accent && accentColor != 0 ? accentColor : primaryColor;
                if (color != 0) {
                    valueView.setTextColor(color);
                }
            }
        }
    }
}
