package com.au12.glovebox.dongle

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.au12.glovebox.ble.SppSerial
import com.au12.glovebox.canary.BleConnection
import com.au12.glovebox.canary.KnownDongles
import com.au12.glovebox.debug.Trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/** Something nearby that could be in the car's OBD port. */
data class Nearby(
    val kind: Kind,
    /** Bluetooth address, or the network address of a Wi-Fi dongle. */
    val address: String,
    val name: String,
    /** What to call it: a known dongle's product name, else its own. */
    val label: String,
    /** 4 a CANary device, 3 a known dongle, 2 named like one, 1 perhaps, 0 something else. */
    val score: Int,
    val rssi: Int? = null,
    /** Classic Bluetooth: Android has to pair with it before anything can connect. */
    val bonded: Boolean = true,
    /** What it advertises, for a dongle report. */
    val services: List<String> = emptyList(),
    val maker: Int? = null,
) {
    enum class Kind { CANARY, BLE, CLASSIC, WIFI }
    val key: String get() = "$kind $address"
}

/**
 * Looks for CANary devices and OBD dongles of every kind for a while: Bluetooth LE, classic Bluetooth, and a Wi-Fi
 * dongle when the phone has joined its network. Only while a screen that shows the list is open.
 */
@SuppressLint("MissingPermission")
class NearbyScan(private val context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val _found = MutableStateFlow<List<Nearby>>(emptyList())
    val found: StateFlow<List<Nearby>> = _found.asStateFlow()
    private var wifi: Job? = null
    private var on = false
    /** The Wi-Fi a dongle was found on, to reach it although it has no internet. */
    @Volatile var wifiNetwork: Network? = null
        private set

    private val le = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) = seen(r)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::seen)
        override fun onScanFailed(code: Int) { Trace.log("dongle") { "scan failed: $code" } }
    }

    private val classic = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (d.type == BluetoothDevice.DEVICE_TYPE_LE) return
            classic(d, i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt().takeIf { it > -200 })
        }
    }

    private fun seen(r: ScanResult) {
        val rec = r.scanRecord
        val uuids = rec?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        val name = rec?.deviceName ?: runCatching { r.device.name }.getOrNull().orEmpty()
        val maker = rec?.manufacturerSpecificData?.takeIf { it.size() > 0 }?.keyAt(0)
        if (uuids.any { it.equals(BleConnection.SERVICE.toString(), true) }) {
            put(Nearby(Nearby.Kind.CANARY, r.device.address, name, name.ifBlank { "CANary" }, 4, r.rssi, services = uuids))
            return
        }
        val (score, label) = KnownDongles.likely(context, name, uuids.joinToString(","))
        put(Nearby(Nearby.Kind.BLE, r.device.address, name, label, score, r.rssi, services = uuids, maker = maker))
    }

    private fun classic(d: BluetoothDevice, rssi: Int?) {
        val name = runCatching { d.name }.getOrNull().orEmpty()
        val (score, label) = KnownDongles.likely(context, name, null)
        val serial = d.uuids?.any { it.uuid == SppSerial.SPP } == true
        // car radios, headphones and watches are paired with phones by the dozen: only what is named like a dongle, or has a serial port
        if (score == 0 && !serial) return
        put(Nearby(Nearby.Kind.CLASSIC, d.address, name, label, maxOf(score, 1), rssi, d.bondState == BluetoothDevice.BOND_BONDED, d.uuids?.map { it.uuid.toString() }.orEmpty()))
    }

    @Synchronized
    private fun put(n: Nearby) {
        val old = _found.value.firstOrNull { it.key == n.key }
        // a name often comes in only some of the packets
        val now = if (old != null && n.name.isBlank() && old.name.isNotBlank()) old.copy(rssi = n.rssi) else n.copy(services = (n.services + old?.services.orEmpty()).distinct(), maker = n.maker ?: old?.maker)
        _found.value = (_found.value.filter { it.key != n.key } + now).sortedWith(compareByDescending<Nearby> { it.score }.thenByDescending { (it.rssi ?: -100) / 8 }.thenBy { it.label })
    }

    fun start() {
        if (on) return
        on = true
        runCatching { adapter?.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), le) }
        runCatching {
            ContextCompat.registerReceiver(context, classic, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
            adapter?.startDiscovery()
        }
        runCatching { adapter?.bondedDevices?.forEach { if (it.type != BluetoothDevice.DEVICE_TYPE_LE) classic(it, null) } }
        wifi = CoroutineScope(Dispatchers.IO).launch { lookOnWifi() }
    }

    fun stop() {
        if (!on) return
        on = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(le) }
        runCatching { adapter?.cancelDiscovery() }
        runCatching { context.unregisterReceiver(classic) }
        wifi?.cancel()
    }

    /** Wi-Fi dongles are a network without internet, with a port that talks. Nobody's home network is asked. */
    private suspend fun lookOnWifi() = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@withContext
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue
            val gateway = cm.getLinkProperties(net)?.routes?.firstNotNullOfOrNull { it.gateway?.hostAddress?.takeIf { a -> '.' in a && a != "0.0.0.0" } }
            for ((host, port) in listOfNotNull("192.168.0.10" to 35000, gateway?.let { it to 35000 }, gateway?.let { it to 23 }).distinct()) {
                val open = runCatching { Socket().use { s -> net.bindSocket(s); s.connect(InetSocketAddress(host, port), 1_500) }; true }.getOrDefault(false)
                if (!open) continue
                wifiNetwork = net
                put(Nearby(Nearby.Kind.WIFI, "$host:$port", "Wi-Fi dongle", "Wi-Fi dongle", 2))
                return@withContext
            }
        }
    }
}
