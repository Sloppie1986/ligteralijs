package nl.isparklebridge.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import nl.isparklebridge.BridgeApp
import nl.isparklebridge.R
import nl.isparklebridge.core.control.LinkStatus
import nl.isparklebridge.ui.MainActivity

/**
 * Voorgronddienst (type connectedDevice) met een vaste melding. Draait los van
 * Fully Kiosk: welke app op de voorgrond staat maakt niet uit.
 */
class BridgeService : Service() {
    private val bridge by lazy { BridgeApp.of(this) }
    private var wakeLock: PowerManager.WakeLock? = null
    private var uiScope: CoroutineScope? = null
    private var btReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        try {
            val n = buildNotification("iSparkle verbinden…", "")
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (e: Exception) {
            bridge.log.warn("Voorgronddienst starten geweigerd door Android: ${e.message}")
            stopSelf()
            return
        }
        // De tablet hangt aan de lader, dus een permanente partial wake lock is geen batterijprobleem
        // en voorkomt dat timers/heartbeat stilvallen.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iSparkleBridge:dienst")
            .apply { setReferenceCounted(false); acquire() }

        bridge.start()

        btReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val state = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                if (state == BluetoothAdapter.STATE_ON) {
                    bridge.log.info("Bluetooth is aangezet")
                    bridge.controller.reconnect()
                }
            }
        }.also {
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(it, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(it, filter)
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        uiScope = scope
        scope.launch {
            combine(bridge.controller.status, bridge.controller.confirmed) { s, c -> s to c }
                .distinctUntilChanged()
                .collect { (s, c) ->
                    val title = when (s.link) {
                        LinkStatus.VERBONDEN -> "iSparkle verbonden"
                        LinkStatus.VERBINDEN -> "iSparkle verbinden…"
                        else -> "iSparkle verbroken – ${s.link.label}"
                    }
                    val text = "Lampjes: " + (c?.describe() ?: "nog onbekend")
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(title, text))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ON -> bridge.controller.turnOn()
            ACTION_OFF -> bridge.controller.turnOff()
            ACTION_STOP -> stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        uiScope?.cancel()
        btReceiver?.let { runCatching { unregisterReceiver(it) } }
        bridge.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Verbinding met de lampjes", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Vaste melding zolang iSparkle Bridge draait"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(title: String, text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        fun action(a: String, req: Int) = PendingIntent.getService(this, req, Intent(this, BridgeService::class.java).setAction(a), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Aan", action(ACTION_ON, 1)).build())
            .addAction(Notification.Action.Builder(null, "Uit", action(ACTION_OFF, 2)).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    companion object {
        const val CHANNEL = "verbinding"
        const val NOTIFICATION_ID = 1
        const val ACTION_ON = "nl.isparklebridge.AAN"
        const val ACTION_OFF = "nl.isparklebridge.UIT"
        const val ACTION_STOP = "nl.isparklebridge.STOP"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BridgeService::class.java))
        }
    }
}
