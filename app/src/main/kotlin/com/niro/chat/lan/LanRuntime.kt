package com.niro.chat.lan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.niro.chat.NiroApplication
import com.niro.chat.R
import java.io.File

/**
 * One controller per process, shared by the service and the settings screen.
 *
 * Building it lazily here instead of in [AppContainer] keeps the LAN feature inside its own package:
 * the only thing it needs from the composition root is the chat repository and the credential store,
 * both reachable from [NiroApplication.container].
 *
 * [bridge] is the send seam. A browser post cannot invent its own generation path, so with no chat
 * screen installed it reports "not wired" instead of writing a user row with no answer behind it.
 */
object LanRuntime {

    private val lock = Any()

    @Volatile
    private var instance: LanServerController? = null

    val bridge = LanSendBridge()

    fun controller(context: Context): LanServerController {
        instance?.let { return it }
        return synchronized(lock) {
            instance ?: build(context.applicationContext).also { instance = it }
        }
    }

    /** Test/maintenance hook: forget the cached controller so the next call rebuilds it. */
    fun reset() {
        synchronized(lock) { instance = null }
    }

    private fun build(context: Context): LanServerController {
        val container = (context as? NiroApplication)?.container
            ?: error("LanRuntime needs the application container")
        return LanServerController(
            settings = LanServerSettingsStore(File(context.filesDir, "lan-server.json")),
            vault = KeystoreLanPasswordVault(container.credentials),
            chat = RoomLanChatPort(container.chat, bridge),
        )
    }
}

/** The persistent "server is on" notification, with the one action that actually stops it. */
object LanServerNotifications {

    const val CHANNEL_ID = "niro_lan_server"
    const val NOTIFICATION_ID = 0x1A4

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.niro_lan_title),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.niro_lan_notification_channel)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            2,
            Intent(context, com.niro.chat.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * [url] is null while the certificate and socket are still being prepared. The stop action is
     * present from the first frame, so the server is never on without a visible way to turn it off.
     */
    fun build(context: Context, text: String, url: String?): Notification {
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, LanWebServerService::class.java).setAction(LanWebServerService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_niro_tile)
            .setContentTitle(context.getString(R.string.niro_lan_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (url != null) "$text\n$url" else text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setContentIntent(openAppIntent(context))
            .addAction(0, context.getString(R.string.niro_lan_stop), stop)
        if (url != null) {
            builder.setSubText(url)
        }
        return builder.build()
    }

    fun failure(context: Context, reason: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_niro_tile)
            .setContentTitle(context.getString(R.string.niro_lan_notification_failed))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setContentIntent(openAppIntent(context))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
}

internal fun LanServerStatus.text(context: Context): String {
    val message = when (this) {
        LanServerStatus.Disabled -> R.string.niro_lan_status_disabled
        LanServerStatus.Stopped -> R.string.niro_lan_status_stopped
        LanServerStatus.Starting -> R.string.niro_lan_status_starting
        is LanServerStatus.Running -> return context.getString(R.string.niro_lan_status_running, port)
        is LanServerStatus.Failed -> when (reason) {
            LanServerStatus.Failure.FOREGROUND -> R.string.niro_lan_failed_foreground
            LanServerStatus.Failure.BIND -> R.string.niro_lan_failed_bind
            LanServerStatus.Failure.LISTENER -> R.string.niro_lan_failed_listener
            LanServerStatus.Failure.SETTINGS -> R.string.niro_lan_failed_settings
        }
        is LanServerStatus.Refused -> when (reason) {
            LanServerStatus.Refusal.PASSWORD_REQUIRED -> R.string.niro_lan_status_no_password
            LanServerStatus.Refusal.INVALID_CONFIG -> R.string.niro_lan_refused_config
        }
    }
    return context.getString(message)
}
