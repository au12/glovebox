package com.au12.glovebox.canary

import android.content.Context
import android.os.PowerManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The phone as a courier between the car and Glovebox: what [Courier] copied from CANary is delivered from here as
 * soon as there is internet, whether or not the car is near or the app is open. A round starts the moment something
 * new is on the phone; when the server can't be reached, Android's own scheduler starts the next one once the phone
 * is online again.
 */
object Carrier {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var kept: CourierStore? = null
    private var running = false

    private val _delivery = MutableStateFlow(Delivery())
    val delivery: StateFlow<Delivery> = _delivery.asStateFlow()
    private val _delivered = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Something arrived in Glovebox: CANary can be told. */
    val delivered: SharedFlow<Unit> = _delivered.asSharedFlow()

    @Synchronized
    fun store(context: Context): CourierStore = kept ?: CourierStore(File(context.filesDir, "courier")).also { kept = it }

    /** Something is on the phone to be delivered: start now. */
    fun arrived(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            if (!running) {
                running = true
                scope.launch { for (x in wake) round(app) }
            }
        }
        wake.trySend(Unit)
    }

    /** The person asked, or what was in the way is gone: everything again, now. */
    fun retry(context: Context) {
        store(context).retryNow()
        arrived(context)
    }

    /** One round of deliveries. */
    suspend fun round(context: Context): Delivery = withContext(Dispatchers.IO) {
        val settings = Settings.get(context).current
        val store = store(context)
        if (store.all().isEmpty()) return@withContext Delivery()
        if (!settings.signedIn) return@withContext Delivery(blocked = Blocked.SIGNED_OUT).also { _delivery.value = it }
        store.all().filter { it.vehicleId <= 0 }.forEach { settle(context, it.device) }
        val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glovebox:deliver").apply { acquire(5 * 60_000L) }
        val before = store.all().sumOf { c -> c.drives.count { it.stage == Stage.DELIVERED } }
        val result = try {
            Deliverer(store, GloveboxClient(settings), Settings.get(context).phoneName, progress = {
                _delivery.value = it
                if (it.busy && it.sent >= it.size) _delivered.tryEmit(Unit)
            }).run()
        } finally {
            if (awake.isHeld) runCatching { awake.release() }
        }
        val arrived = store.all().sumOf { c -> c.drives.count { it.stage == Stage.DELIVERED } } - before
        _delivery.value = result
        _delivered.tryEmit(Unit)
        if (arrived > 0) {
            EventLog.log("CANary: $arrived ${if (arrived == 1) "drive" else "drives"} delivered to Glovebox")
            SyncWorker.now(context) // the odometer and what's due have changed
        }
        val waiting = store.all().any { c -> !c.checkinDelivered && c.checkinAt > 0 || c.drives.any { it.stage == Stage.HERE } }
        if (waiting && result.blocked in setOf(Blocked.NOTHING, Blocked.OFFLINE)) DeliveryWorker.later(context)
        result
    }

    /**
     * Finds out which car in Glovebox a CANary is in: by its VIN, by this device having been there before, by the
     * VIN's maker and model year, or because there is only one car. Never a guess between two: then the person is
     * asked. A car they picked themselves stays.
     */
    suspend fun settle(context: Context, device: String) {
        val store = store(context)
        val c = store.get(device) ?: return
        if (c.picked && c.vehicleId > 0) return
        val cars = Garage.get(context).current.vehicles
        val vin = c.vin.uppercase()
        val byVin = if (vin.length == 17) cars.firstOrNull { it.canaryDevice?.vin.equals(vin, true) }?.let { it.id to it.name } ?: CanarySetup.vehicleFor(context, vin) else null
        val found = byVin
            ?: cars.firstOrNull { it.canaryDevice?.id == device && (vin.length != 17 || it.canaryDevice?.vin.isNullOrBlank()) }?.let { it.id to it.name }
            ?: (if (c.vehicleId > 0) return else null)
            ?: VinGuess.match(vin, cars.map { VinGuess.Car(it.id, it.year, it.make) })?.let { m -> m.id to (cars.first { it.id == m.id }.name) }
            ?: cars.singleOrNull()?.let { it.id to it.name }
            ?: return Trace.log("carrier") { "which car $device is in isn't known: asking" }
        if (found.first != c.vehicleId) {
            Trace.log("carrier") { "$device belongs to car ${found.first}" }
            store.belongsTo(device, found.first, found.second, picked = false)
            arrived(context)
        }
    }

    /** The person says which car. */
    fun choose(context: Context, device: String, vehicleId: Int, name: String) {
        store(context).belongsTo(device, vehicleId, name, picked = true)
        retry(context)
    }
}

/** Goes on delivering once the phone is online again, even with the app closed. */
class DeliveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val r = Carrier.round(applicationContext)
        Trace.log("deliver") { "in the background: ${r.blocked} ${r.detail}" }
        return if (r.blocked == Blocked.OFFLINE && runAttemptCount < 20) Result.retry() else Result.success()
    }

    companion object {
        fun later(context: Context) {
            val work = OneTimeWorkRequestBuilder<DeliveryWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInitialDelay(20, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("canary-deliver", ExistingWorkPolicy.KEEP, work)
        }
    }
}
