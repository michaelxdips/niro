package com.niro.chat.widget

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/**
 * Quick Settings tile: one tap opens Niro on a new chat.
 *
 * The tile does not create the conversation itself. Creating it from a service would need a database
 * write outside the activity, and the activity is the only place that already owns the run and
 * provider lifecycle. The tile therefore starts the activity with the explicit new-chat extra, which
 * is consumed once the chat view model exists.
 *
 * On a locked device the tile unlocks first, because the chat surface contains private history and
 * should not appear over the lockscreen.
 */
class NiroNewChatTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = "Niro"
        }
        runCatching { tile.updateTile() }
    }

    override fun onClick() {
        val intent = NiroWidgetIntents.newChat(this)
        if (isLocked) {
            unlockAndRun { launch(intent) }
        } else {
            launch(intent)
        }
    }

    private fun launch(intent: Intent) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        0,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }
}
