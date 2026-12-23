package com.au12.glovebox.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Collecting
import com.au12.glovebox.canary.LinkCodec
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.ui.MainActivity
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the Bluetooth link to every CANary this phone is paired with. It starts when Android notices one nearby, when
 * the phone joins the car's Bluetooth, when the app is opened, and after pairing; and from then on it stays connected
 * for as long as CANary is awake, whatever else happens. A connection that drops is made again at once. When CANary
 * goes to sleep it says so, and the service ends; nothing runs while the car stands still.
 */
class CanaryLinkService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.au12.glovebox.CANARY_START"
        const val ACTION_CAR_BT = "com.au12.glovebox.CANARY_CAR_BT"
        const val ACTION_NEAR = "com.au12.glovebox.CANARY_NEAR"
        const val ACTION_VIEW = "com.au12.glovebox.CANARY_VIEW"
        const val ACTION_VISIBLE = "com.au12.glovebox.CANARY_VISIBLE"
        const val ACTION_STOP = "com.au12.glovebox.CANARY_STOP"
        /** "Use this phone instead": take CANary over from the phone that has it. */
        const val ACTION_TAKE = "com.au12.glovebox.CANARY_TAKE"
        const val EXTRA_CODE = "code"
        const val EXTRA_ON = "on"
        const val EXTRA_MAC = "mac"

        private const val NOTIF_ID = 43
        /** After the last reason to be connected is gone (the car's Bluetooth, the app's screen): how long to go on looking. */
        private const val LINGER_MS = 3 * 60_000L
        /** "Connect now" and pairing look for this long whatever else is going on. */
        private const val ASKED_MS = 3 * 60_000L
        /** While another phone has CANary, opening the app asks again, but not more often than this. */
        private const val ASK_AGAIN_MS = 20_000L

        private val _states = MutableStateFlow<Map<String, LinkState>>(emptyMap())
        /** Every paired CANary's link, by its Bluetooth address. */
        val states: StateFlow<Map<String, LinkState>> = _states.asStateFlow()
        private val _state = MutableStateFlow<LinkState>(LinkState.Off)
        /** The link to the CANary the screens show. */
        val state: StateFlow<LinkState> = _state.asStateFlow()
        private val _collecting = MutableStateFlow<Collecting?>(null)
        /** What is being copied from it. */
        val collecting: StateFlow<Collecting?> = _collecting.asStateFlow()

        private val links = ConcurrentHashMap<String, CanaryLink>()
        @Volatile private var running = false
        @Volatile private var visible = false

        /** Why each CANary's last connection ended ("asleep", "out of range…"); outlives the service. */
        private val endings = ConcurrentHashMap<String, String>()
        /** The CANary the screens show. */
        @Volatile private var chosen: String? = null

        /** The connected one the screens show, or whichever is connected. */
        private fun shown(): CanaryLink? = (chosen?.let { links[it] }?.takeIf { it.state.value is LinkState.Ready })
            ?: links.values.firstOrNull { it.state.value is LinkState.Ready }

        /** The device's API over the link, or null when it isn't connected and signed in. */
        suspend fun api(method: String, path: String, query: String?, body: String?): LinkCodec.ApiReply? = shown()?.api(method, path, query, body)

        /** Looks at what CANary has again, now. */
        fun poke() = links.values.forEach { it.poke() }

        /** Why the last connection ended, for the screens and the report. */
        fun ended(mac: String?): String = mac?.let { endings[it] }.orEmpty()

        fun send(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            if (Settings.get(context).current.canaries.isEmpty() && action != ACTION_STOP) return
            val intent = Intent(context, CanaryLinkService::class.java).setAction(action).apply(extras)
            // Saying goodbye (the app closed, the car's Bluetooth gone, stop) to a service that isn't running starts nothing.
            if (!running && (action == ACTION_STOP || (action != ACTION_START && action != ACTION_TAKE && !intent.getBooleanExtra(EXTRA_ON, false)))) return
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                EventLog.log("CANary: Android didn't let the link start ($action): ${e.javaClass.simpleName} ${e.message}")
            }
        }

        /** Takes CANary over from the phone that has it: the one the screens show, or the one that is elsewhere. */
        fun take(context: Context, mac: String? = null) {
            val which = mac ?: _states.value.entries.firstOrNull { it.value is LinkState.Elsewhere }?.key ?: Settings.get(context).current.canaryMac ?: return
            send(context, ACTION_TAKE) { putExtra(EXTRA_MAC, which) }
        }

        /** The app came to the front, or left it: while someone looks at it, it connects. */
        fun appVisible(context: Context, on: Boolean) {
            visible = on
            send(context, ACTION_VISIBLE) { putExtra(EXTRA_ON, on) }
        }
    }

    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val keepers = HashMap<String, Job>()
    private val wakes = ConcurrentHashMap<String, Channel<Unit>>()
    /** Android makes one connection "now" at a time; the others wait for their CANary to come into range. */
    private val dialing = Mutex()
    @Volatile private var stopping = false
    @Volatile private var viewers = 0
    @Volatile private var carBt = false
    private val near = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastReason = System.currentTimeMillis()
    @Volatile private var askedUntil = 0L
    @Volatile private var typedCode: String? = null
    /** The CANary this phone is to take over from another one, once. */
    private val taking = ConcurrentHashMap.newKeySet<String>()
    /** A CANary was near or connected since the service started. Otherwise nobody misses it when the app closes. */
    @Volatile private var met = false

    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val on = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON
            Trace.log("app") { "Bluetooth ${if (on) "on" else "changing (${intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)})"}" }
            if (on) nudge()
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        if (!goForeground()) return
        ContextCompat.registerReceiver(this, bluetooth, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        lifecycleScope.launch(Dispatchers.Default) {
            carBt = CarBtState.anyConnected() || CarBtState.probe(this@CanaryLinkService, Settings.get(this@CanaryLinkService).current.carBtMacs)
            try {
                supervise()
            } finally {
                links.values.forEach { it.shutdown() }
                links.clear()
                _collecting.value = null
                _states.value = _states.value.mapValues { (_, s) -> if (s is LinkState.Refused || (s as? LinkState.Failed)?.stuck == true) s else LinkState.Off }
                show()
                stopSelf()
            }
        }
        lifecycleScope.launch { _states.collect { show(); notifyState() } }
        lifecycleScope.launch { _collecting.collect { notifyState(); delay(2_000) } } // every two seconds at most
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        goForeground()
        val on = intent?.getBooleanExtra(EXTRA_ON, false) == true
        Trace.log("app") { "link service: ${intent?.action?.substringAfterLast('.')} $on" }
        when (intent?.action) {
            ACTION_CAR_BT -> carBt = on || CarBtState.anyConnected()
            ACTION_NEAR -> intent.getStringExtra(EXTRA_MAC)?.let { if (on) { near += it; met = true } else near -= it }
            ACTION_VIEW -> viewers = (viewers + if (on) 1 else -1).coerceAtLeast(0)
            ACTION_VISIBLE -> Unit
            ACTION_STOP -> stopping = true
            ACTION_TAKE -> {
                askedUntil = System.currentTimeMillis() + ASKED_MS
                intent.getStringExtra(EXTRA_MAC)?.let { taking += it }
            }
            null -> askedUntil = System.currentTimeMillis() + ASKED_MS // Android started it again after ending it
            else -> {
                askedUntil = System.currentTimeMillis() + ASKED_MS
                intent?.getStringExtra(EXTRA_CODE)?.filter(Char::isDigit)?.takeIf { it.length == 6 }?.let { typedCode = it }
            }
        }
        if (intent?.action != ACTION_STOP) stopping = false
        // someone is here, or CANary is: don't sit out a pause
        if (intent?.action == ACTION_STOP || on || intent?.action == ACTION_START || intent?.action == ACTION_TAKE || intent?.action == null) nudge()
        changed.trySend(Unit)
        return if (stopping) START_NOT_STICKY else START_STICKY
    }

    private fun nudge() {
        wakes.values.forEach { it.trySend(Unit) }
        changed.trySend(Unit)
    }

    override fun onDestroy() {
        running = false
        runCatching { unregisterReceiver(bluetooth) }
        super.onDestroy()
    }

    /** Whether there is any reason to be connected, or to try. */
    private fun wanted(): Boolean {
        if (stopping) return false
        val now = System.currentTimeMillis()
        // never hang up on a CANary that is awake: it says when it is done
        val reason = viewers > 0 || visible || carBt || near.isNotEmpty() || now < askedUntil || links.values.any { it.state.value is LinkState.Ready || relaying(it) }
        if (reason) lastReason = now
        return reason || met && now - lastReason < LINGER_MS && links.values.none { it.slept }
    }

    /** An older CANary goes quiet for minutes while it packs a drive: that isn't the end of it. */
    private fun relaying(l: CanaryLink) = System.currentTimeMillis() - l.lastRelayAt < 10 * 60_000L && l.lastRelayAt > 0 && !l.slept

    /** One keeper for each paired CANary, for as long as there is a reason. */
    private suspend fun supervise() {
        while (lifecycleScope.isActive && wanted()) {
            val paired = Settings.get(this).current.canaries.map { it.mac }
            if (paired.isEmpty()) return
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
            for (mac in paired) if (keepers[mac]?.isActive != true) {
                wakes.getOrPut(mac) { Channel(Channel.CONFLATED) }
                keepers[mac] = lifecycleScope.launch(Dispatchers.Default) { keep(mac) }
            }
            for (mac in keepers.keys.toList()) if (mac !in paired) {
                keepers.remove(mac)?.cancel()
                links.remove(mac)?.shutdown()
                _states.value = _states.value - mac
            }
            withTimeoutOrNull(5_000) { changed.receive() }
        }
        keepers.values.forEach { it.cancel() }
        keepers.clear()
    }

    /** Connects to one CANary and stays, again and again. */
    @SuppressLint("MissingPermission")
    private suspend fun keep(mac: String): Unit = coroutineScope {
        val wake = wakes.getValue(mac)
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return@coroutineScope
        val l = links.getOrPut(mac) { CanaryLink(applicationContext, adapter.getRemoteDevice(mac)) }
        launch { l.state.collect { set(mac, it) } }
        launch { l.collecting.collect { _collecting.value = shown()?.collecting?.value } }
        var misses = 0
        while (isActive) {
            if (!adapter.isEnabled) {
                set(mac, LinkState.Failed("Bluetooth is off", stuck = true))
                pause(wake, 60_000)
                continue
            }
            val code = code(mac)
            // The first tries look for it now. After that the phone's radio waits for it, which costs next to nothing
            // and connects the moment it is in range; a nudge (someone opened the app) makes it look now again.
            val take = taking.remove(mac)
            val asked = System.currentTimeMillis()
            val result = if (misses < 2 || take) dialing.withLock { l.open(code, waitForIt = false, timeoutMs = 15_000, take = take) }
            else waiting(l, code, wake) ?: run { misses = 0; continue }
            if (result is LinkState.Ready) {
                typedCode = null
                met = true
                l.state.first { it !is LinkState.Ready }
                endings[mac] = l.ended
                if (l.slept) { near -= mac; changed.trySend(Unit) }
            }
            when {
                result is LinkState.Refused -> { typedCode = null; untilCode(mac, code, wake) }
                // someone else's phone has it, from the start or by taking it over: keep off it and ask again now and then
                l.state.value is LinkState.Elsewhere -> { misses = 0; untilFree(mac, asked, (l.state.value as LinkState.Elsewhere).waitS * 1000L, wake) }
                result is LinkState.Failed && result.stuck -> { misses = 0; pause(wake, 5 * 60_000) }
                l.slept -> { misses = 2; pause(wake, 45_000) }
                result is LinkState.Ready -> { misses = 0; pause(wake, 700) } // it dropped: straight back
                else -> { misses++; if (pause(wake, if (misses <= 2) 1_500 else 4_000)) misses = 0 }
            }
        }
    }

    private fun code(mac: String) = typedCode ?: CanaryLink.codeFromGarage(this, mac)

    /** Turned away: Glovebox may have the code by now (another phone brought CANary's check-in), or the person types it. */
    private suspend fun untilCode(mac: String, tried: String?, wake: Channel<Unit>) {
        var looks = 0
        do {
            if (looks++ % 12 == 0 && looks < 200) SyncWorker.now(applicationContext)
            code(mac).let { if (it != null && it != tried) return }
        } while (!pause(wake, 5_000))
    }

    /** Waits for the other phone to be done. "Use this phone instead" ends it at once, opening the app asks again. */
    private suspend fun untilFree(mac: String, asked: Long, waitMs: Long, wake: Channel<Unit>) {
        val until = System.currentTimeMillis() + waitMs
        while (true) {
            val left = until - System.currentTimeMillis()
            if (left <= 0 || mac in taking) return
            if (pause(wake, left) && System.currentTimeMillis() - asked > ASK_AGAIN_MS) return
        }
    }

    /** Leaves it to the radio to connect when CANary shows up. Null when a nudge ended the wait: look now instead. */
    private suspend fun waiting(l: CanaryLink, code: String?, wake: Channel<Unit>): LinkState? = coroutineScope {
        val open = async { l.open(code, waitForIt = true, timeoutMs = 10 * 60_000) }
        select<LinkState?> {
            open.onAwait { it }
            wake.onReceive {
                val stillLooking = l.state.value == LinkState.Connecting
                if (stillLooking) l.close()
                open.await().takeUnless { stillLooking }
            }
        }
    }

    /** True when it was cut short by a nudge. */
    private suspend fun pause(wake: Channel<Unit>, ms: Long): Boolean = withTimeoutOrNull(ms) { wake.receive() } != null

    private fun set(mac: String, s: LinkState) { if (_states.value[mac] != s) _states.value = _states.value + (mac to s) }

    /** The screens show the one that is connected; else the one the phone was with last. */
    private fun show() {
        val all = _states.value
        val mine = Settings.get(this).current.canaryMac
        chosen = mine
        val best = all[mine]?.takeIf { it is LinkState.Ready } ?: all.values.firstOrNull { it is LinkState.Ready } ?: all.values.firstOrNull { it is LinkState.Elsewhere } ?: all[mine] ?: all.values.firstOrNull()
        _state.value = best ?: LinkState.Off
    }

    // ───────── notification ─────────

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(this, NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        true
    } catch (e: Exception) {
        EventLog.log("CANary: Android didn't allow the link in the background: ${e.javaClass.simpleName} ${e.message}")
        stopSelf()
        false
    }

    private fun text(): String = when (val st = _state.value) {
        is LinkState.Ready -> {
            val c = _collecting.value
            when {
                c != null && c.drive.isNotEmpty() && c.size > 0 && c.have < c.size && !c.recording -> "Copying a drive, ${(100 * c.have / c.size).toInt()}%"
                c?.driving == true -> "Connected, recording the drive"
                else -> "Connected"
            }
        }
        LinkState.Connecting -> "Looking for CANary"
        LinkState.Pairing -> "Signing in to CANary"
        is LinkState.Elsewhere -> "${Garage.get(this).current.phoneWithCanary(st.by)} has CANary for this drive"
        is LinkState.Refused -> st.reason
        is LinkState.Failed -> if (st.stuck) st.reason else "Looking for CANary"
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
        if (_state.value is LinkState.Elsewhere) {
            val take = PendingIntent.getForegroundService(this, 4, Intent(this, CanaryLinkService::class.java).setAction(ACTION_TAKE)
                .putExtra(EXTRA_MAC, _states.value.entries.firstOrNull { it.value is LinkState.Elsewhere }?.key), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Use this phone instead", take)
        }
        return b
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle((_state.value as? LinkState.Ready)?.let { r -> carName(r.deviceId) ?: r.name.ifBlank { null } } ?: "CANary")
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

    /** The car this phone is in, by the CANary it is connected to. */
    private fun carName(device: String): String? = Carrier.store(this).get(device)?.takeIf { it.vehicleId > 0 && !it.unsure }?.let { c -> Garage.get(this).current.vehicle(c.vehicleId)?.name ?: c.vehicleName }?.ifBlank { null }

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
