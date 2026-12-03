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

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.quicksettings.TileService;

import androidx.annotation.Nullable;

import org.ashfall.parts.ControllerActivity;
import org.ashfall.parts.PowerPresetActivity;
import org.ashfall.parts.PresetActivity;

/**
 * Translucent Activity host for the four Quick Settings popups (Fan, Power,
 * Lighting and Fusion).
 *
 * <p>Hosting the dialogs in a real foreground {@link Activity} launched via
 * {@link TileService#startActivityAndCollapse(PendingIntent)} gives each dialog
 * an Activity window token (eliminating {@code BadTokenException} when the
 * shade unbinds) and keeps the process in foreground state while the popup is
 * open (preventing {@code CachedAppOptimizer} from freezing the process and
 * triggering input-dispatch ANRs).
 */
public class QsPopupActivity extends Activity {

    public static final String EXTRA_KIND = "org.ashfall.parts.extra.QS_POPUP_KIND";

    public static final String KIND_FAN = "fan";
    public static final String KIND_POWER = "power";
    public static final String KIND_LIGHTING = "lighting";
    public static final String KIND_FUSION = "fusion";

    private Dialog mDialog;
    private String mKind;
    private boolean mReplacing;

    public static PendingIntent pendingIntent(Context context, String kind) {
        final Intent intent = new Intent(context, QsPopupActivity.class)
                .putExtra(EXTRA_KIND, kind)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, requestCode(kind), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static int requestCode(String kind) {
        if (KIND_FAN.equals(kind)) {
            return 1;
        }
        if (KIND_POWER.equals(kind)) {
            return 2;
        }
        if (KIND_LIGHTING.equals(kind)) {
            return 3;
        }
        if (KIND_FUSION.equals(kind)) {
            return 4;
        }
        return 0;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        showPopup(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showPopup(intent);
    }

    @Override
    protected void onDestroy() {
        dismissCurrentDialog(true);
        super.onDestroy();
    }

    private void showPopup(@Nullable Intent intent) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final String kind = intent != null ? intent.getStringExtra(EXTRA_KIND) : null;
        if (kind == null) {
            finishNoAnim();
            return;
        }
        if (kind.equals(mKind) && mDialog != null && mDialog.isShowing()) {
            return;
        }
        dismissCurrentDialog(true);

        final Dialog next = createDialog(kind);
        if (next == null) {
            finishNoAnim();
            return;
        }
        mKind = kind;
        mDialog = next;
        mDialog.setOnDismissListener(dialog -> {
            if (mDialog == dialog) {
                mDialog = null;
                mKind = null;
            }
            if (!mReplacing && !isFinishing() && !isDestroyed()) {
                finishNoAnim();
            }
        });
        mDialog.show();
    }

    @Nullable
    private Dialog createDialog(String kind) {
        switch (kind) {
            case KIND_FAN:
                return new FanDialog(this, new FanDialog.Listener() {
                    @Override
                    public void onPresetChanged() {
                        refreshTile(FanTileService.class);
                    }

                    @Override
                    public void onEditPresets() {
                        openPage(PresetActivity.class);
                    }
                });
            case KIND_POWER:
                return new PowerDialog(this, new PowerDialog.Listener() {
                    @Override
                    public void onPresetChanged() {
                        refreshTile(PowerTileService.class);
                    }

                    @Override
                    public void onEditPresets() {
                        openPage(PowerPresetActivity.class);
                    }
                });
            case KIND_LIGHTING:
                return new LightingDialog(this, () -> refreshTile(LightingTileService.class));
            case KIND_FUSION:
                return new FusionDialog(this, new FusionDialog.Listener() {
                    @Override
                    public void onChanged() {
                        refreshTile(FusionTileService.class);
                    }

                    @Override
                    public void onMoreSettings() {
                        openPage(ControllerActivity.class);
                    }
                });
            default:
                return null;
        }
    }

    private void dismissCurrentDialog(boolean replacing) {
        if (mDialog != null) {
            mReplacing = replacing;
            try {
                if (mDialog.isShowing()) {
                    mDialog.dismiss();
                }
            } finally {
                mDialog = null;
                mKind = null;
                mReplacing = false;
            }
        }
    }

    private void refreshTile(Class<? extends TileService> tileClass) {
        TileService.requestListeningState(this, new ComponentName(this, tileClass));
    }

    private void openPage(Class<? extends Activity> pageClass) {
        startActivity(new Intent(this, pageClass).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void finishNoAnim() {
        finish();
        overridePendingTransition(0, 0);
    }
}
