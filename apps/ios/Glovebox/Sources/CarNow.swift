import Foundation

/// The car this phone is in, or was in last. A phone goes along in whichever car its person drives or rides in, so this
/// follows the device in the car: the CANary it is connected to, else the dongle it reads through, else the one it was
/// with last. `id` is 0 for a car that isn't in the garage (yet); `here`: right now.
///
/// Plain Swift. The same as the Android app's `CarNow.kt`; change both together.
struct CarNow: Equatable {
    var id: Int
    var name: String
    var here: Bool

    /// `shown`: the CANary the screens show, by its own id; nil when none is paired. `dongleCar`: the car the dongle belongs to.
    static func of(garage: GarageData, carried: [Carried], link: LinkState, shown: String?, dongleCar: Int, hasDongle: Bool, dongleDriving: Bool) -> CarNow {
        let dongle = CarNow(id: dongleCar, name: garage.vehicle(dongleCar)?.name ?? "", here: dongleDriving)
        let connected = link.deviceId ?? link.elsewhere?.deviceId
        if shown == nil || (connected == nil && hasDongle && dongleDriving) { return dongle }
        guard let c = carried.first(where: { $0.device == connected ?? shown }) else { return CarNow(id: dongle.id, name: dongle.name, here: false) }
        if c.vehicleId > 0 { return CarNow(id: c.vehicleId, name: garage.vehicle(c.vehicleId)?.name ?? c.vehicleName, here: connected != nil) }
        if c.newCar != 0 { return CarNow(id: 0, name: c.newCarName.isEmpty ? "A new car" : c.newCarName, here: connected != nil) }
        return CarNow(id: 0, name: "", here: connected != nil)
    }
}
