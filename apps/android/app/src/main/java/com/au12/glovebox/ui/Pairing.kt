package com.au12.glovebox.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.Parcelable
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import com.au12.glovebox.dongle.Nearby
import com.au12.glovebox.service.TripService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Companion-device pairing for the OBD dongle. This is not Bluetooth bonding (the dongle is
 * never paired in Android's Bluetooth settings and never shows up as an audio device); it just
 * tells Android "this app owns that BLE device", which unlocks presence wake-ups and
 * background foreground-service starts.
 */
class DonglePairing(private val activity: ComponentActivity) {

    private val cdm = activity.getSystemService(CompanionDeviceManager::class.java)
    private var handled: String? = null

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode != Activity.RESULT_OK) {
            EventLog.log("Dongle pairing cancelled")
            return@registerForActivityResult
        }
        val data = res.data ?: return@registerForActivityResult
        if (Build.VERSION.SDK_INT >= 33) {
            IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
                ?.let { onAssociation(it); return@registerForActivityResult }
        }
        @Suppress("DEPRECATION")
        val p = IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_DEVICE, Parcelable::class.java)
        val device: BluetoothDevice? = when (p) {
            is ScanResult -> p.device
            is BluetoothDevice -> p
            else -> null
        }
        val name = (p as? ScanResult)?.scanRecord?.deviceName
        device?.let { saved(it.address, name ?: safeName(it), associationId = null) }
    }

    private var picked: Nearby? = null
    private var whenSaved: () -> Unit = {}

    /** Makes the dongle someone tapped in the list this app's companion, which Android asks to confirm once. */
    @SuppressLint("MissingPermission")
    fun start(what: Nearby, onSaved: () -> Unit) {
        handled = null
        picked = what
        whenSaved = onSaved
        val classic = what.kind == Nearby.Kind.CLASSIC
        if (classic && !what.bonded) {
            // Android pairs it (the code is usually 1234 or 0000); the companion link is made once that is done
            val device = activity.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.getRemoteDevice(what.address) ?: return
            device.createBond()
            activity.lifecycleScope.launch {
                repeat(120) { if (device.bondState != BluetoothDevice.BOND_BONDED) delay(500) }
                if (device.bondState == BluetoothDevice.BOND_BONDED) start(what.copy(bonded = true), onSaved)
                else EventLog.log("The dongle wasn't paired")
            }
            return
        }
        val request = AssociationRequest.Builder()
            .addDeviceFilter(if (classic) BluetoothDeviceFilter.Builder().setAddress(what.address).build()
                else BluetoothLeDeviceFilter.Builder().setScanFilter(ScanFilter.Builder().setDeviceAddress(what.address).build()).build())
            .setSingleDevice(true)
            .build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("API < 33")
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onDeviceFound(intentSender: IntentSender) {
                if (Build.VERSION.SDK_INT < 33) launch(intentSender)
            }

            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                if (Build.VERSION.SDK_INT >= 33) onAssociation(associationInfo)
            }

            override fun onFailure(error: CharSequence?) {
                EventLog.log("Dongle pairing failed: $error (is the dongle plugged in and the car on?)")
            }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(request, activity.mainExecutor, cb)
        else @Suppress("DEPRECATION") cdm.associate(request, cb, null)
    }

    private fun launch(sender: IntentSender) =
        launcher.launch(IntentSenderRequest.Builder(sender).build())

    @RequiresApi(33)
    private fun onAssociation(info: AssociationInfo) {
        val mac = info.deviceMacAddress?.toString()?.uppercase() ?: return
        saved(mac, info.displayName?.toString(), info.id)
    }

    @SuppressLint("MissingPermission")
    private fun safeName(d: BluetoothDevice): String? = runCatching { d.name }.getOrNull()

    private fun saved(mac: String, name: String?, associationId: Int?) {
        if (handled == mac) return
        handled = mac
        Settings.get(activity).update {
            putString("dongleMac", mac)
            // a known product by its product name; anything else by what it calls itself
            putString("dongleName", picked?.takeIf { it.address.equals(mac, true) }?.label ?: name ?: "OBD dongle")
            putString("dongleKind", if (picked?.kind == Nearby.Kind.CLASSIC) "classic" else "ble")
            remove("odoSource"); remove("bmwVariableDlc") // it may be in another car than the one before
        }
        EventLog.log("Dongle paired: ${name ?: "?"} ($mac)")
        // Connect once now (you're in the car with the ignition on while pairing).
        TripService.start(activity, "dongle paired")
        whenSaved()
    }

    companion object {
        /**
         * Turn off companion presence observation (0.1.0/0.1.1 used it to wake on the dongle
         * advertising). That background BLE scanning is wasted battery now that only the car's
         * Bluetooth starts a session.
         */
        fun stopObservingPresence(context: Context, mac: String) {
            val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 36) {
                    cdm.myAssociations.filter { it.deviceMacAddress?.toString().equals(mac, true) }.forEach {
                        cdm.stopObservingDevicePresence(
                            ObservingDevicePresenceRequest.Builder().setAssociationId(it.id).build())
                    }
                } else {
                    @Suppress("DEPRECATION")
                    cdm.stopObservingDevicePresence(mac)
                }
            }
        }

        fun unpair(context: Context) {
            val settings = Settings.get(context)
            val mac = settings.current.dongleMac ?: return
            val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    cdm.myAssociations.filter { it.deviceMacAddress?.toString().equals(mac, true) }.forEach {
                        if (Build.VERSION.SDK_INT >= 36) {
                            cdm.stopObservingDevicePresence(
                                ObservingDevicePresenceRequest.Builder().setAssociationId(it.id).build())
                        } else {
                            @Suppress("DEPRECATION") cdm.stopObservingDevicePresence(mac)
                        }
                        cdm.disassociate(it.id)
                    }
                } else {
                    @Suppress("DEPRECATION") cdm.stopObservingDevicePresence(mac)
                    @Suppress("DEPRECATION") cdm.disassociate(mac)
                }
            }
            settings.update { remove("dongleMac"); remove("dongleName"); remove("dongleKind"); remove("odoSource"); remove("bmwVariableDlc") }
            TripService.send(context, TripService.ACTION_STOP)
            EventLog.log("Dongle unpaired")
        }

        fun isAssociated(context: Context, mac: String?): Boolean {
            if (mac == null) return false
            val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            return runCatching {
                if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.any { it.deviceMacAddress?.toString().equals(mac, true) }
                else @Suppress("DEPRECATION") cdm.associations.any { it.equals(mac, true) }
            }.getOrDefault(false)
        }
    }
}
