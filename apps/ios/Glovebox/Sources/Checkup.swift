import Foundation

/// What someone can tap to put a check right.
enum Fix: String { case none, permission, bluetooth, pair, code, connect, setUp, enable, signIn, chooseCar, addCar, take, background, update, retry, automate }

enum Verdict: String { case good = "GOOD", busy = "BUSY", warn = "WARN", bad = "BAD", unknown = "UNKNOWN" }

/// One step of a drive's way from the car to Glovebox: whether it works, in plain words, and what to do when it doesn't.
struct Check: Equatable {
    let title: String
    let verdict: Verdict
    let text: String
    var fix = Fix.none
}

/// How an OBD dongle stands, for a car that has one instead of a CANary device.
struct DongleFacts: Equatable {
    var name: String
    /// off, connecting, connected or error
    var state = "off"
    var said = ""
    var driving = false
    /// Seconds since it last read the car.
    var seenAgo: Int?
    /// What one request takes, once measured.
    var ms: Int?
    /// CANary's checks run through it on this phone.
    var checks = false
    /// Drives on the phone that aren't in Glovebox yet, and what stopped the last one.
    var waiting = 0
    var sendError = ""
    var odometerError = ""
    /// The phone starts by itself in the car: nil when that isn't up to an automation (Android).
    var automated: Bool?
}

/// Everything the checks look at. Gathered by the app; nil is "not known".
struct Facts: Equatable {
    var permission = true
    var bluetooth = true
    var paired = true
    var link = LinkState.off
    /// Why the last connection ended.
    var ended = ""
    /// How often CANary has restarted in a row, just now (0: it stays up).
    var restarts = 0
    /// Seconds since the phone last talked to CANary.
    var seenAgo: Int?
    var firmware = ""
    var car = ""
    var awake = ""
    /// CANary's clock against the phone's, in seconds.
    var clockOff: Int?
    var storage: Bool?
    var storageFreePct: Int?
    /// CANary's own last failed upload, when it sends by itself.
    var canaryError = ""
    var onCanary = 0
    var packing = 0
    var copying: Collecting?
    var onPhone = 0
    var phoneFreeMb = 1000
    var delivery = Delivery()
    var lastDeliveredAgo: Int?
    var online = true
    var signedIn = true
    /// Nil: not asked, or no answer.
    var serverMs: Int?
    var serverError = ""
    var serverVersion = ""
    var canaryOn: Bool?
    var canEnable = false
    var carName = ""
    /// The server works out the car from the VIN (0.14), and what it said last: "vin", "new", "unsure", "not_mine", "not_yours"…
    var byVin = false
    var carHow = ""
    /// It is in a car that isn't in the garage yet: what Glovebox makes of its VIN. Nil: it isn't.
    var newCar: String?
    /// CANary was unplugged and hasn't read a VIN since.
    var unsure = false
    /// Its last check-in reached the server.
    var heard = true
    /// Who has CANary for this drive when it is another phone: "Sarah", or "Another phone (iPhone)".
    var elsewhere = ""
    var inGlovebox: Int?
    var heardAgo: Int?
    /// Background App Refresh, with which iOS lets the app finish deliveries later.
    var backgroundRefresh = true
    /// The car's OBD dongle; looked at when no CANary device is paired.
    var dongle: DongleFacts?
}

/// "Why isn't it working?", answered step by step along the way a drive takes: the phone, CANary, the copy on the
/// phone, the server. The screen shows it with a button beside what can be fixed; a debug report starts with it.
///
/// Plain Swift. The same as the Android app's `Checkup.kt`; change both together.
enum Checkup {
    /// The firmware that restarts whenever its settings are asked for (fixed in 0.8.1).
    static let restarts = "0.8.0"

    private static func ago(_ s: Int) -> String {
        s < 90 ? "just now" : s < 5400 ? "\((s + 30) / 60) min ago" : s < 129_600 ? "\((s + 1800) / 3600) h ago" : "\((s + 43_200) / 86_400) days ago"
    }
    private static func n(_ count: Int, _ one: String) -> String { "\(count) \(one)\(count == 1 ? "" : "s")" }
    private static func percent(_ part: Int, _ whole: Int) -> Int { 100 * part / max(whole, 1) }
    static func older(_ version: String, than: String) -> Bool {
        let a = version.split(separator: ".").map { Int($0.prefix(while: \.isNumber)) ?? 0 }, b = than.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(a.count, b.count) {
            let d = (i < a.count ? a[i] : 0) - (i < b.count ? b[i] : 0)
            if d != 0 { return d < 0 }
        }
        return false
    }

