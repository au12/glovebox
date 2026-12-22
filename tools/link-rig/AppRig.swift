import CoreBluetooth
import Foundation
import UIKit

// The iPhone app itself, without its screens, against CANary's simulator and a real server: its own Bluetooth code
// (over a socket, see apps/ios/tools/stand-ins), its courier, its rounds of deliveries, its garage, and at the end its
// debug report. This program only does what a person would: pair, type a code when asked, say which car when asked.
// The same options and output as LinkRig.swift. Build: apps/ios/tools/check-app.sh OUT

@main
struct AppRig {
    static func main() {
        setvbuf(stdout, nil, _IOLBF, 0)
        var o: [String: String] = [:]
        for a in CommandLine.arguments.dropFirst() { let p = a.split(separator: "=", maxSplits: 1).map(String.init); o[p[0]] = p.count > 1 ? p[1] : "" }
        let dir = o["dir"] ?? "/tmp/app-rig"
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        for k in ["HOME", "CFFIXED_USER_HOME"] { setenv(k, dir, 1) }
        setenv("XDG_DATA_HOME", dir + "/data", 1)
        setenv("XDG_CONFIG_HOME", dir + "/config", 1)
        let options = o
        Task { @MainActor in exit(await run(options)) }
        dispatchMain()
    }

    @MainActor static func run(_ o: [String: String]) async -> Int32 {
        let link = o["link"]!.split(separator: ":").map(String.init)
        let want = Int(o["want"] ?? "1")!, vehicle = Int(o["vehicle"] ?? "1")!
        let started = Date(), until = started.addingTimeInterval(Double(o["seconds"] ?? "120")!)
        let id = UUID(uuidString: "6B1D3C5A-0000-4000-8000-0000000000AA")!
        StandInRadio.devices = [.init(id: id, name: "CANary-RIG", host: link[0], port: UInt16(link[1])!)]
        StandInRadio.fullEvery = 23

        let s = AppSettings.shared, app = CanaryLink.shared, carrier = Carrier.shared
        let server = o["server"] ?? "http://127.0.0.1:8080"
        let offline = Double(o["offline"] ?? "0")!
        s.server = offline > 0 ? "http://127.0.0.1:9" : server
        s.token = "the-rig-has-no-sign-in"
        DebugMode.start()
        _ = await DebugMode.set(true)
        await AppModel.shared.sync(force: true)
        if offline > 0 {
            NWPathMonitor.network(false)
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: UInt64(offline * 1e9))
                print("   online again")
                s.server = server
                NWPathMonitor.network(true)
            }
        }
        if let at = o["bluetooth-off"].flatMap(Double.init) {
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: UInt64(at * 1e9))
                StandInRadio.power(false)
                print("   Bluetooth off: \(app.state)")
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                StandInRadio.power(true)
            }
        }

        // as a person would: look for it, tap it
        app.scan()
        while app.found.isEmpty && Date() < until { await pause(0.1) }
        guard let p = app.found.first else { print("NOT DONE: nothing found"); return 1 }
        app.pair(p)

        func confirmed() -> Int { carrier.store.all().flatMap(\.drives).filter { $0.stage == .delivered && $0.told }.count }
        let shared = o["shared"] != nil
        func finished() -> Bool {
            let all = carrier.store.all()
            if shared { return all.contains { $0.seenAt > 0 && $0.more == 0 } && all.allSatisfy { $0.checkinDelivered && $0.drives.allSatisfy { $0.stage == .delivered && $0.told } } }
            return confirmed() >= want && all.allSatisfy(\.checkinDelivered)
        }
        var connections = 0, was = LinkState.off, asked = 0, chose = false, seen = Set<String>(), old = false, there = 0
        while Date() < until && !(old ? there >= want : finished()) {
            let now = app.state
            if now.isReady && !now.collects && !old {
                // before 0.8 it sends its drives itself, through the phone: what the setup screen does for it
                old = true
                print("   before 0.8, so it is told where to send")
                Task { @MainActor in await CanarySetup.oldWay(vehicle) { print("   \($0)") } }
                Task { @MainActor in while true { there = await CanarySetup.serverView(vehicleId: vehicle)?.drives ?? there; await pause(3) } }
            }
            if now != was {
                if now.isReady { connections += 1 }
                if case let .refused(reason, _) = now {
                    asked += 1
                    print("   it wants its code: \(reason)")
                    if let code = o["code"], asked < 4 { app.retry(code: code) }
                }
                if case let .failed(why, _) = now, seen.insert(why).inserted { print("   \(why)") }
                was = now
            }
            // which car: the app finds out, or asks
            if let c = carrier.carried.first, !chose, c.seenAt > 0, c.vehicleId != vehicle, c.vehicleId > 0 || carrier.delivery.blocked == .noCar || Date() > started.addingTimeInterval(8) {
                print("   " + (c.vehicleId == 0 ? "the app asks which car" : "the app took it for car \(c.vehicleId)") + "; told it \(vehicle)")
                carrier.choose(c.device, vehicleId: vehicle, name: "the rig's car")
                chose = true
            }
            await pause(0.1)
        }
        let good = old ? there : confirmed(), ok = shared ? finished() : good >= want
        print("\(ok ? "OK" : "NOT DONE"): \(good) drives delivered and confirmed of \(want) wanted, \(connections) connections, \(String(format: "%.1f", Date().timeIntervalSince(started))) s")
        for d in carrier.store.all().flatMap(\.drives) where d.stage != .delivered { print("   \(d.id) \(d.stage.rawValue) \(d.have)/\(d.size) \(d.error)") }
        do {
            let file = try await DebugReport.make()
            let to = URL(fileURLWithPath: (o["dir"] ?? "/tmp") + "/report.zip")
            try? FileManager.default.removeItem(at: to)
            try FileManager.default.copyItem(at: file, to: to)
            let sent = await DebugReport.toServer(file)
            print("   report: \((try? Data(contentsOf: to).count) ?? 0) B as \(file.lastPathComponent), \(sent ?? "sent to the server")")
        } catch { print("   the report failed: \(error)"); return 1 }
        await pause(1)
        if UIApplication.shared.open != 0 { print("   \(UIApplication.shared.open) background tasks were never ended"); return 1 }
        return ok ? 0 : 1
    }

    private static func pause(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
}
