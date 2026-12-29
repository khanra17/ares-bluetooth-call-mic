// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.btmic;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

import java.io.IOException;

/** Tap: switch Bluetooth calls between the earbud and phone mic. Long-press: the app. */
public final class MicTile extends TileService {
    @Override
    public void onStartListening() {
        show(new Config(getDataDir()));
    }

    @Override
    public void onClick() {
        Config config = new Config(getDataDir());
        config.setPhoneMic(!config.phoneMic());
        try {
            config.save();
        } catch (IOException e) {
            Log.e("btmic", "Could not save", e);
        }
        show(new Config(getDataDir()));
    }

    private void show(Config config) {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        tile.setState(config.phoneMic() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        // Some ROMs show tiles without text.
        tile.setIcon(Icon.createWithResource(this,
                config.phoneMic() ? R.drawable.ic_phone : R.drawable.ic_earbuds));
        tile.setSubtitle(config.phoneMic() ? "Phone" : "Earbuds");
        tile.updateTile();
    }
}
