import Foundation

/// The Glovebox half of setting up a CANary device from the phone, once the Bluetooth link is signed in: the
/// phone gives CANary what it needs to send this car's check-ins and drives to Glovebox (this phone's server
/// address, the car, and a key Glovebox makes for it), sets its clock, asks it to check in, and then waits
/// until Glovebox says it heard from it. Nothing is typed into CANary's own page.
///
/// It also answers "is it working?" afterwards, from both ends: what CANary says about its last upload
/// (`deviceSync`, over Bluetooth) and what Glovebox says about its last check-in (`serverView`).
/// The same steps as the Android app's `canary/CanarySetup.kt`.
@MainActor
enum CanarySetup {
    /// Where CANary sends its drives, as its settings say.
    struct Uploads { let url: String; let vehicleId: Int; let keySet: Bool }

    /// What CANary says about sending to Glovebox (its /api/status), over the link.
    struct DeviceSync {
        let configured: Bool
        let busy: Bool
        /// Unix seconds of its last complete upload, by its own clock; 0 if none since it started.
        let lastOk: Int64
        let lastError: String
        let pending: Int
        let vin: String
        let throughPhone: Bool
    }

    /// What Glovebox says about the car's CANary (/api/app/canary/status, Glovebox 0.8+).
    struct ServerView {
        let enabled: Bool
        let canEnable: Bool
        let auth: Bool
        let serverTime: Int64
        let hasDevice: Bool
        /// Unix seconds, server clock, of the device's last check-in; 0 for never.
        let seenAt: Int64
        let drives: Int
        let pending: Int
        let firmware: String
        let keyInUse: Bool
        let keyless: Bool
        /// The last odometer CANary wrote to the car (the car's unit) and when (unix seconds); 0 for none yet.
        var odometer = 0
        var odometerAt: Int64 = 0
        var recordsOdometer = true
    }

    /// How giving CANary this server's details went.
    enum Result {
        /// CANary took the settings; `since` is the server's clock at that moment, for `verify`.
        case sent(since: Int64)
        /// CANary is switched off on the server; `canEnable` when this account may switch it on.
        case off(canEnable: Bool, message: String)
        case failed(String)
    }

    /// How waiting for Glovebox to hear from CANary went.
    enum Verified: Equatable {
        case heard
        /// Not within the wait; CANary's own reason when it gave one, in plain words.
        case notYet(String?)
    }

    private static func json(_ data: Data) -> [String: Any]? { try? JSONSerialization.jsonObject(with: data) as? [String: Any] }
    private static func int64(_ v: Any?) -> Int64 { (v as? NSNumber)?.int64Value ?? 0 }

    /// CANary's upload settings over the link, or nil when it isn't connected or didn't say.
    static func uploads() async -> Uploads? {
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/config", query: nil, body: nil)
        guard r.status == 200, let o = json(r.body), let g = (o["config"] as? [String: Any])?["glovebox"] as? [String: Any] else { return nil }
        return Uploads(url: g["url"] as? String ?? "", vehicleId: (g["vehicle_id"] as? NSNumber)?.intValue ?? 0,
                       keySet: g["api_key_set"] as? Bool ?? false)
    }

    /// CANary's own account of its uploads, or nil when it isn't connected.
    static func deviceSync() async -> DeviceSync? {
        guard CanaryLink.shared.state.isReady else { return nil }
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/status", query: nil, body: nil)
        guard r.status == 200, let o = json(r.body) else { return nil }
        let sync = o["sync"] as? [String: Any] ?? [:]
        let net = o["net"] as? [String: Any] ?? [:]
        return DeviceSync(configured: sync["configured"] as? Bool ?? false, busy: sync["busy"] as? Bool ?? false,
                          lastOk: int64(sync["last_ok"]), lastError: sync["last_error"] as? String ?? "",
                          pending: (sync["pending_trips"] as? NSNumber)?.intValue ?? 0,
                          vin: ((o["vehicle"] as? [String: Any])?["vin"] as? String ?? "").trimmingCharacters(in: .whitespaces),
                          throughPhone: net["ssid"] as? String == "phone")
    }

    /// Glovebox's side, or nil when the server can't be reached or is older than 0.8.
    static func serverView(vehicleId: Int = AppSettings.shared.vehicleId) async -> ServerView? {
        guard vehicleId > 0, let data = try? await GloveboxClient().canaryStatus(vehicleId: vehicleId), let o = json(data) else { return nil }
        let device = o["device"] as? [String: Any]
        let key = o["key"] as? [String: Any]
        return ServerView(enabled: o["enabled"] as? Bool ?? false, canEnable: o["canEnable"] as? Bool ?? false, auth: o["auth"] as? Bool ?? false,
                          serverTime: int64(o["serverTime"]), hasDevice: device != nil, seenAt: int64(device?["seenAt"]),
                          drives: (device?["drives"] as? NSNumber)?.intValue ?? 0, pending: (device?["pendingTrips"] as? NSNumber)?.intValue ?? 0,
                          firmware: device?["firmware"] as? String ?? "", keyInUse: key?["inUse"] as? Bool ?? false,
                          keyless: o["keyless"] as? Bool ?? false,
                          odometer: max(0, (device?["odometer"] as? NSNumber)?.intValue ?? 0),
                          odometerAt: max(0, int64(device?["odometerAt"])),
                          recordsOdometer: device?["recordsOdometer"] as? Bool ?? true)
    }

