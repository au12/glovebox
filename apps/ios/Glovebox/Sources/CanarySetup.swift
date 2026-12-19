import Foundation

/// The second half of setting up a CANary device from the phone: once the Bluetooth link is signed in,
/// the phone gives CANary what it needs to send this car's check-ins and drives to Glovebox (this phone's
/// server address, the car, and a key Glovebox makes for it), sets its clock and asks it to check in.
/// Nothing is typed into CANary's own page. The same steps as the Android app's `canary/CanarySetup.kt`.
@MainActor
enum CanarySetup {
    /// Where CANary sends its drives, as its settings say.
    struct Uploads { let url: String; let vehicleId: Int; let keySet: Bool }

    /// CANary's upload settings over the link, or nil when it isn't connected or didn't say.
    static func uploads() async -> Uploads? {
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/config", query: nil, body: nil)
        guard r.status == 200, let o = try? JSONSerialization.jsonObject(with: r.body) as? [String: Any],
              let g = (o["config"] as? [String: Any])?["glovebox"] as? [String: Any] else { return nil }
        return Uploads(url: g["url"] as? String ?? "", vehicleId: (g["vehicle_id"] as? NSNumber)?.intValue ?? 0,
                       keySet: g["api_key_set"] as? Bool ?? false)
    }

    /// The Wi-Fi networks CANary knows (names only; it never sends passwords back), or nil when it isn't connected.
    static func wifiNetworks() async -> [String]? {
        guard CanaryLink.shared.state.isReady else { return nil }
        let r = await CanaryLink.shared.api(method: "GET", path: "/api/config", query: nil, body: nil)
        guard r.status == 200, let o = try? JSONSerialization.jsonObject(with: r.body) as? [String: Any] else { return nil }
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

    /// Sets CANary up to send this phone's car to this phone's Glovebox. Nil when it worked, else why not.
    static func connect() async -> String? {
        let s = AppSettings.shared
        guard s.vehicleId > 0 else { return "Choose this phone's car first." }
        let setup: [String: Any]
        do {
            let data = try await GloveboxClient().canarySetup(vehicleId: s.vehicleId)
            setup = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
        } catch let e as GloveboxClient.HttpError {
            if e.code == 405 || (e.code == 404 && e.message.hasPrefix("Not found on this server")) {
                return "Glovebox is older than 0.7.1. Update the server, or enter the address and key on CANary's own page."
            }
            return e.message
        } catch {
            return "Glovebox didn't answer: \(error.localizedDescription)"
        }
        var gb: [String: Any] = ["url": Links.normalise(s.server), "vehicle_id": s.vehicleId, "upload_logs": true]
        if let unit = setup["odometerUnit"] as? String, unit == "km" || unit == "mi" { gb["odometer_unit"] = unit }
        if let key = setup["apiKey"] as? String, !key.isEmpty { gb["api_key"] = key }
        guard let body = try? JSONSerialization.data(withJSONObject: ["glovebox": gb]) else { return "Couldn't write CANary's settings." }
        let link = CanaryLink.shared
        guard link.state.isReady else { return "CANary isn't connected any more. Is the ignition still on?" }
        let r = await link.api(method: "POST", path: "/api/config", query: nil, body: body)
        guard r.status == 200 else { return "CANary didn't take the settings (\(r.status))." }
        let now = Date()
        if let time = try? JSONSerialization.data(withJSONObject: ["unix": Int(now.timeIntervalSince1970),
                                                                   "tz_offset_min": TimeZone.current.secondsFromGMT(for: now) / 60]) {
            _ = await link.api(method: "POST", path: "/api/time", query: nil, body: time)
        }
        _ = await link.api(method: "POST", path: "/api/sync", query: nil, body: Data("{}".utf8))
        return nil
    }
}
