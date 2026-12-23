package com.au12.glovebox.canary

import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.Status
import com.au12.glovebox.data.TripPhase

/**
 * The car this phone is in, or was in last. A phone goes along in whichever car its person drives or rides in, so this
 * follows the device in the car: the CANary it is connected to, else the dongle it reads through, else the one it was
 * with last. [id] is 0 for a car that isn't in the garage (yet); [here]: right now.
 *
 * Plain Kotlin. The same in the iPhone app (`CarNow.swift`); change both together.
 */
data class CarNow(val id: Int, val name: String, val here: Boolean) {
    companion object {
        fun of(s: SettingsSnapshot, data: GarageData, carried: List<Carried>, link: LinkState, live: Status): CarNow {
            val driving = live.phase == TripPhase.ACTIVE
            val dongle = CarNow(s.vehicleId, data.vehicle(s.vehicleId)?.name ?: s.vehicleName, driving)
            val connected = (link as? LinkState.Ready)?.deviceId ?: (link as? LinkState.Elsewhere)?.deviceId
            if (s.canaryMac == null || connected == null && s.dongleMac != null && driving) return dongle
            val device = connected ?: s.canaries.firstOrNull { it.mac == s.canaryMac }?.device.orEmpty()
            val c = carried.firstOrNull { it.device == device } ?: return dongle.copy(here = false)
            return when {
                c.vehicleId > 0 -> CarNow(c.vehicleId, data.vehicle(c.vehicleId)?.name ?: c.vehicleName, connected != null)
                c.newCar != 0 -> CarNow(0, c.newCarName.ifBlank { "A new car" }, connected != null)
                else -> CarNow(0, "", connected != null)
            }
        }
    }
}
