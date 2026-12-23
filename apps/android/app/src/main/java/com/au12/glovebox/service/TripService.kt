package com.au12.glovebox.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.au12.glovebox.GloveboxApp
import com.au12.glovebox.R
import com.au12.glovebox.ble.BleSerial
import com.au12.glovebox.ble.SerialLink
import com.au12.glovebox.ble.SppSerial
import com.au12.glovebox.canary.CarAlerts
import com.au12.glovebox.canary.CarNews
import com.au12.glovebox.canary.EngineNow
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.DongleState
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.Status
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.data.TripSummary
import com.au12.glovebox.data.UploadOutcome
import com.au12.glovebox.obd.CarReader
import com.au12.glovebox.obd.Elm327
import com.au12.glovebox.obd.OdoResult
import com.au12.glovebox.obd.RpmResult
import com.au12.glovebox.ui.MainActivity
import com.au12.glovebox.ui.chooseVehicle
import com.au12.glovebox.upload.UploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat

/**
 * Runs while the car is around. Life cycle of a drive:
 *
 *  1. Woken by: the car's Bluetooth connecting (ACL), the paired dongle appearing (companion
 *     device presence), or opening the app.
 *  2. Connects to the dongle over BLE and idles, reading only the adapter's own voltage
 *     (ATRV - no CAN traffic, so a parked car is never kept awake).
 *  3. A trip starts when Android Auto is projecting, the car's Bluetooth is linked, or the
 *     voltage jumps above the charging threshold - and the car answers. With CANary's checks on
 *     any car that answers will do; without them it takes an odometer reading, since that is
 *     all there is to record.
 *  4. During the trip CANary's engine has the dongle and gives the odometer too. Without it the
 *     odometer is read once a minute (one tiny request).
 *  5. The trip ends when Android Auto/car Bluetooth drop and the engine is off, or the car stops
 *     answering. The last reading is queued for upload to LubeLogger (WorkManager, needs network).
 */
