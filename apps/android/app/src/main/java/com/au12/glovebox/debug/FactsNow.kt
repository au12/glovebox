package com.au12.glovebox.debug

import android.Manifest
import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.canary.CanarySetup
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.DongleFacts
import com.au12.glovebox.canary.Facts
import com.au12.glovebox.canary.LinkState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.DongleState
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.service.CanaryLinkService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** How things stand on this phone, on CANary and on the server right now: what [com.au12.glovebox.canary.Checkup] judges. */
object FactsNow {
    /** What the server and CANary say when asked; kept between looks, since asking takes a moment. */
    data class Asked(val at: Long = 0, val serverMs: Long? = null, val serverError: String = "", val serverVersion: String = "", val canaryOn: Boolean? = null, val canEnable: Boolean = false,
        val inGlovebox: Int? = null, val heardAt: Long = 0, val clockOffS: Long? = null, val storage: Boolean? = null, val storageFreePct: Int? = null, val canaryError: String = "", val waiting: Int? = null,
        val dongleWaiting: Int = 0, val dongleError: String = "")

    fun permission(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun online(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun battery(context: Context) = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) ||
        !context.getSystemService(ActivityManager::class.java).isBackgroundRestricted

    private fun companion(context: Context, mac: String?): Boolean = mac == null || runCatching {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java)
        if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.any { it.deviceMacAddress?.toString().equals(mac, true) }
        else @Suppress("DEPRECATION") cdm.associations.any { it.equals(mac, true) }
    }.getOrDefault(true)

    /** Asks the server and, when it is connected, CANary. */
    suspend fun ask(context: Context): Asked = withContext(Dispatchers.IO) {
        val s = Settings.get(context).current
        val device = s.canaries.firstOrNull { it.mac == s.canaryMac }?.device.orEmpty()
        // for a CANary in a car that isn't in the garage there is no car to ask about, only the server itself
        val c = Carrier.store(context).get(device)
        val car = if (c != null && c.how.isNotEmpty()) c.vehicleId else c?.vehicleId?.takeIf { it > 0 } ?: s.vehicleId
        val (waiting, error) = PhoneCanary.waiting()
        var a = Asked(System.currentTimeMillis(), dongleWaiting = waiting, dongleError = error)
        if (s.signedIn) {
            val t0 = System.currentTimeMillis()
            val r = GloveboxClient(s).send("GET", "/api/app/canary/status?vehicleId=$car")
            a = when {
                r.status == 0 -> a.copy(serverError = r.body)
                r.status == 401 -> a.copy(serverError = "it doesn't know this phone any more")
                !r.body.trimStart().startsWith("{") -> a.copy(serverError = "something else answers in its place (HTTP ${r.status}), such as a Wi-Fi's sign-in page")
                r.status == 404 && car <= 0 || r.status == 200 -> r.json().let { o ->
                    val d = o.optJSONObject("device")
                    a.copy(serverMs = System.currentTimeMillis() - t0, serverVersion = Garage.get(context).current.serverVersion, canaryOn = if (o.has("enabled")) o.optBoolean("enabled") else null,
                        canEnable = o.optBoolean("canEnable"), inGlovebox = d?.optInt("drives"), heardAt = d?.optLong("seenAt") ?: 0)
                }
                else -> a.copy(serverMs = System.currentTimeMillis() - t0, serverError = "HTTP ${r.status}")
            }
            // drives that came another way: neither the phone nor CANary has to bring those
            r.json().optJSONObject("device")?.optJSONArray("driveIds")?.let { ids ->
                if (device.isNotBlank()) Carrier.store(context).serverHas(device, (0 until ids.length()).map { ids.optString(it) }.toSet())
            }
        }
        val st = CanaryLinkService.api("GET", "/api/status", null, null)?.takeIf { it.status == 200 }?.let { runCatching { JSONObject(String(it.body, Charsets.UTF_8)) }.getOrNull() }
        if (st != null) {
            val storage = st.optJSONObject("storage")
            val total = storage?.optLong("total") ?: 0
            a = a.copy(
                clockOffS = st.optJSONObject("device")?.optLong("time")?.takeIf { it > 0 }?.let { it - System.currentTimeMillis() / 1000 },
                storage = storage?.optBoolean("present"), storageFreePct = if (total > 0) (100 * (storage?.optLong("free") ?: 0) / total).toInt() else null,
                canaryError = st.optJSONObject("sync")?.optString("last_error")?.let(CanarySetup::friendly).orEmpty(), waiting = st.optJSONObject("sync")?.optInt("pending_trips"),
            )
        }
        a
    }

