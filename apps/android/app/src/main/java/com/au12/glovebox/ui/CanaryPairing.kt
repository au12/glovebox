package com.au12.glovebox.ui

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.ParcelUuid
import android.os.Parcelable
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import com.au12.glovebox.canary.BleConnection
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.service.PresenceService

/**
 * Finds the car's CANary device (a WiCAN Pro with CANary 0.3.0 or later) by its Bluetooth service
 * and makes it this app's companion device, the same way as the odometer dongle: that lets the
 * car's Bluetooth start the link in the background. Then the link signs in with the pairing code
 * Glovebox has for the car, or one typed in.
 */
class CanaryPairing(private val activity: ComponentActivity) {

    private val cdm = activity.getSystemService(CompanionDeviceManager::class.java)
    private var handled: String? = null
    private var code: String? = null
    /** The one that was asked for, by Glovebox's name for it. */
    private var wanted: String? = null

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = res.data ?: return@registerForActivityResult
        if (Build.VERSION.SDK_INT >= 33) {
            IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)?.let {
                it.deviceMacAddress?.toString()?.uppercase()?.let { mac -> saved(mac, it.displayName?.toString()) }
                return@registerForActivityResult
            }
        }
        @Suppress("DEPRECATION")
        val p = IntentCompat.getParcelableExtra(data, CompanionDeviceManager.EXTRA_DEVICE, Parcelable::class.java)
        val device: BluetoothDevice? = when (p) { is ScanResult -> p.device; is BluetoothDevice -> p; else -> null }
        device?.let { saved(it.address, (p as? ScanResult)?.scanRecord?.deviceName) }
    }

    /**
     * Looks for CANary nearby, for the one at [address], or for the one Glovebox knows as [device] (it calls itself by
     * the last four characters of that); [typedCode] is used when Glovebox has no code for the car.
     */
    fun start(typedCode: String?, address: String? = null, device: String? = null) {
        handled = null
        code = typedCode
        wanted = device
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().apply { if (address != null) setDeviceAddress(address) else setServiceUuid(ParcelUuid(BleConnection.SERVICE)) }.build())
            .apply { if (address == null && device != null && device.length > 4) setNamePattern(java.util.regex.Pattern.compile(java.util.regex.Pattern.quote("CANary-" + device.takeLast(4)), java.util.regex.Pattern.CASE_INSENSITIVE)) }
            .build()
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("API < 33")
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onDeviceFound(intentSender: IntentSender) { if (Build.VERSION.SDK_INT < 33) launch(intentSender) }
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                if (Build.VERSION.SDK_INT >= 33) associationInfo.deviceMacAddress?.toString()?.uppercase()?.let { saved(it, associationInfo.displayName?.toString()) }
            }
            override fun onFailure(error: CharSequence?) {
                EventLog.log("CANary not found: $error (is the car's ignition on, and CANary on firmware 0.3.0 or later?)")
            }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(request, activity.mainExecutor, cb)
        else @Suppress("DEPRECATION") cdm.associate(request, cb, null)
    }

    private fun launch(sender: IntentSender) = launcher.launch(IntentSenderRequest.Builder(sender).build())

    private fun saved(mac: String, name: String?) {
        if (handled == mac) return
        handled = mac
        Settings.get(activity).sawCanary(mac.uppercase(), name ?: "CANary", wanted.orEmpty())
        PresenceService.watch(activity, mac.uppercase(), true)
        EventLog.log("CANary found: ${name ?: "?"}")
        CanaryLinkService.send(activity, CanaryLinkService.ACTION_START) { code?.let { putExtra(CanaryLinkService.EXTRA_CODE, it) } }
    }

    companion object {
        /** Tries again with a code typed in (the device asked for one). */
        fun retry(context: Context, code: String?) =
            CanaryLinkService.send(context, CanaryLinkService.ACTION_START) { code?.let { putExtra(CanaryLinkService.EXTRA_CODE, it) } }

        fun forget(context: Context) {
            val settings = Settings.get(context)
            val mac = settings.current.canaryMac ?: return
            CanaryLinkService.send(context, CanaryLinkService.ACTION_STOP)
            PresenceService.watch(context, mac, false)
            val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.filter { it.deviceMacAddress?.toString().equals(mac, true) }.forEach { cdm.disassociate(it.id) }
                else @Suppress("DEPRECATION") cdm.disassociate(mac)
            }
            // what it still carries from it is delivered all the same
            settings.dropCanary(mac)
            EventLog.log("CANary forgotten on this phone")
        }
    }
}