    /// "61,234 mi · 2 hours ago": the odometer CANary last wrote to the car; nil before the first one.
    static func odometerText(_ value: Int, at: Int64, unit: String?) -> String? {
        guard value > 0 else { return nil }
        let when = Date(timeIntervalSince1970: TimeInterval(at)).formatted(.relative(presentation: .named))
        return "\(value.formatted()) \(unit == "km" ? "km" : "mi") · \(when)"
    }

    /// The car a VIN belongs to among this account's cars, by Glovebox's records; nil when none or the server can't say.
    static func vehicleFor(vin: String) async -> (id: Int, name: String)? {
        guard vin.count == 17, let data = try? await GloveboxClient().canaryVehicle(vin: vin), let o = json(data),
              let id = (o["vehicleId"] as? NSNumber)?.intValue, id > 0 else { return nil }
        return (id, o["vehicleName"] as? String ?? "")
    }

    /// The Wi-Fi networks CANary knows (names only; it never sends passwords back), or nil when it isn't connected.
    static func wifiNetworks() async -> [String]? {
        guard CanaryLink.shared.state.isReady else { return nil }
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/config", query: nil, body: nil)
        guard r.status == 200, let o = json(r.body) else { return nil }
        let list = ((o["config"] as? [String: Any])?["wifi"] as? [String: Any])?["networks"] as? [[String: Any]] ?? []
        return list.compactMap { ($0["ssid"] as? String).flatMap { $0.isEmpty ? nil : $0 } }
    }

    /// Adds a Wi-Fi network to CANary (first in its list, so it is kept when the list is full; CANary keeps four).
    /// The others keep their passwords: CANary keeps a saved password when only the name is sent.
    static func addWifi(ssid: String, password: String) async -> String? {
        guard let known = await wifiNetworks() else { return "CANary isn't connected. Switch the ignition on and try again." }
        var list: [[String: Any]] = [["ssid": ssid, "pass": password]]
        list += known.filter { $0 != ssid }.prefix(3).map { ["ssid": $0] }
        guard let body = try? JSONSerialization.data(withJSONObject: ["wifi": ["networks": list]]) else { return "Couldn't write it." }
        let r = await CanaryLink.shared.api(method: "POST", path: "/api/config", query: nil, body: body)
        return r.status == 200 ? nil : "CANary didn't take it (\(r.status))."
    }

    /// Whether `u` already sends this phone's car to this phone's Glovebox.
    static func isOurs(_ u: Uploads) -> Bool {
        let s = AppSettings.shared
        return !u.url.isEmpty && LinkCodec.sameServer(u.url, base: s.server) && s.vehicleId > 0 && u.vehicleId == s.vehicleId
            && (u.keySet || !AppModel.shared.garage.serverAuth)
    }

    /// Switches CANary on for the server (the owner account only). Nil when it worked, else why not.
    static func enableOnServer() async -> String? {
        do {
            _ = try await GloveboxClient().canaryEnable()
            Task { await AppModel.shared.sync(force: true) }
            return nil
        } catch let e as GloveboxClient.HttpError {
            switch e.code {
            case 403: return "Only the owner account can switch CANary on. Ask whoever runs this Glovebox to do it under Admin > CANary."
            case 404, 405: return "This Glovebox is older than 0.8. Switch CANary on in its Settings > Server on the web."
            default: return e.message
            }
        } catch {
            return "Glovebox didn't answer: \(error.localizedDescription)"
        }
    }

