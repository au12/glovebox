package com.au12.glovebox.canary

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.au12.glovebox.R
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.Trace
import com.au12.glovebox.sync.SyncWorker
import com.au12.glovebox.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
                scope.launch { for (x in wake) { round(app); again(app) } }
            }
        }
        wake.trySend(Unit)
    }

    /** A drive someone else was sending is looked at again when the server said, not whenever something else comes up. */
    private fun again(context: Context) {
        val now = System.currentTimeMillis()
        val next = store(context).all().flatMap { it.drives }.filter { it.stage == Stage.HERE && it.retryAt > now }.minOfOrNull { it.retryAt } ?: return
        if (next - now < 15 * 60_000L) scope.launch { delay(next - now + 500); wake.trySend(Unit) }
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
            }, news = { CarAlerts.post(context, it) }).run()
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
     * Finds out which car in Glovebox a CANary is in: by its VIN, and nothing beats that. From 0.14 the server settles
     * it when it gets the check-in ([Deliverer]); until then, and between check-ins, the phone shows what its copy of the
     * garage says. With an older server the phone has to know: by this device having been there before, by the VIN's
     * maker and model year, or because there is only one car. Never a guess between two: then the person is asked. A
     * car they picked themselves stays until CANary reads another VIN.
     */
    suspend fun settle(context: Context, device: String) {
        val store = store(context)
        val c = store.get(device) ?: return
        val garage = Garage.get(context).current
        val cars = garage.vehicles
        val vin = c.vin.uppercase()
        if (garage.canaryByVin) {
            // unplugged since: it may be in another car than the one whose VIN it read last. What the person picked goes with the next check-in.
            if (c.unsure || c.picked && c.vehicleId > 0 && !c.checkinDelivered) return
            val listed = garage.canary(device)?.takeIf { !it.unsure && (vin.length != 17 || it.vin.equals(vin, true)) }
            val there = listed?.let { garage.vehicle(it.vehicleId) }
            val v = garage.byVin(vin)?.takeIf { it.canEdit } ?: there
            if (v != null) {
                if (v.id == c.vehicleId) return
                Trace.log("carrier") { "$device is in car ${v.id}, by Glovebox's list" }
                store.placed(device, v.id, v.name, if (there?.id == v.id) c.how.ifEmpty { "vin" } else "vin")
                return
            }
            // a car that isn't in the garage: what Glovebox calls it by now, or that someone said it isn't theirs
            if (listed == null || listed.vehicleId > 0 || c.vehicleId > 0) return
            val new = garage.newCars.firstOrNull { it.id == listed.newCar }
            if (new != null && (new.id != c.newCar || new.name != c.newCarName)) store.placed(device, 0, "", "new", new.id, new.name)
            else if (listed.newCar == 0 && c.newCar != 0) store.placed(device, 0, "", "not_mine")
            return
        }
        if (c.picked && c.vehicleId > 0) return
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

    /** The garage was just synced: a car added on the web, or a CANary put in another one there, shows on the phone too. */
    suspend fun settleAll(context: Context) = store(context).all().forEach { settle(context, it.device) }

    /**
     * The person says which car. The server hears it at once if it can: the car's VIN is that car's from then on, and
     * the drives recorded with it move along. [said] gets its reason when it doesn't agree.
     */
    fun choose(context: Context, device: String, vehicleId: Int, name: String, said: (String?) -> Unit = {}) {
        val app = context.applicationContext
        store(app).belongsTo(device, vehicleId, name, picked = true)
        scope.launch {
            var why: String? = null
            if (Garage.get(app).current.canaryByVin) try {
                GloveboxClient(Settings.get(app).current).canaryPut(device, vehicleId)
                Trace.log("carrier") { "$device put in car $vehicleId by hand" }
                SyncWorker.now(app)
            } catch (e: GloveboxClient.HttpError) {
                Trace.log("carrier") { "$device in car $vehicleId: the server said ${e.code} ${e.message}" }
                if (e.code != 404) why = e.message // 404: it has never checked in, and the first check-in names this car
            } catch (e: Exception) {
                Trace.log("carrier") { "$device in car $vehicleId: the server can't be reached; it goes with the check-in" }
            }
            retry(app)
            withContext(Dispatchers.Main) { said(why) }
        }
    }
}

/** What Glovebox said about where a CANary is that its person should hear about. Without a sound: it may be while driving. */
object CarAlerts {
    const val CHANNEL = "cars"

    fun createChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "CANary and your cars", NotificationManager.IMPORTANCE_LOW).apply {
            description = "CANary was moved to another car, or is in one that isn't in your garage yet."
        })
    }

    fun words(news: CarNews): Pair<String, String> = when (news) {
        is CarNews.Moved -> "CANary moved to the ${news.to}" to "It was in the ${news.from} before. It read the VIN by itself, so its drives and odometer go to the ${news.to} now."
        is CarNews.NewCar -> "CANary is in a car that isn't in your garage" to (if (news.name.isBlank()) "" else "It looks like a ${news.name}. ") + "Its drives are kept. Tap to add the car."
    }

    fun post(context: Context, news: CarNews) {
        val (title, text) = words(news)
        EventLog.log("CANary: ${title.removePrefix("CANary ")}")
        SyncWorker.now(context) // the garage shows it too
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 5, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setSilent(true).setContentIntent(open).build()
        context.getSystemService(NotificationManager::class.java).notify("cars".hashCode(), n)
    }
}

/** Goes on delivering once the phone is online again, even with the app closed. */
class DeliveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val r = Carrier.round(applicationContext)
        Trace.log("deliver") { "in the background: ${r.blocked} ${r.detail}" }
        // a drive that is waiting for someone else's upload to end counts as well: this app may not be running by then
        val aside = Carrier.store(applicationContext).all().any { c -> c.drives.any { it.stage == Stage.HERE && it.retryAt > System.currentTimeMillis() && it.tries == 0 } }
        return if ((r.blocked == Blocked.OFFLINE || aside) && runAttemptCount < 20) Result.retry() else Result.success()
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
