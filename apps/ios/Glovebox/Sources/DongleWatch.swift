import Foundation

/// What the engine knows about the car right now. The same as the Android app's `EngineNow`.
struct EngineNow: Equatable {
    var state = 0
    var driving = false
    var rpm: Double?
    var odometerKm = 0.0
    var odometerAt = 0
    var readsOdometer = false
    var voltage: Double?
    var distanceKm = 0.0
    var msPerRequest: Double?
    /// The car answered and is awake: the ignition is on or the engine runs.
    var awake: Bool { state == 3 || state == 4 }
    var off: Bool { state == 5 }
}

/// When to read the car through an OBD dongle, and when to leave it alone.
///
/// A dongle has power day and night and is always there to connect to, so being connected says nothing about being in
/// the car. What does: the phone's automation (Shortcuts) or CarPlay, someone looking at CANary's pages, or a battery
/// that is being charged. The last costs no word on the car's bus, so the phone can look at it whenever it is near;
/// a parked car is never woken.
///
/// Plain Swift, tested without Bluetooth. The Android app doesn't need it: Android tells it when the car's own
/// Bluetooth or Android Auto connects.
struct DongleWatch {
    /// What to do in the next moment.
    enum Move: Equatable {
        /// Let the engine read the car.
        case read
        /// Only look at the battery again, in so many seconds.
        case listen(Double)
        /// Let go of the dongle, and look again after so many seconds.
        case leave(Double)
    }

    struct Seen {
        var now: Double
        /// The phone knows it is in the car.
        var inCar = false
        /// Somebody has CANary's pages open.
        var looking = false
        var voltage: Double?
        var engine = EngineNow()
        /// Finished drives are being sent to Glovebox: the connection keeps the app running while that lasts.
        var sending = false
    }

    /// A charging battery. The same as the Android app's default.
    static let charging = 13.2
    private static let pauses = [60.0, 120, 300, 600]

    /// It looks for the car by itself; otherwise only when told.
    var byItself = true

    private(set) var reading = false
    private var connectedAt = 0.0
    private var arrivedAt = 0.0
    private var lastEnd = -1e9
    private var checks = 0
    private var awakeAt = 0.0
    private var askedAt = 0.0
    private var armed = true
    private var leftSending = 0.0
    /// The engine should look for the car afresh; the caller passes it on.
    var wake = false

    mutating func connected(_ now: Double) {
        connectedAt = now
        // it wasn't there for a while: the phone has just come to the car
        if now - lastEnd > (Self.pauses[min(checks, Self.pauses.count) - (checks > 0 ? 1 : 0)]) + 600 { arrivedAt = now; checks = 0 }
        reading = false
        armed = true
        awakeAt = 0
        leftSending = 0
    }

    mutating func ended(_ now: Double) { lastEnd = now }

    mutating func next(_ s: Seen) -> Move {
        if s.engine.awake || s.engine.driving { awakeAt = s.now }
        if reading {
            if s.engine.awake || s.engine.driving { checks = 0; return .read }
            // it answered and has stopped, or never did
            let patience = awakeAt > 0 ? 30.0 : s.inCar || s.looking ? 600 : 20
            if s.now - max(awakeAt, askedAt) < patience {
                if s.engine.off && s.now - lastWake > 20 && (s.inCar || s.looking) { lastWake = s.now; wake = true }
                return .read
            }
            reading = false
            armed = false
            arrivedAt = 0
        }
        if s.looking || (s.inCar && armed) { return begin(s.now) }
        if let v = s.voltage {
            if v >= Self.charging && armed && byItself { return begin(s.now) }
            if v < Self.charging - 0.3 { armed = true }
        }
        if s.sending {
            if leftSending == 0 { leftSending = s.now }
            if s.now - leftSending < 180 { return .listen(2) }
        }
        // just come to the car: stay for the engine to start. Otherwise a look is enough
        if arrivedAt > 0 && s.now - arrivedAt < 180 && byItself { return .listen(5) }
        if s.now - connectedAt < 4 { return .listen(2) }
        let pause = Self.pauses[min(checks, Self.pauses.count - 1)]
        checks += 1
        return .leave(pause)
    }
    private var lastWake = -1e9

    private mutating func begin(_ now: Double) -> Move {
        reading = true
        awakeAt = 0
        askedAt = now
        lastWake = now
        wake = true
        return .read
    }
}
