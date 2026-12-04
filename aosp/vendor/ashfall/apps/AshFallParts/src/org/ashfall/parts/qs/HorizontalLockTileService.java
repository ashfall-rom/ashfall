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

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import org.ashfall.parts.R;
import org.ashfall.parts.hw.HorizontalLock;

/**
 * Quick Settings toggle that locks the primary display in its upright
 * horizontal orientation regardless of app orientation requests.
 */
public class HorizontalLockTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        updateTile();
    }

    @Override
    public void onClick() {
        final boolean target = !HorizontalLock.isEnabled();
        HorizontalLock.setEnabled(this, target);
        updateTile();
    }

    private void updateTile() {
        final Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        final boolean enabled = HorizontalLock.isEnabled();
        tile.setLabel(getString(R.string.tile_horizontal_lock));
        tile.setSubtitle(getString(enabled ? R.string.on : R.string.off));
        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