    static func run(_ f: Facts) -> [Check] {
        if !f.paired, let d = f.dongle { return throughDongle(f, d) }
        return [phone(f), canary(f), firmware(f), clock(f), storage(f), copying(f), car(f), server(f), delivered(f), background(f)].compactMap { $0 }
    }

    /// The first thing in the way, or nil when nothing is.
    static func problem(_ f: Facts) -> Check? {
        let all = run(f)
        return all.first { $0.verdict == .bad } ?? all.first { $0.verdict == .warn }
    }

    /// The one line on top when nothing is in the way.
    static func allWell(_ f: Facts) -> String {
        let open = run(f).filter { $0.verdict == .busy || $0.verdict == .unknown }
        if !f.paired && f.dongle != nil { return open.contains { $0.verdict == .busy } ? "All is well. Something is on its way right now." : "All is well, from the dongle to Glovebox." }
        if f.paired && f.link.elsewhere != nil { return "All is well. \(f.elsewhere) has CANary for this drive." }
        if f.paired && !f.link.isReady && f.ended != "asleep" && f.onCanary > 0 { return "Nothing wrong on this phone or the server. \(n(f.onCanary, "drive")) still to copy once CANary is back." }
        if open.contains(where: { $0.title == "CANary" }) { return "Nothing wrong on this phone or the server. It's looking for CANary." }
        return open.contains { $0.verdict == .busy } ? "All is well. Something is on its way right now." : "All is well, from the car to Glovebox."
    }

    /// Three times in a row is no accident. After five CANary waits a while with only its own Wi-Fi on.
    private static let many = 3

    private static func phone(_ f: Facts) -> Check {
        if !f.permission { return Check(title: "This phone", verdict: .bad, text: "Glovebox isn't allowed to use Bluetooth. Allow it in the phone's Settings.", fix: .permission) }
        if !f.bluetooth { return Check(title: "This phone", verdict: .bad, text: "Bluetooth is off.", fix: .bluetooth) }
        return Check(title: "This phone", verdict: .good, text: "Bluetooth is on and Glovebox may use it.")
    }

    private static func canary(_ f: Facts) -> Check {
        let t = "CANary"
        let seen = f.seenAgo.map { " Last connected \(ago($0))." } ?? ""
        if !f.paired { return Check(title: "The car's device", verdict: .bad, text: "Nothing in the car yet. Add a CANary device or an OBD dongle.", fix: .pair) }
        switch f.link {
        case .ready where f.restarts >= many:
            return Check(title: t, verdict: .warn, text: "Connected, but it has just restarted \(f.restarts) times in a row. What was copied is kept and it goes on from there. Is its firmware the newest?", fix: .update)
        case .ready:
            let how: String
            switch f.car {
            case "running": how = ", the engine is running."
            case "ignition_on": how = ", the ignition is on."
            case "": how = "."
            default: how = ". The car is off" + (f.awake.isEmpty ? " and CANary is about to sleep." : ".")
            }
            return Check(title: t, verdict: .good, text: "Connected" + how)
        case .elsewhere: return Check(title: t, verdict: .good, text: "\(f.elsewhere) has it for this drive and brings its drives to Glovebox. CANary talks to one phone at a time.", fix: .take)
        case let .refused(reason, _): return Check(title: t, verdict: .bad, text: reason + ".", fix: .code)
        case let .failed(why, true): return Check(title: t, verdict: .bad, text: why, fix: why == "Bluetooth is off" ? .bluetooth : .connect)
        default: break
        }
        if f.restarts >= many {
            return Check(title: t, verdict: .bad, text: "It restarted \(f.restarts) times in a row, which cut the connection each time. After five it keeps only its own Wi-Fi on for up to 15 minutes, and no phone can connect. To go on now, unplug it for ten seconds and plug it back in. Then update its firmware.", fix: .connect)
        }
        if f.ended == "asleep" { return Check(title: t, verdict: .good, text: "Asleep, as it should be with the car off. It connects by itself on the next drive." + seen) }
        if f.link == .pairing || f.link == .connecting && (f.seenAgo ?? 0) < 15 * 60 {
            return Check(title: t, verdict: .busy, text: "Looking for it. It's awake while the car is on and a few minutes after." + seen)
        }
        guard let seenAgo = f.seenAgo else { return Check(title: t, verdict: .warn, text: "The phone hasn't connected to it yet. Switch the ignition on and stay near the car.", fix: .connect) }
        if seenAgo > 14 * 86_400 { return Check(title: t, verdict: .warn, text: "Not seen for a while.\(seen) Is it still plugged in?", fix: .connect) }
        return Check(title: t, verdict: .unknown, text: "Not in range, or asleep with the car off. It connects by itself on the next drive." + seen, fix: .connect)
    }

