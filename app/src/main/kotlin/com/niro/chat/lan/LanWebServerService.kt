package com.niro.chat.lan

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import com.niro.chat.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the listener; Android must accept foreground promotion before any bind is attempted. */
class LanWebServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: LanServerController
    private var started = false

    override fun onCreate() {
        super.onCreate()
        controller = LanRuntime.controller(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServing(startId)
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY
        if (intent?.action != ACTION_START) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            LanServerNotifications.ensureChannel(this)
            val starting = LanServerNotifications.build(this, getString(R.string.niro_lan_status_starting), null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(LanServerNotifications.NOTIFICATION_ID, starting, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(LanServerNotifications.NOTIFICATION_ID, starting)
            }
        } catch (_: RuntimeException) {
            controller.foregroundStartFailed()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val ticket = controller.beginStart()
        if (ticket == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        scope.launch {
            val status = withContext(Dispatchers.IO) { controller.start(ticket) }
            if (!started || status == null || controller.status.value != status) return@launch
            if (status is LanServerStatus.Running) {
                val url = LanAddress.url(status.port)
                runCatching {
                    NotificationManagerCompat.from(this@LanWebServerService).notify(
                        LanServerNotifications.NOTIFICATION_ID,
                        LanServerNotifications.build(this@LanWebServerService, status.text(this@LanWebServerService), url),
                    )
                }
            } else {
                reportFailure(status.text(this@LanWebServerService))
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        LanServerNotifications.ensureChannel(this)
        runCatching {
            NotificationManagerCompat.from(this).notify(
                LanServerNotifications.NOTIFICATION_ID + 1,
                LanServerNotifications.failure(this, getString(R.string.niro_lan_timeout_notice)),
            )
        }
        stopServing(startId)
    }

    override fun onDestroy() {
        started = false
        scope.cancel()
        controller.stop(preserveFailure = true)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopServing(startId: Int) {
        started = false
        controller.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun reportFailure(reason: String) {
        runCatching {
            NotificationManagerCompat.from(this).notify(
                LanServerNotifications.NOTIFICATION_ID + 1,
                LanServerNotifications.failure(this, reason),
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val ACTION_START = "com.niro.chat.action.LAN_SERVER_START"
        const val ACTION_STOP = "com.niro.chat.action.LAN_SERVER_STOP"

        fun start(context: Context) {
            val intent = Intent(context, LanWebServerService::class.java).setAction(ACTION_START)
            try {
                context.startForegroundService(intent)
            } catch (_: RuntimeException) {
                // No background fallback can silently re-expose a manually requested LAN listener.
                LanRuntime.controller(context).foregroundStartFailed()
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LanWebServerService::class.java))
        }
    }
}
