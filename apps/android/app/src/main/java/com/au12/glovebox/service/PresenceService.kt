package com.au12.glovebox.service

import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.os.Build
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings
import com.au12.glovebox.debug.Trace

/**
 * Android tells the app here when a paired CANary shows up nearby (it advertises while the car is on, and for a
 * while after) and when it is gone. That is how the phone connects in the car by itself, with the app closed and
 * whatever the car's own Bluetooth is called. The looking is done by the phone's radio, not by this app.
 *
 * The OBD dongle isn't watched for this way: it advertises at home too, and only the car's Bluetooth starts it.
 */
class PresenceService : CompanionDeviceService() {

    private fun changed(address: String?, here: Boolean) {
        val mac = address?.uppercase() ?: return
        val settings = Settings.get(this).current
        if (settings.canaries.any { it.mac.equals(mac, true) }) {
            Trace.log("app") { "Android says CANary is ${if (here) "nearby" else "gone"}" }
            CanaryLinkService.send(this, CanaryLinkService.ACTION_NEAR) {
                putExtra(CanaryLinkService.EXTRA_MAC, mac)
                putExtra(CanaryLinkService.EXTRA_ON, here)
            }
            return
        }
        if (here) { if (CarBtState.anyConnected()) TripService.start(this, "dongle nearby") } // left over from an older version
        else TripService.send(this, TripService.ACTION_DONGLE_GONE)
    }

    @Deprecated("Android 12")
    override fun onDeviceAppeared(address: String) = changed(address, true)

    @Deprecated("Android 12")
    override fun onDeviceDisappeared(address: String) = changed(address, false)

    @Deprecated("Android 13 to 15")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) = changed(mac(associationInfo), true)

    @Deprecated("Android 13 to 15")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) = changed(mac(associationInfo), false)

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (Build.VERSION.SDK_INT < 36) return
        val cdm = getSystemService(CompanionDeviceManager::class.java)
        val address = cdm.myAssociations.firstOrNull { it.id == event.associationId }?.let(::mac)
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED -> changed(address, true)
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED, DevicePresenceEvent.EVENT_BT_DISCONNECTED -> changed(address, false)
            else -> Unit
        }
    }

    private fun mac(a: AssociationInfo): String? = if (Build.VERSION.SDK_INT >= 33) a.deviceMacAddress?.toString() else null

    companion object {
        /** Asks Android to say when each paired CANary is nearby. Asking again changes nothing, so this runs at every start. */
        fun watch(context: Context) = Settings.get(context).current.canaries.forEach { watch(context, it.mac, true) }

        fun watch(context: Context, mac: String, on: Boolean) {
            val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
            try {
                if (Build.VERSION.SDK_INT >= 36) {
                    val id = cdm.myAssociations.firstOrNull { it.deviceMacAddress?.toString().equals(mac, true) }?.id ?: return
                    val request = ObservingDevicePresenceRequest.Builder().setAssociationId(id).build()
                    if (on) cdm.startObservingDevicePresence(request) else cdm.stopObservingDevicePresence(request)
                } else @Suppress("DEPRECATION") {
                    if (on) cdm.startObservingDevicePresence(mac) else cdm.stopObservingDevicePresence(mac)
                }
                Trace.log("app") { "watching for CANary: $on" }
            } catch (e: Exception) {
                EventLog.log("CANary: Android won't say when it's nearby (${e.message}). It still connects with the car's Bluetooth and when the app opens.")
            }
        }
    }
}
