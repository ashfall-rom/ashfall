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

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;
import android.widget.Toast;

import org.ashfall.parts.ui.Ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Floating picker allowing the user to switch Android's default Home launcher
 * directly from a remapped hardware button (default: Home long-press).
 */
public class LauncherSwitcherActivity extends Activity {

    private static final String PKG_SETTINGS = "com.android.settings";
    private static final String PKG_PROVISION = "com.android.provision";

    private static final class Entry {
        final String packageName;
        final String className;
        final CharSequence label;
        final Drawable icon;

        Entry(String packageName, String className, CharSequence label, Drawable icon) {
            this.packageName = packageName;
            this.className = className;
            this.label = label;
            this.icon = icon;
        }
    }

    private boolean mSwitching;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setFinishOnTouchOutside(true);
        setContentView(R.layout.launcher_switcher_dialog);

        final View root = findViewById(R.id.launcher_switcher_root);
        final View scroll = findViewById(R.id.launcher_switcher_scroll);
        final TextView subtitle = findViewById(R.id.launcher_switcher_subtitle);
        final LinearLayout list = findViewById(R.id.launcher_switcher_list);

        findViewById(R.id.launcher_switcher_cancel).setOnClickListener(v -> finish());
        findViewById(R.id.launcher_switcher_settings).setOnClickListener(v -> {
            openHomeSettings();
            finish();
        });

        populateLaunchers(list, subtitle);
        Ui.fitDialog(getWindow(), root, scroll, 0f);
    }

    private void populateLaunchers(LinearLayout list, TextView subtitle) {
        list.removeAllViews();
        final String currentPkg = currentHomePackage();
        final List<Entry> entries = queryLaunchers();

        String activeLabel = null;
        final LayoutInflater inflater = LayoutInflater.from(this);
        View focusTarget = null;

        for (Entry entry : entries) {
            final boolean isCurrent = entry.packageName.equals(currentPkg);
            if (isCurrent) {
                activeLabel = entry.label.toString();
            }
            final View row = inflater.inflate(R.layout.launcher_switcher_row, list, false);
            final ImageView icon = row.findViewById(R.id.launcher_row_icon);
            final TextView label = row.findViewById(R.id.launcher_row_label);
            final TextView summary = row.findViewById(R.id.launcher_row_summary);
            final RadioButton radio = row.findViewById(R.id.launcher_row_radio);

            icon.setImageDrawable(entry.icon);
            label.setText(entry.label);
            summary.setText(isCurrent
                    ? getString(R.string.launcher_switcher_active_pkg, entry.packageName)
                    : entry.packageName);
            radio.setChecked(isCurrent);
            row.setOnClickListener(v -> selectLauncher(entry, isCurrent));
            list.addView(row);

            if (isCurrent || focusTarget == null) {
                focusTarget = row;
            }
        }

        if (entries.isEmpty()) {
            subtitle.setText(R.string.launcher_switcher_none);
        } else if (entries.size() == 1) {
            subtitle.setText(R.string.launcher_switcher_only_one);
        } else if (activeLabel != null) {
            subtitle.setText(getString(R.string.launcher_switcher_current, activeLabel));
        } else {
            subtitle.setText(R.string.launcher_switcher_subtitle);
        }

        if (focusTarget != null) {
            focusTarget.requestFocus();
        }
    }

    private String currentHomePackage() {
        final RoleManager rm = getSystemService(RoleManager.class);
        if (rm != null) {
            try {
                final List<String> holders = rm.getRoleHolders(RoleManager.ROLE_HOME);
                if (holders != null && !holders.isEmpty()) {
                    return holders.get(0);
                }
            } catch (SecurityException ignored) {
            }
        }
        final Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        final ResolveInfo resolved = getPackageManager().resolveActivity(
                home, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved != null && resolved.activityInfo != null) {
            return resolved.activityInfo.packageName;
        }
        return "";
    }

    private List<Entry> queryLaunchers() {
        final PackageManager pm = getPackageManager();
        final Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        final List<ResolveInfo> resolved = pm.queryIntentActivities(home, PackageManager.MATCH_ALL);
        final Map<String, Entry> deduped = new LinkedHashMap<>();

        for (ResolveInfo ri : resolved) {
            final ActivityInfo ai = ri.activityInfo;
            if (ai == null || TextUtils.isEmpty(ai.packageName)) {
                continue;
            }
            if (PKG_SETTINGS.equals(ai.packageName) || PKG_PROVISION.equals(ai.packageName)) {
                continue;
            }
            if (!deduped.containsKey(ai.packageName)) {
                final CharSequence label = ri.loadLabel(pm);
                final Drawable icon = ri.loadIcon(pm);
                deduped.put(ai.packageName, new Entry(
                        ai.packageName,
                        ai.name,
                        TextUtils.isEmpty(label) ? ai.packageName : label,
                        icon));
            }
        }
        return new ArrayList<>(deduped.values());
    }

    private void selectLauncher(Entry entry, boolean alreadyCurrent) {
        if (mSwitching) {
            return;
        }
        if (alreadyCurrent) {
            launchHomeActivity(entry);
            finish();
            return;
        }
        final RoleManager rm = getSystemService(RoleManager.class);
        if (rm == null) {
            openHomeSettings();
            finish();
            return;
        }
        mSwitching = true;
        try {
            rm.addRoleHolderAsUser(RoleManager.ROLE_HOME, entry.packageName, 0,
                    Process.myUserHandle(), getMainExecutor(), success -> {
                        mSwitching = false;
                        if (success) {
                            launchHomeActivity(entry);
                            finish();
                        } else {
                            Toast.makeText(this, R.string.launcher_switcher_failed,
                                    Toast.LENGTH_SHORT).show();
                            openHomeSettings();
                            finish();
                        }
                    });
        } catch (SecurityException e) {
            mSwitching = false;
            openHomeSettings();
            finish();
        }
    }

    private void launchHomeActivity(Entry entry) {
        final Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        intent.setComponent(new ComponentName(entry.packageName, entry.className));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void openHomeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException ignored) {
        }
    }
}