    /// Gives CANary this server's address, this phone's car and a key of its own, then asks it to check in.
    static func connect() async -> Result {
        let s = AppSettings.shared
        guard s.vehicleId > 0 else { return .failed("Choose this phone's car first.") }
        let setup: [String: Any]
        do {
            let data = try await GloveboxClient().canarySetup(vehicleId: s.vehicleId)
            setup = json(data) ?? [:]
        } catch let e as GloveboxClient.HttpError {
            let body = json(e.body)
            if body?["code"] as? String == "canary_off" { return .off(canEnable: body?["canEnable"] as? Bool ?? false, message: e.message) }
            /* a 0.7.1 server answers 404 when CANary is off, with the same words */
            if e.code == 404 && e.message.hasPrefix("CANary is switched off") { return .off(canEnable: false, message: e.message) }
            if e.code == 405 || (e.code == 404 && e.message.hasPrefix("Not found on this server")) {
                return .failed("Glovebox is older than 0.7.1. Update the server, or enter the address and key on CANary's own page.")
            }
            if e.code == 403 && e.message.hasPrefix("Sign in to make a key") {
                return .failed("This Glovebox (0.7.1) can't make a key for the owner account. Update it to 0.8, or sign the app in as another user.")
            }
            return .failed(e.message)
        } catch {
            return .failed("Glovebox didn't answer: \(error.localizedDescription). Is the phone online?")
        }
        var gb: [String: Any] = ["url": Links.normalise(s.server), "vehicle_id": s.vehicleId, "upload_logs": true]
        if let unit = setup["odometerUnit"] as? String, unit == "km" || unit == "mi" { gb["odometer_unit"] = unit }
        if let key = setup["apiKey"] as? String, !key.isEmpty { gb["api_key"] = key }
        guard let body = try? JSONSerialization.data(withJSONObject: ["glovebox": gb]) else { return .failed("Couldn't write CANary's settings.") }
        let link = CanaryLink.shared
        guard link.state.isReady else { return .failed("CANary isn't connected any more. Is the ignition still on?") }
        let r = await link.api(method: "POST", path: "/api/config", query: nil, body: body)
        guard r.status == 200 else { return .failed("CANary didn't take the settings (\(r.status)).") }
        let now = Date()
        if let time = try? JSONSerialization.data(withJSONObject: ["unix": Int(now.timeIntervalSince1970),
                                                                   "tz_offset_min": TimeZone.current.secondsFromGMT(for: now) / 60]) {
            _ = await link.api(method: "POST", path: "/api/time", query: nil, body: time)
        }
        _ = await link.api(method: "POST", path: "/api/sync", query: nil, body: Data("{}".utf8))
        /* an older server sends no clock: then any check-in from a minute ago on counts */
        let serverTime = int64(setup["serverTime"])
        return .sent(since: serverTime > 0 ? serverTime - 5 : Int64(now.timeIntervalSince1970) - 60)
    }

    /// Waits until Glovebox hears from CANary after `since` (server clock), up to `seconds`. `progress` gets a line to
    /// show meanwhile. On a server older than 0.8 there's no way to ask, so CANary's own word counts.
    static func verify(since: Int64, seconds: Double = 60, progress: (String) -> Void = { _ in }) async -> Verified {
        let deadline = Date().addingTimeInterval(seconds)
        var why: String?
        var oldServer = false
        var sawBusy = false
        while Date() < deadline {
            let server = await serverView()
            if server == nil { oldServer = true }
            if let server, server.seenAt >= since { return .heard }
            if let device = await deviceSync() {
                if device.busy { sawBusy = true }
                why = device.lastError.isEmpty ? nil : friendly(device.lastError)
                if device.busy { progress(device.throughPhone ? "CANary is checking in through this phone…" : "CANary is checking in…") }
                else if let why { progress(why) } else { progress("Waiting for CANary to check in…") }
                if oldServer && sawBusy && !device.busy && device.lastError.isEmpty && device.lastOk > 0 { return .heard }
                /* CANary gave up with a reason it won't get past by itself (a refused key, a wrong address) */
                if sawBusy && !device.busy, let why, !device.lastError.contains("not reachable") { return .notYet(why) }
            }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
        }
        return .notYet(why)
    }

    /// CANary's reasons for a failed upload (au12/CANary sync.c), in plain words with what to do.
    static func friendly(_ error: String) -> String {
        let e = (error.hasPrefix("odometer: ") ? String(error.dropFirst(10)) : error).trimmingCharacters(in: .whitespaces)
        if e.isEmpty { return "" }
        if e.hasPrefix("server not reachable") { return "CANary couldn't reach Glovebox. Check that this phone is online, or that Glovebox is reachable from CANary's Wi-Fi." }
        if e.hasPrefix("API key rejected") || e.contains("API key was not accepted") { return "Glovebox turned CANary's key down. Tap Fix it to give it a new one." }
        if e.contains("needs an API key") { return "Glovebox asks for a key and CANary has none. Tap Fix it to give it one." }
        if e.contains("moved to https") { return "Glovebox's address needs https://. Set it under Admin > Server on the web, then tap Fix it." }
        if e.contains("redirects elsewhere") { return "CANary's Glovebox address sends it somewhere else. Check the server address under Admin > Server, then tap Fix it." }
        if e.hasPrefix("not found") { return "Glovebox didn't recognise CANary's car or address. Tap Fix it." }
        if e.hasPrefix("sync did not complete") || e.hasPrefix("unexpected reply") { return "The last upload didn't finish. CANary tries again by itself." }
        return "CANary says: \(e)"
    }
}