    private static func firmware(_ f: Facts) -> Check? {
        if f.firmware.isEmpty { return nil }
        if older(f.firmware, than: "0.8.0") {
            return Check(title: "CANary's firmware", verdict: .warn, text: "\(f.firmware) sends its drives through the phone, which only works while both are connected and online. From 0.8.0 the phone collects them and delivers them whenever it can. Update it from its page: Settings, Update CANary.", fix: .update)
        }
        if f.firmware == restarts {
            return Check(title: "CANary's firmware", verdict: .warn, text: "\(restarts) can run out of memory while a phone is connected and restart again and again. The next one doesn't. Update it from its page: Settings, Update CANary.", fix: .update)
        }
        return Check(title: "CANary's firmware", verdict: .good, text: f.firmware)
    }

    private static func clock(_ f: Facts) -> Check? {
        guard let off = f.clockOff else { return nil }
        if abs(off) > 120 { return Check(title: "CANary's clock", verdict: .warn, text: "It is \(abs(off) / 60) minutes off. The phone sets it whenever they connect.", fix: .retry) }
        return Check(title: "CANary's clock", verdict: .good, text: "Right.")
    }

    private static func storage(_ f: Facts) -> Check? {
        guard let there = f.storage else { return nil }
        if !there { return Check(title: "CANary's storage", verdict: .bad, text: "It has no SD card it can use, so drives are checked but not recorded.") }
        if let pct = f.storageFreePct, pct < 5 { return Check(title: "CANary's storage", verdict: .warn, text: "Nearly full (\(pct)% free). It makes room as drives reach Glovebox.") }
        return Check(title: "CANary's storage", verdict: .good, text: "Recording" + (f.storageFreePct.map { ", \($0)% free." } ?? "."))
    }

    private static func copying(_ f: Facts) -> Check? {
        let t = "Drives, from CANary to the phone"
        if !f.paired { return nil }
        let old = f.link.isReady && !f.link.collects
        if let c = f.copying, !c.shares { return Check(title: t, verdict: .warn, text: "CANary keeps its drives to itself: \"Upload recorded drives\" is off on its Glovebox page.", fix: .update) }
        if old && !f.canaryError.isEmpty { return Check(title: t, verdict: .warn, text: f.canaryError, fix: .setUp) }
        if f.link.elsewhere != nil { return Check(title: t, verdict: .good, text: "\(f.elsewhere) collects them this time.") }
        if f.phoneFreeMb < 200 { return Check(title: t, verdict: .bad, text: "This phone is nearly full (\(f.phoneFreeMb) MB free), so nothing is copied. Make some room.") }
        if let c = f.copying, !c.drive.isEmpty, c.have < c.size, !c.recording {
            return Check(title: t, verdict: .busy, text: "Copying one now, \(percent(c.have, c.size))%" + (f.onCanary > 1 ? ", \(f.onCanary - 1) more to go." : "."))
        }
        if let c = f.copying, c.driving { return Check(title: t, verdict: .good, text: "This drive is copied as you go." + (f.onCanary > 0 ? " \(n(f.onCanary, "earlier drive")) still to copy." : "")) }
        if f.link.isReady && f.packing > 0 { return Check(title: t, verdict: .busy, text: "CANary is getting \(n(f.packing, "drive")) ready to copy.") }
        if f.onCanary > 0 && old { return Check(title: t, verdict: .busy, text: "\(n(f.onCanary, "drive")) on CANary. This firmware sends them itself, one at a time; keep the phone near.") }
        if f.onCanary > 0 {
            return Check(title: t, verdict: f.link.isReady ? .busy : .unknown, text: "\(n(f.onCanary, "drive")) still on CANary. " + (f.link.isReady ? "Copying them now." : "Copied the next time they connect."))
        }
        return f.seenAgo == nil ? nil : Check(title: t, verdict: .good, text: "The phone has every drive.")
    }