class TripService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.au12.glovebox.START"
        const val ACTION_DONGLE_GONE = "com.au12.glovebox.DONGLE_GONE"
        const val ACTION_CAR_BT = "com.au12.glovebox.CAR_BT"
        const val ACTION_READ_NOW = "com.au12.glovebox.READ_NOW"
        const val ACTION_STOP = "com.au12.glovebox.STOP"
        const val EXTRA_REASON = "reason"
        const val EXTRA_CONNECTED = "connected"

        private const val NOTIF_ID = 42
        private const val FROM_ENGINE = "CANary"
        private const val TICK_MS = 15_000L             // ATRV cadence (adapter-only, no CAN)
        private const val POLL_MS = 60_000L             // odometer cadence during a trip
        private const val PROBE_EVERY_MS = 60_000L      // retry cadence while a level trigger holds
        private const val ENGINE_OFF_GRACE_MS = 150_000L // > typical auto start/stop pause
        // Release the dongle and stop once the car's Bluetooth has been gone this long with no trip
        // (long enough to ride out a Bluetooth hiccup or finish a manual "Read now").
        private const val LINGER_MS = 90_000L
        // The dongle's connection dropped in the middle of a drive: so long the same drive goes on when it is back.
        private const val DROP_GRACE_MS = 120_000L

        fun start(context: Context, reason: String) =
            send(context, ACTION_START) { putExtra(EXTRA_REASON, reason) }

        fun send(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            val intent = Intent(context, TripService::class.java).setAction(action).apply(extras)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                EventLog.log("Could not start trip service ($action): ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    private val settings by lazy { Settings.get(this) }
    private val store by lazy { TripStore.get(this) }

    @Volatile private var aaConnected = false
    @Volatile private var carBtConnected = false
    @Volatile private var readNowRequested = false
    @Volatile private var stopping = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var serial: SerialLink? = null

    // Trip bookkeeping (only touched from the loop coroutine)
    private var tripActive = false
    private var tripStartKm = -1L
    private var suspectKm = -1L
    private var droppedAt = 0L
    private var engineOdoAt = 0L

    override fun onCreate() {
        super.onCreate()
        if (!goForeground("Starting…")) return
        LiveStatus.update { it.copy(serviceRunning = true, message = "") }

        CarConnection(this).type.observe(this) { type ->
            val aa = type == CarConnection.CONNECTION_TYPE_PROJECTION
            if (aa != aaConnected) {
                aaConnected = aa
                LiveStatus.update { it.copy(androidAuto = aa) }
                EventLog.log("Android Auto ${if (aa) "connected" else "disconnected"}")
                wake.trySend(Unit)
            }
        }

        loop = lifecycleScope.launch(Dispatchers.Default) {
            carBtConnected = CarBtState.anyConnected() ||
                CarBtState.probe(this@TripService, settings.current.carBtMacs)
            LiveStatus.update { it.copy(carBluetooth = carBtConnected) }
            try {
                runLoop()
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    EventLog.log("Service error: ${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                if (tripActive) endTrip("service stopping")
                serial?.close()
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        goForeground(notificationText())
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                stopping = false
                intent?.getStringExtra(EXTRA_REASON)?.let { EventLog.log("Connecting to dongle: $it") }
            }
            ACTION_DONGLE_GONE -> EventLog.log("Dongle no longer advertising")
            ACTION_CAR_BT -> {
                val c = intent?.getBooleanExtra(EXTRA_CONNECTED, false) ?: false
                carBtConnected = c || CarBtState.anyConnected()
                LiveStatus.update { it.copy(carBluetooth = carBtConnected) }
                if (c) stopping = false
            }
            ACTION_READ_NOW -> readNowRequested = true
            ACTION_STOP -> {
                EventLog.log("Stop requested")
                stopping = true
            }
        }
        wake.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        stopping = true
        loop?.cancel()
        serial?.close()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        LiveStatus.update {
            Status(serviceRunning = false, androidAuto = it.androidAuto, carBluetooth = it.carBluetooth,
                dongle = if (settings.current.dongleMac == null) DongleState.NOT_PAIRED else DongleState.STOPPED)
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- main loop

    private suspend fun runLoop() {
        var firstAttempt = true
        var lastActivityAt = System.currentTimeMillis()
        while (lifecycleScope.isActive && !stopping) {
            val s = settings.current
            val mac = s.dongleMac
            if (mac == null) {
                setDongle(DongleState.NOT_PAIRED, "Pair the OBD dongle in the app")
                return
            }
            if (!hasBtPermission()) {
                setDongle(DongleState.ERROR, "Nearby devices permission missing")
                return
            }
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                setDongle(DongleState.ERROR, "Bluetooth is off")
                if (!carSignal() && idleFor(lastActivityAt)) return
                withTimeoutOrNull(30_000) { wake.receive() }
                continue
            }

            val device = adapter.getRemoteDevice(mac)
            val link: SerialLink = if (s.dongleKind == "classic") SppSerial(device) else BleSerial(this, device, s.dongleName)
            serial = link
            val connected = if (firstAttempt) {
                setDongle(DongleState.CONNECTING)
                link.connect(autoConnect = false, timeoutMs = 20_000)
            } else {
                // Background reconnect: the controller watches for the dongle at low duty cycle.
                setDongle(DongleState.WAITING)
                link.connect(autoConnect = true, timeoutMs = 60_000L)
            }
            firstAttempt = false
            if (!connected) {
                if (tripActive && System.currentTimeMillis() - droppedAt > DROP_GRACE_MS) endTrip("dongle link lost")
                if (carSignal()) lastActivityAt = System.currentTimeMillis()
                if (idleFor(lastActivityAt)) {
                    EventLog.log("Dongle not reachable and the car's Bluetooth is gone; stopping")
                    return
                }
                continue
            }

            setDongle(DongleState.INITIALISING)
            val elm = Elm327(link)
            elm.bmwVariableDlc = settings.current.bmwVariableDlc
            if (!elm.init()) {
                val another = link.wrongChannel()
                link.close()
                if (another) { firstAttempt = true; delay(1_000); continue }
                setDongle(DongleState.ERROR, "The dongle connects but doesn't answer. Settings › Help and support › Test an OBD dongle says more.")
                delay(10_000)
                continue
            }
            LiveStatus.update { it.copy(dongle = DongleState.CONNECTED, elmVersion = elm.version, message = "") }
            updateNotification()

            val reader = CarReader(elm).apply {
                onFrameVariantLearned = { v -> settings.update { putBoolean("bmwVariableDlc", v) } }
            }
            val idleExit = session(link, reader)
            PhoneCanary.dongleGone()
            link.close()
            // Bluetooth hiccups; while the phone is still in the car the drive goes on when the dongle is back
            if (tripActive && (!carSignal() || stopping)) endTrip("dongle link lost")
            else if (tripActive) { droppedAt = System.currentTimeMillis(); firstAttempt = true; EventLog.log("Dongle connection lost during the drive; connecting again") }
            lastActivityAt = System.currentTimeMillis()
            if (idleExit) return
        }
    }

    /** Returns true when leaving because the car is gone (no Bluetooth/AA, no trip) for [LINGER_MS]. */
    private suspend fun session(link: SerialLink, reader: CarReader): Boolean {
        var probeArmed = true
        var lastProbeAt = 0L
        var lastOdoAt = 0L
        var failures = 0
        var lastEngineRunningAt = 0L
        var prevSignal = carSignal()
        var lastActivityAt = System.currentTimeMillis()
        var engineMet = false
        if (tripActive) link.busy(true) // the drive goes on after a dropped connection

        while (link.connected.value && !stopping) {
            val now = System.currentTimeMillis()
            val s = settings.current
            val engine = PhoneCanary.enabled(this)

            // 1. Adapter voltage: free (no CAN frames), used as an "engine just started" hint. During a drive with
            //    CANary's checks the engine has the dongle to itself, and asks for the voltage too.
            val v = if (engine && tripActive) PhoneCanary.now()?.voltage?.toFloat() else reader.voltage()
            if (!link.connected.value) break
            LiveStatus.update { it.copy(voltage = v ?: it.voltage) }
            var voltageEdge = false
            if (v != null) {
                if (v >= s.voltageThreshold && probeArmed) { voltageEdge = true; probeArmed = false }
                if (v < s.voltageThreshold - 0.3f) probeArmed = true
            }

            val signal = carSignal()
            val signalFell = prevSignal && !signal
            prevSignal = signal
            val manual = readNowRequested.also { readNowRequested = false }

            if (!tripActive) {
                LiveStatus.update { it.copy(phase = TripPhase.WATCHING) }
                val trigger = when {
                    manual -> "manual read"
                    signal && now - lastProbeAt >= PROBE_EVERY_MS ->
                        if (aaConnected && s.useAndroidAuto) "Android Auto" else "car Bluetooth"
                    voltageEdge -> "voltage %.1f V".format(v)
                    else -> null
                }
                if (trigger != null) {
                    lastProbeAt = now
                    // A car this phone has read before answers the same question first; a new one is CANary's to get to know.
                    val known = if (!engine || s.odoSource != null) reader.readOdometer(s.odoSource).also { PhoneCanary.shared() } else null
                    var began = false
                    if (known is OdoResult.Ok) {
                        accept(known)
                        startTrip(known.km, trigger)
                        began = true
                    } else if (engine && known !is OdoResult.NoResponse) {
                        val n = PhoneCanary.lookForCar(this, link) { !link.connected.value || stopping }
                        if (n?.awake == true) {
                            engineOdometer(n)
                            startTrip(if (n.odometerAt * 1000 >= now) n.odometerKm.toLong() else -1, trigger)
                            began = true
                        } else EventLog.log("Probe ($trigger): car not answering (asleep)")
                    } else when (known) {
                        is OdoResult.Failed -> EventLog.log("Probe ($trigger) failed: ${known.why}")
                        else -> EventLog.log("Probe ($trigger): car not answering (asleep)")
                    }
                    if (began) {
                        failures = 0
                        lastOdoAt = now
                        lastEngineRunningAt = now
                        if (engine) link.busy(true)
                    }
                    LiveStatus.update { it.copy(lastPollAt = now) }
                }
            } else {
                val n = if (engine) PhoneCanary.now() else null
                if (n != null) {
                    if (signalFell || manual) PhoneCanary.lastOdometer(this, link)
                    val e = PhoneCanary.now() ?: n
                    engineOdometer(e)
                    LiveStatus.update { it.copy(engineRpm = e.rpm?.toInt(), lastPollAt = now) }
                    if (signal || (e.rpm ?: 0.0) > 0) lastEngineRunningAt = now
                    if (e.awake) engineMet = true
                    if (e.off && engineMet) failures = 3 // it was talking to the car, and the car stopped answering
                    else if (e.off && now - lastProbeAt >= PROBE_EVERY_MS) { lastProbeAt = now; PhoneCanary.wake() }
                    PhoneCanary.alerts(this)
                    PhoneCanary.trace()
                }
                // Without the engine, or for a car whose odometer only OdoSync's own way of asking gets
                if (n == null || (!n.readsOdometer && s.odoSource != null && now - lastOdoAt >= POLL_MS)) if (now - lastOdoAt >= POLL_MS || manual || signalFell) {
                    lastOdoAt = now
                    when (val r = reader.readOdometer(s.odoSource)) {
                        is OdoResult.Ok -> { accept(r); failures = 0 }
                        OdoResult.NoResponse -> failures++
                        is OdoResult.Failed -> failures++
                    }
                    // Engine state only matters when there's no AA/Bluetooth signal to go by
                    // (or it just dropped). With AA up we stay in BMW mode: one request a minute.
                    if (n == null && (!signal || signalFell)) {
                        when (val rpm = reader.readRpm()) {
                            is RpmResult.Ok -> {
                                LiveStatus.update { it.copy(engineRpm = rpm.rpm) }
                                if (rpm.rpm > 0) lastEngineRunningAt = now
                            }
                            else -> LiveStatus.update { it.copy(engineRpm = null) }
                        }
                    } else if (signal) {
                        lastEngineRunningAt = now // AA/Bluetooth up = car in use
                    }
                    LiveStatus.update { it.copy(lastPollAt = now) }
                    PhoneCanary.shared()
                }
                val engineOffFor = now - lastEngineRunningAt
                // signalFell forced a fresh RPM read above, so this is current.
                val engineRunningNow = (LiveStatus.current.engineRpm ?: 0) > 0
                val endReason = when {
                    failures >= 3 -> "car stopped answering"
                    // AA/Bluetooth hiccup mid-drive with the engine running: keep the trip going.
                    signalFell && !engineRunningNow -> "car Bluetooth/Android Auto disconnected"
                    !signal && engineOffFor >= ENGINE_OFF_GRACE_MS -> "engine off"
                    else -> null
                }
                if (endReason != null) {
                    link.busy(false)
                    endTrip(endReason)
                    failures = 0
                    probeArmed = false // need the voltage to dip and rise again before re-probing
                    lastProbeAt = now
                }
            }

            val viewing = engine && PhoneCanary.viewing
            if (tripActive || signal || manual || viewing) lastActivityAt = now
            if (!tripActive && now - lastActivityAt > LINGER_MS) {
                EventLog.log("Not in the car any more; releasing the dongle")
                PhoneCanary.driveEnded(this, "phone: left the car") // one begun while its pages were open
                return true
            }
            updateNotification()
            if (engine && (tripActive || viewing)) {
                // CANary's engine has the dongle until the next tick, or until something wakes us.
                var woken = false
                PhoneCanary.driveFor(this, link, TICK_MS) { woken || !link.connected.value || stopping ||
                    (wake.tryReceive().isSuccess.also { if (it) woken = true }) }
            } else {
                withTimeoutOrNull(TICK_MS) { wake.receive() }
            }
        }
        return false
    }

    // ---------------------------------------------------------------- trip helpers

    /**
     * The dongle may have gone to another car. When that car's VIN is one of the garage's, it is that car's dongle from
     * here on; what it reads never goes to a car it isn't in. Returns -1 for a car that isn't known (yet).
     */
    private fun whose(): Int {
        val garage = Garage.get(this).current
        val s = settings.current
        val car = garage.carOf(PhoneCanary.vin(), s.vehicleId)
        if (car > 0 && car != s.vehicleId) garage.vehicle(car)?.let { v ->
            EventLog.log("The dongle is in the ${v.name} now, by its VIN" + if (s.vehicleName.isBlank()) "" else " (it was in the ${s.vehicleName})")
            chooseVehicle(this, v.id, v.name, v.odometerUnit, moved = true)
            if (s.vehicleId > 0) CarAlerts.post(this, CarNews.Moved("dongle", s.vehicleName, v.name))
        }
        if (car < 0 && !strange) EventLog.log("The odometer isn't written: this doesn't look like the ${s.vehicleName}, by its VIN")
        strange = car < 0
        return car
    }
    private var strange = false

    private fun accept(r: OdoResult.Ok) {
        if (whose() < 0) return
        val last = store.current.lastKm
        if (last > 0 && (r.km < last || r.km > last + 3000) && r.km != suspectKm) {
            // Implausible jump: only believe it if the next read says the same thing.
            EventLog.log("Ignoring suspicious reading ${r.km} km (${r.source}); last was $last km")
            suspectKm = r.km
            return
        }
        suspectKm = -1
        store.recordReading(r.km, r.source)
        if (settings.current.odoSource != r.source && r.source != FROM_ENGINE) {
            settings.update { putString("odoSource", r.source) }
            EventLog.log("Odometer source: ${r.source}")
        }
    }

    /** A reading the engine took since the last one it gave. */
    private fun engineOdometer(n: EngineNow) {
        if (n.odometerKm <= 0 || n.odometerAt <= engineOdoAt || System.currentTimeMillis() / 1000 - n.odometerAt > 600) return
        if (whose() < 0) return
        engineOdoAt = n.odometerAt
        accept(OdoResult.Ok(n.odometerKm.toLong(), FROM_ENGINE))
        if (tripActive && tripStartKm <= 0) { // the drive began before it was known
            tripStartKm = n.odometerKm.toLong()
            store.markTrip(tripStartKm, null, keepTime = true)
            LiveStatus.update { it.copy(tripStartKm = tripStartKm) }
        }
    }

    /** [km]: -1 when this car's odometer isn't known (yet). */
    private fun startTrip(read: Long, trigger: String) {
        val km = if (whose() < 0) -1 else read
        tripActive = true
        tripStartKm = km
        store.markTrip(km, null)
        val s = settings.current
        EventLog.log("Trip started ($trigger)" + if (km > 0) " at $km km = ${s.toUploadValue(km)} ${s.uploadUnit.label}" else ", odometer not known yet")
        LiveStatus.update { it.copy(phase = TripPhase.ACTIVE, tripSince = System.currentTimeMillis(), tripStartKm = km) }
    }

    private fun endTrip(reason: String) {
        tripActive = false
        val another = whose() < 0
        if (another) tripStartKm = -1
        val st = store.current
        val s = settings.current
        val measured = PhoneCanary.now()?.takeIf { it.driving }?.distanceKm?.let { Math.round(it) } ?: 0
        if (tripStartKm > 0) store.markTrip(null, st.lastKm)
        val driven = if (tripStartKm > 0 && st.lastKm > 0) st.lastKm - tripStartKm else measured
        EventLog.log("Trip ended ($reason): ${st.lastKm} km = ${s.toUploadValue(st.lastKm)} ${s.uploadUnit.label}, +$driven km")
        LiveStatus.update { it.copy(phase = TripPhase.IDLE, tripSince = 0, tripStartKm = -1, engineRpm = null) }
        PhoneCanary.driveEnded(this, "phone: $reason")
        var outcome = UploadOutcome.ALREADY_THERE
        if (st.pendingKm > 0 && !another) {
            val value = s.toUploadValue(st.pendingKm)
            outcome = when {
                !s.lubeLoggerConfigured -> UploadOutcome.NOT_CONFIGURED
                st.lastUploadedValue >= 0 && value < st.lastUploadedValue + s.minDelta -> UploadOutcome.BELOW_MIN
                s.wifiOnly -> UploadOutcome.WAITING_WIFI
                else -> UploadOutcome.QUEUED
            }
            if (outcome == UploadOutcome.BELOW_MIN) store.clearPendingIfAtMost(st.pendingKm)
            else if (outcome != UploadOutcome.NOT_CONFIGURED) UploadWorker.enqueue(this, "trip end")
        }
        // A dismissable summary replaces the ongoing notification once the car is gone.
        // Skip it for "trips" that went nowhere (sitting in the car with the radio on).
        if (driven > 0) {
            val known = tripStartKm > 0
            store.saveSummary(TripSummary(if (known) tripStartKm else -1, if (known) st.lastKm else -1, store.current.tripStartAt.takeIf { it > 0 }
                ?: System.currentTimeMillis(), System.currentTimeMillis(), if (another) UploadOutcome.OTHER_CAR else if (known) outcome else UploadOutcome.NO_ODOMETER, measuredKm = measured))
            TripNotifier.show(this)
        }
        tripStartKm = -1
    }

    private fun carSignal(): Boolean =
        (settings.current.useAndroidAuto && aaConnected) || carBtConnected

    private fun idleFor(since: Long) = System.currentTimeMillis() - since > LINGER_MS

    private fun hasBtPermission() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun setDongle(state: DongleState, message: String = "") {
        LiveStatus.update { it.copy(dongle = state, message = message) }
        if (message.isNotEmpty()) EventLog.log(message)
        updateNotification()
    }

    // ---------------------------------------------------------------- notification

    private fun goForeground(text: String): Boolean = try {
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(text),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        true
    } catch (e: Exception) {
        EventLog.log("Foreground start refused: ${e.javaClass.simpleName} ${e.message}")
        stopSelf()
        false
    }

    // This notification only exists while the service runs, i.e. while you're in the car (or
    // right after tapping Read now); it disappears when the car's Bluetooth goes away.
    private fun notificationText(): String {
        val st = LiveStatus.current
        val s = settings.current
        val km = store.current.lastKm
        val odo = if (km > 0) NumberFormat.getIntegerInstance().format(s.toUploadValue(km)) + " " + s.uploadUnit.label else "—"
        return when {
            st.phase == TripPhase.ACTIVE -> {
                val driven = if (st.tripStartKm > 0 && km > 0) km - st.tripStartKm else 0
                val mins = ((System.currentTimeMillis() - st.tripSince) / 60_000).coerceAtLeast(0)
                "+${TripNotifier.distance(driven, s.uploadUnit)} · $mins min · $odo"
            }
            st.dongle == DongleState.CONNECTED -> "Connected to the dongle · $odo"
            else -> st.dongle.label
        }
    }

    private fun notificationTitle(): String =
        if (LiveStatus.current.phase == TripPhase.ACTIVE) "Drive in progress" else "Glovebox"

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(this, GloveboxApp.CHANNEL_SERVICE)
        if (LiveStatus.current.phase == TripPhase.ACTIVE && PhoneCanary.enabled(this)) {
            val mark = PendingIntent.getBroadcast(this, 3, Intent(this, MarkReceiver::class.java).setAction(MarkReceiver.ACTION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Mark this moment", mark)
        }
        return b
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(notificationTitle())
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    private var lastNotifText = ""

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        val text = notificationTitle() + notificationText()
        if (text == lastNotifText) return
        lastNotifText = text
        if (stopping) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(notificationText()))
    }
}
