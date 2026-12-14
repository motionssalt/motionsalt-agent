package com.motionsalt.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.motionsalt.core.AlertTarget
import com.motionsalt.core.NotifChannel

class SessionService : Service() {
    private lateinit var manager: NotificationManager
    private var foreground = false
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(NotificationManager::class.java)
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                onStopRequested?.invoke()
                shutDown()
                return START_NOT_STICKY
            }
            ACTION_REPOST -> {
                if (foreground) runCatching { manager.notify(ID, buildNotification(currentStatusText, currentTitle)) }
                return START_STICKY
            }
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: currentTitle
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: currentStatusText
        currentTitle = title
        currentStatusText = text
        val notif = buildNotification(text, title)
        if (!foreground) {
            startForeground(ID, notif)
            foreground = true
        } else {
            runCatching { manager.notify(ID, notif) }
        }
        acquireLocks()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        shutDown()
    }

    override fun onDestroy() {
        releaseLocks()
        foreground = false
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            val lock = wake ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "motionsalt:agent_service")
                .apply {
                    setReferenceCounted(false)
                    wake = this
                }
            lock.acquire(60 * 60 * 1000L)
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@runCatching
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val w = wifiLock ?: wm.createWifiLock(mode, "motionsalt:agent_wifi").apply {
                setReferenceCounted(false)
                wifiLock = this
            }
            if (!w.isHeld) w.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching { if (wake?.isHeld == true) wake?.release() }
        wake = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun shutDown() {
        releaseLocks()
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        runCatching { manager.cancel(ID) }
        stopSelf()
    }

    private fun buildNotification(text: String, title: String = "MOTIONSALT Agent"): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_ALERT_TARGET, AlertTarget.Terminal.encode())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val colabIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_ALERT_TARGET, AlertTarget.ColabHost.encode())
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, NotifChannel.Idle.id)
            .setSmallIcon(R.drawable.ic_stat_brand)
            .setColor(ACCENT)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, getString(R.string.action_open_colab), colabIntent).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.action_stop_colab), stopIntent).build())
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "SessionService"
        const val ID = 510
        const val ID_CONNECTED = 520
        const val ID_AGENT_EVENT = 530
        const val ID_DISCONNECT = 599
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_ALERT_TARGET = "alert_target"
        const val ACTION_STOP = "com.motionsalt.agent.STOP"
        const val ACTION_REPOST = "com.motionsalt.agent.REPOST"
        private val ACCENT = Color.parseColor("#28C3B9")

        @Volatile
        var currentTitle: String = "MOTIONSALT Agent"

        @Volatile
        var currentStatusText: String = "Session active"

        var onStopRequested: (() -> Unit)? = null

        fun ensureChannels(ctx: Context) {
            val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
            mgr.createNotificationChannel(
                NotificationChannel(NotifChannel.Idle.id, ctx.getString(R.string.chan_idle), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
            mgr.createNotificationChannel(
                NotificationChannel(NotifChannel.Progress.id, "Session status", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setShowBadge(false)
                },
            )
            mgr.createNotificationChannel(
                NotificationChannel(NotifChannel.Alert.id, ctx.getString(R.string.chan_alert), NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                },
            )
        }

        fun update(ctx: Context, title: String, text: String) {
            runCatching {
                val intent = Intent(ctx, SessionService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(ctx, intent)
            }.onFailure { t ->
                Log.w(TAG, "update FGS failed: ${t.message}")
            }
        }

        /** A6: Post alert when session connects. */
        fun postConnectedAlert(ctx: Context, agentLabel: String, accountNickname: String?) {
            runCatching {
                ensureChannels(ctx)
                val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
                val who = if (accountNickname.isNullOrBlank()) agentLabel else "$agentLabel · $accountNickname"
                val openIntent = PendingIntent.getActivity(
                    ctx,
                    ID_CONNECTED,
                    Intent(ctx, MainActivity::class.java)
                        .putExtra(EXTRA_ALERT_TARGET, AlertTarget.Terminal.encode())
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val notif = Notification.Builder(ctx, NotifChannel.Progress.id)
                    .setSmallIcon(R.drawable.ic_stat_brand)
                    .setColor(ACCENT)
                    .setContentTitle("Connected")
                    .setContentText("$who is ready.")
                    .setAutoCancel(true)
                    .setContentIntent(openIntent)
                    .build()
                mgr.notify(ID_CONNECTED, notif)
            }
        }

        /** A6: Post high-priority alert when the agent finishes or is waiting for input. */
        fun postAgentAlert(ctx: Context, title: String, body: String) {
            runCatching {
                ensureChannels(ctx)
                val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
                val openIntent = PendingIntent.getActivity(
                    ctx,
                    ID_AGENT_EVENT,
                    Intent(ctx, MainActivity::class.java)
                        .putExtra(EXTRA_ALERT_TARGET, AlertTarget.Terminal.encode())
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val notif = Notification.Builder(ctx, NotifChannel.Alert.id)
                    .setSmallIcon(R.drawable.ic_stat_brand)
                    .setColor(ACCENT)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(Notification.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setContentIntent(openIntent)
                    .build()
                mgr.notify(ID_AGENT_EVENT, notif)
            }
        }

        /** A6: Post high-priority alert when disconnected or Colab runtime ended. */
        fun postDisconnectAlert(ctx: Context, reason: String, accountNickname: String?) {
            runCatching {
                ensureChannels(ctx)
                val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
                val title = if (accountNickname.isNullOrBlank()) {
                    ctx.getString(R.string.colab_disconnected_title)
                } else {
                    ctx.getString(R.string.colab_disconnected_title_acct, accountNickname)
                }
                val openColabIntent = PendingIntent.getActivity(
                    ctx,
                    ID_DISCONNECT,
                    Intent(ctx, MainActivity::class.java)
                        .putExtra(EXTRA_ALERT_TARGET, AlertTarget.ColabHost.encode())
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val notif = Notification.Builder(ctx, NotifChannel.Alert.id)
                    .setSmallIcon(R.drawable.ic_stat_brand)
                    .setColor(ACCENT)
                    .setContentTitle(title)
                    .setContentText(reason)
                    .setStyle(Notification.BigTextStyle().bigText(reason))
                    .setAutoCancel(true)
                    .setContentIntent(openColabIntent)
                    .build()
                mgr.notify(ID_DISCONNECT, notif)
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, SessionService::class.java)) }
        }
    }
}
