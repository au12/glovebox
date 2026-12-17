package com.au12.glovebox.service

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Settings

/**
 * Wireless Android Auto always starts with a Bluetooth link to the car, so the phone connecting
 * to the selected car device is the most dependable "I'm in the car" trigger. Starting the
 * foreground service from here is allowed because the app has a companion-device association.
 */
class CarBtReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        val settings = Settings.get(context).current
        if (!CarBtState.isCar(device, settings.carBtMacs)) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                CarBtState.set(device.address, true)
                EventLog.log("Car Bluetooth connected (${device.address})")
                // The car's CANary device, if this phone has one paired: connect while in the car.
                if (settings.canaryMac != null) {
                    CanaryLinkService.send(context, CanaryLinkService.ACTION_CAR_BT) { putExtra(CanaryLinkService.EXTRA_ON, true) }
                }
                if (settings.dongleMac == null) return
                // This is the only automatic way the dongle connection starts: in the car.
                TripService.send(context, TripService.ACTION_CAR_BT) {
                    putExtra(TripService.EXTRA_CONNECTED, true)
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                CarBtState.set(device.address, false)
                EventLog.log("Car Bluetooth disconnected (${device.address})")
                if (settings.canaryMac != null && CanaryLinkService.state.value != com.au12.glovebox.canary.LinkState.Off) {
                    CanaryLinkService.send(context, CanaryLinkService.ACTION_CAR_BT) { putExtra(CanaryLinkService.EXTRA_ON, false) }
                }
                // Only poke a running service; don't spin one up just to say goodbye.
                if (com.au12.glovebox.data.LiveStatus.current.serviceRunning) {
                    TripService.send(context, TripService.ACTION_CAR_BT) {
                        putExtra(TripService.EXTRA_CONNECTED, false)
                    }
                }
            }
        }
    }
}
