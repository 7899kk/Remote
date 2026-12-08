package dev.signal.remote.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.signal.remote.MainActivity
import dev.signal.remote.R
import dev.signal.remote.RemoteApplication
import dev.signal.remote.protocol.ConnectionState
import dev.signal.remote.protocol.TvDevice
import dev.signal.remote.protocol.TvPlatform
import kotlinx.coroutines.*

class RemoteConnectionService : Service() {
    private val manager get() = (application as RemoteApplication).connections
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wifiLock: WifiManager.WifiLock
    private lateinit var notifications: NotificationManager
    private var observer: Job? = null
    private var restore: Job? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "TV connection", NotificationManager.IMPORTANCE_LOW)
        )
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(mode, "signal:remote").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        restore?.cancel()
        if (intent?.action == DISCONNECT) {
            manager.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            showForeground("Restoring TV connection…")
            restore = scope.launch {
                val target = try {
                    manager.restoreTarget()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    null
                }
                if (target == null) stopSelfResult(startId)
                else attach(target)
            }
            return START_STICKY
        }
        val address = intent.getStringExtra("address")
        val name = intent.getStringExtra("name")
        val platform = intent.getStringExtra("platform")?.let { runCatching { TvPlatform.valueOf(it) }.getOrNull() }
        if (address == null || name == null || platform == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        attach(TvDevice(name, address, platform), intent.getBooleanExtra("restart", false),
            intent.getBooleanExtra("repair", false))
        return START_STICKY
    }

    private fun showForeground(title: String) {
        ServiceCompat.startForeground(
            this, NOTIFICATION, notification(title),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        )
    }

    private fun attach(device: TvDevice, restart: Boolean = false, repair: Boolean = false) {
        showForeground("Connecting to ${device.displayName}")
        manager.startMonitoring()
        if (!wifiLock.isHeld) wifiLock.acquire()
        manager.select(device, restart, repair)
        if (observer == null) observer = scope.launch {
            manager.session.collect { status ->
                val tv = status.device?.displayName
                if (tv == null || status.connection is ConnectionState.Disconnected) {
                    stopSelf()
                } else {
                    val label = when (status.connection) {
                        ConnectionState.Connected -> "Connected to $tv"
                        ConnectionState.AwaitingPairingCode -> "Pairing with $tv"
                        is ConnectionState.Reconnecting -> "Reconnecting to $tv"
                        else -> "Connecting to $tv"
                    }
                    notifications.notify(NOTIFICATION, notification(label))
                }
            }
        }
    }

    private fun notification(title: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_remote)
        .setContentTitle(title)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        ))
        .addAction(0, "Disconnect", PendingIntent.getService(
            this, 1, Intent(this, RemoteConnectionService::class.java).setAction(DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE
        ))
        .build()

    override fun onDestroy() {
        scope.cancel()
        manager.stopMonitoring()
        if (manager.session.value.connection != ConnectionState.Disconnected) manager.disconnect(explicit = false)
        if (wifiLock.isHeld) wifiLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "remote_connection"
        private const val NOTIFICATION = 40
        private const val DISCONNECT = "dev.signal.remote.DISCONNECT"

        fun start(context: Context, device: TvDevice, restart: Boolean = false, repair: Boolean = false) {
            ContextCompat.startForegroundService(context, Intent(context, RemoteConnectionService::class.java)
                .putExtra("restart", restart)
                .putExtra("repair", repair)
                .putExtra("name", device.name)
                .putExtra("address", device.address)
                .putExtra("platform", device.platform.name))
        }
    }
}