    private static func car(_ f: Facts) -> Check? {
        let t = "The car"
        if f.seenAgo == nil { return nil }
        if let new = f.newCar { return Check(title: t, verdict: .warn, text: "It's in a car that isn't in your garage\(new.isEmpty ? "" : ": \(new)"). Its drives are kept until you add it.", fix: .addCar) }
        if f.carHow == "not_yours" { return Check(title: t, verdict: .warn, text: "It's in a car of someone else on this server, so its drives don't go to your garage. To see them, ask for access to that car.") }
        if f.carHow == "not_mine" { return Check(title: t, verdict: .warn, text: "It's in a car that was marked as not yours, so nothing of it is kept. That can be undone on the web, under Admin, CANary.") }
        if f.carName.isEmpty && f.byVin && !f.heard { return Check(title: t, verdict: .busy, text: "Glovebox works out which car it is from the VIN, as soon as it has heard from CANary.") }
        if f.carName.isEmpty {
            return Check(title: t, verdict: .bad, text: f.byVin ? "Which car is this CANary in? The car doesn't say its VIN." : "Which car is this CANary in? Glovebox can't tell from its VIN.", fix: .chooseCar)
        }
        if f.unsure || f.carHow == "unsure" { return Check(title: t, verdict: .warn, text: "CANary was unplugged, and this car hasn't said its VIN. Is it still in the \(f.carName)?", fix: .chooseCar) }
        return Check(title: t, verdict: .good, text: f.carName)
    }

    private static func server(_ f: Facts) -> Check {
        let t = "Glovebox"
        if !f.signedIn || f.delivery.blocked == .signedOut { return Check(title: t, verdict: .bad, text: "This phone is signed out of Glovebox. Sign in again.", fix: .signIn) }
        if !f.online { return Check(title: t, verdict: .warn, text: "This phone is offline. Drives wait on it and go as soon as it's back.") }
        if f.serverMs == nil && !f.serverError.isEmpty { return Check(title: t, verdict: .bad, text: "The server doesn't answer: \(f.serverError). Drives wait on the phone meanwhile.", fix: .retry) }
        if f.canaryOn == false {
            return Check(title: t, verdict: .bad, text: f.canEnable ? "CANary is switched off on your server. You can switch it on from here." : "CANary is switched off on this server. Ask whoever runs it to switch it on (Admin, CANary).", fix: f.canEnable ? .enable : .none)
        }
        if f.delivery.blocked == .notAllowed { return Check(title: t, verdict: .bad, text: "Your account can see \(f.carName.isEmpty ? "this car" : f.carName) but not add to it. Ask for the Editor role.") }
        guard let ms = f.serverMs else { return Check(title: t, verdict: .unknown, text: "Not checked yet.") }
        return Check(title: t, verdict: .good, text: "Answers in \(ms) ms" + (f.serverVersion.isEmpty ? "." : ", version \(f.serverVersion)."))
    }

    private static func delivered(_ f: Facts) -> Check? {
        let t = "Drives, from the phone to Glovebox"
        let d = f.delivery
        if d.busy { return Check(title: t, verdict: .busy, text: "Sending one now" + (d.size > 0 ? ", \(percent(d.sent, d.size))%." : ".")) }
        if f.onPhone > 0 && d.blocked == .nothing { return Check(title: t, verdict: .busy, text: "\(n(f.onPhone, "drive")) on the phone, about to go.", fix: .retry) }
        if f.onPhone > 0 {
            let why: String
            switch d.blocked {
            case .offline: why = " for the server" + (d.detail.isEmpty ? "." : " (\(d.detail)).")
            case .noCar: why = " to know which car."
            default: why = "."
            }
            return Check(title: t, verdict: .warn, text: "\(n(f.onPhone, "drive")) on the phone, waiting" + why, fix: d.blocked == .noCar ? .chooseCar : .retry)
        }
        let there = f.inGlovebox.map { "\(n($0, "drive")) in Glovebox" }
        if there == nil && f.heardAgo == nil { return nil }
        let s = [there, (f.lastDeliveredAgo ?? f.heardAgo).map { "last heard from CANary \(ago($0))" }].compactMap { $0 }.joined(separator: ", ")
        return Check(title: t, verdict: .good, text: s.prefix(1).uppercased() + s.dropFirst() + ".")
    }

