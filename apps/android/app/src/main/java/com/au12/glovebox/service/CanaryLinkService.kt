package com.au12.glovebox.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.au12.glovebox.GloveboxApp
import com.au12.glovebox.R
import com.au12.glovebox.canary.CanaryLink
import com.au12.glovebox.canary.LinkCodec
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import com.au12.glovebox.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the Bluetooth link to the car's CANary device while the phone is in the car, and while
 * someone has CANary's pages open in the app. Started by the car's Bluetooth connecting (like the
 * odometer dongle), by pairing, and by opening the pages. Lets go a few minutes after the car's
 * Bluetooth leaves, or as soon as the device has finished sending its uploads through the phone.
 */
class CanaryLinkService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.au12.glovebox.CANARY_START"
        const val ACTION_CAR_BT = "com.au12.glovebox.CANARY_CAR_BT"
        const val ACTION_VIEW = "com.au12.glovebox.CANARY_VIEW"
        const val ACTION_STOP = "com.au12.glovebox.CANARY_STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_ON = "on"

        private const val NOTIF_ID = 43
        private const val LINGER_MS = 5 * 60_000L   // after the car's Bluetooth leaves
        private const val RELAY_QUIET_MS = 60_000L  // after the device's last upload through the phone
        private const val RETRY_MS = 30_000L

        private val _state = MutableStateFlow<LinkState>(LinkState.Off)
        /** The link as the screens show it. */
        val state: StateFlow<LinkState> = _state.asStateFlow()

        @Volatile private var link: CanaryLink? = null
        @Volatile private var running = false

        /** The device's API over the link, or null when it isn't connected and signed in. */
        suspend fun api(method: String, path: String, query: String?, body: String?): LinkCodec.ApiReply? {
            val l = link ?: return null
            if (l.state.value !is LinkState.Ready) return null
            return l.api(method, path, query, body)
        }

        fun send(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            if (Settings.get(context).current.canaryMac == null && action != ACTION_STOP) return
            val intent = Intent(context, CanaryLinkService::class.java).setAction(action).apply(extras)
            // Saying goodbye (pages closed, car's Bluetooth gone, stop) to a service that isn't running starts nothing.
            if (!running && (action == ACTION_STOP || (action != ACTION_START && !intent.getBooleanExtra(EXTRA_ON, false)))) return
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                EventLog.log("Could not start the CANary link ($action): ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var stopping = false
    @Volatile private var viewers = 0
    @Volatile private var carBt = false
    @Volatile private var carLeftAt = 0L
    @Volatile private var typedCode: String? = null
    /** "Connect now" and pairing: connect for a few minutes even outside the car. */
    @Volatile private var manualUntil = 0L

    override fun onCreate() {
        super.onCreate()
        running = true
        if (!goForeground()) return
        lifecycleScope.launch(Dispatchers.Default) {
            carBt = CarBtState.anyConnected() || CarBtState.probe(this@CanaryLinkService, Settings.get(this@CanaryLinkService).current.carBtMacs)
            try {
                loop()
            } finally {
                link?.shutdown()
                link = null
                _state.value = if (_state.value is LinkState.Refused) _state.value else LinkState.Off
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        goForeground()
        when (intent?.action) {
            ACTION_CAR_BT -> {
                carBt = intent.getBooleanExtra(EXTRA_ON, false) || CarBtState.anyConnected()
                if (!carBt) carLeftAt = System.currentTimeMillis()
            }
            ACTION_VIEW -> viewers = (viewers + if (intent.getBooleanExtra(EXTRA_ON, false)) 1 else -1).coerceAtLeast(0)
            ACTION_STOP -> stopping = true
            else -> {
                manualUntil = System.currentTimeMillis() + 3 * 60_000L
                intent?.getStringExtra(EXTRA_CODE)?.filter(Char::isDigit)?.takeIf { it.length == 6 }?.let { typedCode = it }
            }
        }
        if (intent?.action != ACTION_STOP) stopping = false
        wake.trySend(Unit)
        return START_NOT_STICKY
    }

    private fun wanted(): Boolean {
        if (stopping) return false
        val now = System.currentTimeMillis()
        if (viewers > 0 || carBt || now < manualUntil) return true
        val l = link
        // The device may still be sending its drive through the phone: wait for it to finish.
        if (l != null && now - l.lastRelayAt < RELAY_QUIET_MS) return true
        if (now - carLeftAt >= LINGER_MS) return false
        // It sent its uploads after the car left and has gone quiet: done.
        return l == null || l.lastRelayAt <= carLeftAt
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private suspend fun loop() {
        while (lifecycleScope.isActive && wanted()) {
            val s = Settings.get(this).current
            val mac = s.canaryMac ?: return
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                _state.value = LinkState.Failed("Bluetooth is off")
                withTimeoutOrNull(RETRY_MS) { wake.receive() }
                continue
            }
            val l = link ?: CanaryLink(applicationContext, adapter.getRemoteDevice(mac)).also { link = it }
            val code = typedCode ?: l.codeFromGarage()
            val watcher = lifecycleScope.launch { l.state.collect { _state.value = it; notifyState() } }
            val result = l.open(code)
            if (result is LinkState.Ready) {
                typedCode = null
                // Stay while wanted and connected; check every few seconds.
                while (lifecycleScope.isActive && wanted() && l.state.value is LinkState.Ready) {
                    withTimeoutOrNull(5_000) { wake.receive() }
                }
                l.close()
            } else if (result is LinkState.Refused && result.needCode) {
                // Without the right code another try only adds to the device's wrong-code count.
                typedCode = null
                watcher.cancel()
                _state.value = result
                return
            }
            watcher.cancel()
            if (!wanted()) break
            withTimeoutOrNull(RETRY_MS) { wake.receive() }
        }
    }

    // ───────── notification ─────────

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(this, NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        true
    } catch (e: Exception) {
        EventLog.log("CANary link: foreground start refused: ${e.javaClass.simpleName} ${e.message}")
        stopSelf()
        false
    }

    private fun text(): String = when (val st = _state.value) {
        is LinkState.Ready -> "Connected to ${st.name.ifBlank { "CANary" }}"
        LinkState.Connecting -> "Looking for CANary"
        LinkState.Pairing -> "Signing in to CANary"
        is LinkState.Refused -> st.reason
        is LinkState.Failed -> st.reason
        LinkState.Off -> "CANary"
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(this, GloveboxApp.CHANNEL_SERVICE)
        if (_state.value is LinkState.Ready) {
            val mark = PendingIntent.getBroadcast(this, 3, Intent(this, MarkReceiver::class.java).setAction(MarkReceiver.ACTION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Mark this moment", mark)
        }
        return b
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("CANary")
            .setContentText(text())
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    private var lastText = ""

    private fun notifyState() {
        val t = text()
        if (t == lastText || stopping) return
        lastText = t
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
            android.os.Build.VERSION.SDK_INT < 33) {
            getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_ID, notification())
        }
    }
}
