package com.inklayer.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: pause / resume all of InkLayer (layer, grayscale, blocking,
 * notification filter). Fastest way back to a normal phone, e.g. to pay.
 */
class InkTileService : TileService() {

    override fun onStartListening() = refresh()

    override fun onClick() {
        val p = Prefs.get(this)
        val paused = !p.getBoolean(Prefs.PAUSED, false)
        p.edit().putBoolean(Prefs.PAUSED, paused).apply()
        if (!paused) SystemTweaks.ensureServiceEnabled(this)
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val paused = Prefs.get(this).getBoolean(Prefs.PAUSED, false)
        t.state = if (paused) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        t.label = getString(R.string.tile_label)
        t.subtitle = if (paused) "Paused" else "On"
        t.updateTile()
    }
}