    private fun dongle(context: Context, s: SettingsSnapshot, asked: Asked): DongleFacts {
        val live = LiveStatus.current
        val trip = TripStore.get(context).flow.value
        val read = maxOf(trip.lastKmAt, trip.summary?.endAt ?: 0, if (live.phase == TripPhase.ACTIVE) live.lastPollAt else 0)
        return DongleFacts(
            name = s.dongleName ?: "OBD dongle",
            state = when (live.dongle) {
                DongleState.ERROR -> "error"
                DongleState.CONNECTED -> "connected"
                DongleState.CONNECTING, DongleState.WAITING, DongleState.INITIALISING -> "connecting"
                else -> "off"
            },
            said = live.message, driving = live.phase == TripPhase.ACTIVE, seenAgoS = read.takeIf { it > 0 }?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) / 1000 },
            ms = PhoneCanary.now()?.msPerRequest?.toInt(), checks = PhoneCanary.enabled(context), waiting = asked.dongleWaiting, sendError = CanarySetup.friendly(asked.dongleError), odometerError = trip.lastUploadError,
        )
    }

    /** Everything there is to know without asking anyone, with the last answers put in. [names]: people's too; never for a report. */
    fun now(context: Context, asked: Asked = Asked(), names: Boolean = true): Facts {
        val s = Settings.get(context).current
        val garage = Garage.get(context).current
        val nowS = System.currentTimeMillis() / 1000
        val paired = s.canaries.firstOrNull { it.mac == s.canaryMac }
        val c = paired?.device?.takeIf { it.isNotBlank() }?.let { Carrier.store(context).get(it) }
        val link = CanaryLinkService.state.value
        val copying = CanaryLinkService.collecting.value
        val ready = link as? LinkState.Ready
        return Facts(
            permission = permission(context), bluetooth = runCatching { context.getSystemService(BluetoothManager::class.java).adapter.isEnabled }.getOrDefault(true),
            paired = paired != null, companion = companion(context, paired?.mac ?: s.dongleMac?.takeIf { s.dongleKind != "classic" }), link = link, ended = CanaryLinkService.ended(paired?.mac),
            restarts = c?.restarts(nowS * 1000, if (ready != null) 5 * 60_000L else 30 * 60_000L) ?: 0,
            seenAgoS = if (ready != null) 0 else c?.seenAt?.takeIf { it > 0 }?.let { nowS - it / 1000 },
            firmware = ready?.firmware?.ifBlank { null } ?: c?.firmware.orEmpty().ifBlank { if (ready != null && !ready.collects) "Before 0.8" else "" },
            car = copying?.car.orEmpty(), awake = copying?.awake.orEmpty(), clockOffS = asked.clockOffS.takeIf { ready != null }, storage = asked.storage.takeIf { ready != null },
            storageFreePct = asked.storageFreePct.takeIf { ready != null }, canaryError = asked.canaryError,
            onCanary = if (ready != null && !ready.collects) asked.waiting ?: 0 else c?.waiting ?: 0, packing = copying?.packing ?: 0, copying = copying,
            onPhone = c?.here ?: 0, phoneFreeMb = context.filesDir.usableSpace / (1024 * 1024), delivery = Carrier.delivery.value,
            lastDeliveredAgoS = c?.let { maxOf(it.checkinDeliveredAt, it.drives.maxOfOrNull { d -> d.deliveredAt } ?: 0) }?.takeIf { it > 0 }?.let { nowS - it / 1000 },
            online = online(context), signedIn = s.signedIn, serverMs = asked.serverMs, serverError = asked.serverError, serverVersion = asked.serverVersion, canaryOn = asked.canaryOn,
            byVin = garage.canaryByVin, carHow = c?.how.orEmpty(), newCar = c?.takeIf { it.newCar != 0 }?.newCarName, unsure = c?.unsure == true, heard = c == null || c.checkinAt == 0L || c.checkinDelivered,
            elsewhere = (link as? LinkState.Elsewhere)?.let { if (names) garage.phoneWithCanary(it.by) else GarageData().phoneWithCanary(it.by) }.orEmpty(),
            canEnable = asked.canEnable, carName = c?.takeIf { it.vehicleId > 0 }?.let { car -> garage.vehicle(car.vehicleId)?.name ?: car.vehicleName.ifBlank { "car ${car.vehicleId}" } }
                ?: if (ready != null && !ready.collects || paired == null && s.dongleMac != null) s.vehicleName else "",
            dongle = if (s.dongleMac == null || paired != null) null else dongle(context, s, asked),
            inGlovebox = asked.inGlovebox, heardAgoS = asked.heardAt.takeIf { it > 0 }?.let { nowS - it }, battery = battery(context),
        )
    }
}