    private static func background(_ f: Facts) -> Check? {
        if !f.paired { return nil }
        if !f.backgroundRefresh {
            return Check(title: "In the background", verdict: .warn, text: "Background App Refresh is off for Glovebox. It still connects in the car, but drives copied without internet then wait until you open the app.", fix: .background)
        }
        return Check(title: "In the background", verdict: .good, text: "Connects by itself in the car, with the app closed. After swiping it away in the app switcher, open it once.")
    }

    // MARK: a car with an OBD dongle

    private static func throughDongle(_ f: Facts, _ d: DongleFacts) -> [Check] {
        [phone(f), dongle(d), pace(d), dongleCar(f), checks(f, d), server(f), sent(d), startsItself(f, d)].compactMap { $0 }
    }

    private static func dongle(_ d: DongleFacts) -> Check {
        let seen = d.seenAgo.map { " Last read the car \(ago($0))." } ?? ""
        switch d.state {
        case "error": return Check(title: d.name, verdict: .bad, text: d.said.isEmpty ? "It connects but doesn't answer as an OBD dongle." : d.said, fix: .connect)
        case "connected": return Check(title: d.name, verdict: .good, text: d.driving ? "Connected and reading the car." : "Connected. The car doesn't answer, as it should with the ignition off.")
        case "connecting": return Check(title: d.name, verdict: .busy, text: "Looking for it." + seen)
        default: break
        }
        guard let ago = d.seenAgo else { return Check(title: d.name, verdict: .warn, text: "It hasn't read the car yet. Sit in the car, switch the ignition on and connect.", fix: .connect) }
        if ago > 14 * 86_400 { return Check(title: d.name, verdict: .warn, text: "Not used for a while.\(seen) Is it still plugged in?", fix: .connect) }
        return Check(title: d.name, verdict: .good, text: "Not connected, as it should be when you aren't driving." + seen)
    }

    private static func pace(_ d: DongleFacts) -> Check? {
        guard let ms = d.ms else { return nil }
        if ms < 90 { return Check(title: "Its speed", verdict: .good, text: "\(ms) ms for one request, quick for a dongle.") }
        if ms < 220 { return Check(title: "Its speed", verdict: .good, text: "\(ms) ms for one request, usual for a dongle.") }
        return Check(title: "Its speed", verdict: .warn, text: "\(ms) ms for one request, which is slow: short changes can be missed. Another app on the same dongle, or a phone far from it, makes it slower.")
    }

    private static func dongleCar(_ f: Facts) -> Check {
        f.carName.isEmpty ? Check(title: "The car", verdict: .bad, text: "Which car is this dongle in? Until you choose, nothing is recorded.", fix: .chooseCar) : Check(title: "The car", verdict: .good, text: f.carName)
    }

    private static func checks(_ f: Facts, _ d: DongleFacts) -> Check? {
        if d.checks { return Check(title: "Health checks", verdict: .good, text: "On. Every drive is recorded and checked.") }
        if f.canaryOn == false { return nil } // the server's own line says it
        return Check(title: "Health checks", verdict: .unknown, text: d.automated == nil ? "Off for this dongle: only the odometer is read." : "Off for this dongle: it isn't used.")
    }

    private static func sent(_ d: DongleFacts) -> Check? {
        let t = "From the phone to Glovebox"
        if !d.odometerError.isEmpty { return Check(title: t, verdict: .warn, text: "The odometer reading isn't there yet: \(d.odometerError)", fix: .retry) }
        if d.waiting > 0 && !d.sendError.isEmpty { return Check(title: t, verdict: .warn, text: "\(n(d.waiting, "drive")) on the phone. \(d.sendError)", fix: .retry) }
        if d.waiting > 0 { return Check(title: t, verdict: .busy, text: "\(n(d.waiting, "drive")) on the phone, about to go.", fix: .retry) }
        return d.seenAgo == nil ? nil : Check(title: t, verdict: .good, text: "Everything read is in Glovebox.")
    }

    private static func startsItself(_ f: Facts, _ d: DongleFacts) -> Check {
        let t = "In the background"
        if d.automated == false { return Check(title: t, verdict: .unknown, text: "It looks for the car by itself, which can take a few minutes after you get in. An automation in Shortcuts starts it at once.", fix: .automate) }
        return Check(title: t, verdict: .good, text: "Your automation starts it when you get in the car.")
    }
}
