import CoreBluetooth
import Foundation
import UIKit

// The iPhone app itself, without its screens, against CANary's simulator and a real server: its own Bluetooth code
// (over a socket, see apps/ios/tools/stand-ins), its courier, its rounds of deliveries, its garage, and at the end its
// debug report. This program only does what a person would: pair, type a code when asked, say which car when asked,
// tap "Use this phone instead" (`take`: so many seconds after another phone turned out to have CANary).
// The same options and output as the Android app's LinkRig.kt. Build: apps/ios/tools/check-app.sh OUT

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
        Task { @MainActor in exit(await (options["dongle"] == nil ? run(options) : dongle(options))) }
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
            // a car that gives no VIN: not before its person has said which one it is, and Glovebox has it there
            if o["pick"] != nil, all.first.map({ $0.vehicleId != vehicle || !$0.checkinDelivered }) ?? true { return false }
            if shared { return all.contains { $0.seenAt > 0 && $0.more == 0 } && all.allSatisfy { $0.checkinDelivered && $0.drives.allSatisfy { $0.stage == .delivered && $0.told } } }
            return confirmed() >= want && all.allSatisfy(\.checkinDelivered)
        }
        var connections = 0, was = LinkState.off, asked = 0, chose = false, seen = Set<String>(), old = false, there = 0, takeAt: Date?
        /// For the check that CANary never has two phones: when this one had it.
        func seat(_ has: Bool) { print((has ? "   HAS " : "   LET ") + String(Int(Date().timeIntervalSince1970 * 1000))) }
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
                if now.isReady != was.isReady { seat(now.isReady) }
                if now.isReady { connections += 1 }
                if let e = now.elsewhere, was.elsewhere == nil {
                    print("   \(e.by) has it")
                    if let s = o["take"].flatMap(Double.init), takeAt == nil { takeAt = Date().addingTimeInterval(s) }
                }
                if case let .refused(reason, _) = now {
                    asked += 1
                    print("   it wants its code: \(reason)")
                    if let code = o["code"], asked < 4 { app.retry(code: code) }
                }
                if case let .failed(why, _) = now, seen.insert(why).inserted { print("   \(why)") }
                was = now
            }
            if let at = takeAt, at < Date() { takeAt = .distantFuture; print("   takes it"); app.take() }
            // Which car: the server knows by the VIN. One that can't (`old-server`), or a car that gives none (`pick`): the app asks.
            if o["old-server"] != nil || o["pick"] != nil, let c = carrier.carried.first, !chose, c.seenAt > 0, c.vehicleId != vehicle, c.vehicleId > 0 || carrier.delivery.blocked == .noCar || c.how == "unknown" || Date() > started.addingTimeInterval(8) {
                print("   " + (c.vehicleId == 0 ? "the app asks which car" : "the app took it for car \(c.vehicleId)") + "; told it \(vehicle)")
                await carrier.choose(c.device, vehicleId: vehicle, name: "the rig's car")
                chose = true
            }
            await pause(0.1)
        }
        let good = old ? there : confirmed(), ok = shared ? finished() : good >= want
        print("\(ok ? "OK" : "NOT DONE"): \(good) drives delivered and confirmed of \(want) wanted, \(connections) connections, \(String(format: "%.1f", Date().timeIntervalSince(started))) s")
        for d in carrier.store.all().flatMap(\.drives) where d.stage != .delivered { print("   \(d.id) \(d.stage.rawValue) \(d.have)/\(d.size) \(d.error)") }
        for (car, n) in Dictionary(grouping: carrier.store.all().flatMap(\.drives).filter { $0.stage == .delivered }, by: \.wentTo).mapValues(\.count) { print("   \(n) went to: \(car.isEmpty ? "(not said)" : car)") }
        await AppModel.shared.sync(force: true)
        for c in carrier.store.all() { print("   CANary is in: \(c.vehicleName.isEmpty ? c.newCarName.isEmpty ? "?" : c.newCarName : c.vehicleName) (\(c.how)\(c.unsure ? ", unsure" : ""))") }
        // a car that isn't in the garage: its person adds it, and the phone shows it there
        if o["add"] != nil {
            guard let new = AppModel.shared.garage.newCars.first else { print("NOT DONE: the garage has no new car to add"); return 1 }
            print("   Glovebox offers: \(new.title), \(new.drives) drives, VIN \(new.vin)")
            let id = (try? await GloveboxClient().addVehicle(["year": new.year, "make": new.make, "model": new.model.isEmpty ? "Found" : new.model, "vin": new.vin, "fuelType": new.fuelType, "newCar": new.id])) ?? 0
            await AppModel.shared.sync(force: true)
            let c = carrier.store.all().first
            print("   added as car \(id): the garage has \(AppModel.shared.garage.vehicle(id)?.name ?? "nothing") with VIN \(AppModel.shared.garage.vehicle(id)?.vin ?? ""); the phone says CANary is in \(c?.vehicleName ?? "")")
            if id <= 0 || c?.vehicleId != id || !AppModel.shared.garage.newCars.isEmpty { print("NOT DONE: it isn't in the garage"); return 1 }
        }
        do {
            let file = try await DebugReport.make()
            let to = URL(fileURLWithPath: (o["dir"] ?? "/tmp") + "/report.zip")
            try? FileManager.default.removeItem(at: to)
            try FileManager.default.copyItem(at: file, to: to)
            let sent = await DebugReport.toServer(file)
            print("   report: \((try? Data(contentsOf: to).count) ?? 0) B as \(file.lastPathComponent), \(sent ?? "sent to the server")")
        } catch { print("   the report failed: \(error)"); return 1 }
        if app.state.isReady { seat(false) } // it is gone with this program
        await pause(1)
        if UIApplication.shared.open != 0 { print("   \(UIApplication.shared.open) background tasks were never ended"); return 1 }
        return ok ? 0 : 1
    }

    /// A car with an OBD dongle (CANary's simulated one, canary-elm): found, tested, a drive read through it with the
    /// connection dropped in between, and the drive and the odometer in Glovebox at the end.
    @MainActor static func dongle(_ o: [String: String]) async -> Int32 {
        var bad = 0
        func check(_ ok: Bool, _ what: String) { print((ok ? "ok   " : "FAIL ") + what); if !ok { bad += 1 } }
        func until(_ s: Double, _ f: () -> Bool) async -> Bool { let end = Date().addingTimeInterval(s); while Date() < end { if f() { return true }; await pause(0.2) }; return f() }
        // `vehicle`: the car this phone has the dongle down for; `really`: the one it is plugged into, by the VIN
        let at = o["dongle"]!.split(separator: ":").map(String.init), was = Int(o["vehicle"] ?? "1")!, vehicle = Int(o["really"] ?? "") ?? was
        let id = UUID(uuidString: "6B1D3C5A-0000-4000-8000-0000000000BB")!
        StandInRadio.devices = [.init(id: id, name: o["name"] ?? "VEEPEAK", host: at[0], port: UInt16(at[1])!, services: ["180A": [("2A29", .read)], "FFF0": [("FFF1", .notify), ("FFF2", [.write, .writeWithoutResponse])]])]
        KnownDongles.override = try? String(contentsOfFile: o["known"]!, encoding: .utf8)
        PhoneCanary.profilesOverride = URL(fileURLWithPath: o["profiles"]!)
        let s = AppSettings.shared, p = PhoneCanary.shared
        s.server = o["server"]!
        s.token = "the-rig-has-no-sign-in"
        s.vehicleId = was
        DebugMode.start()
        _ = await DebugMode.set(true)
        await AppModel.shared.sync(force: true)
        check(AppModel.shared.garage.canaryOnServer, "the server has CANary on")

        let scan = NearbyScan()
        scan.start()
        check(await until(10) { !scan.found.isEmpty }, "found: \(scan.found.first.map { "\($0.label), \($0.score)" } ?? "nothing")")
        scan.stop()
        guard let n = scan.found.first else { return 1 }
        s.dongle = PairedDongle(id: n.id.uuidString, name: n.label)
        p.refresh()
        check(p.enabled, "CANary's checks are on for this car")
        if o["wait"] != nil { // nobody says the phone is in the car: the charging battery does
            check(await until(120) { p.now.awake }, "it noticed the engine by itself, \(p.now.voltage ?? 0) V")
        } else {
            p.gotIn("the rig")
            check(await until(60) { p.now.awake }, "the car is awake")
        }
        check(await until(60) { p.now.driving && (p.now.rpm ?? 0) > 300 }, "a drive, \(Int(p.now.rpm ?? 0)) rpm, answers as \(p.answersAs)")
        check(await until(60) { p.now.odometerKm > 1000 }, "the odometer: \(p.now.odometerKm) km")
        check(await until(60) { s.vehicleId == vehicle }, "the dongle is car \(vehicle)'s, by the VIN" + (was != vehicle ? "; it was car \(was)'s" : ""))
        let facts = FactsNow.now(await FactsNow.ask())
        check(facts.dongle?.driving == true && Checkup.problem(facts) == nil, "the checks have nothing to say: \(Checkup.problem(facts).map { "\($0.title): \($0.text)" } ?? "none")")
        await pause(15)
        StandInRadio.power(false)
        check(await until(5) { p.link == .failed("Bluetooth is off") }, "Bluetooth off is noticed")
        await pause(2)
        StandInRadio.power(true)
        check(await until(30) { p.now.driving }, "the same drive goes on after a dropped connection")
        let r = await p.api(method: "GET", path: "/api/status")
        check(Json.str(((Json.object(r.body)?["vehicle"] as? [String: Any])?["profile"] as? [String: Any])?["id"]) == o["expect"], "the car's profile")
        check(await until(Double(o["seconds"] ?? "240")!) { !p.now.driving && !p.now.awake }, "the drive ends with the engine")
        var there = 0, odometer = 0
        for _ in 0..<60 where there == 0 {
            let q = await GloveboxClient().send("GET", "/api/app/canary/status?vehicleId=\(vehicle)")
            there = Json.int((q.json["device"] as? [String: Any])?["drives"])
            await AppModel.shared.sync(force: true)
            odometer = AppModel.shared.garage.vehicle(vehicle)?.odometer ?? 0
            await pause(1)
        }
        check(there > 0, "\(there) drive in Glovebox; still here: \(p.waiting) \(p.sendError)")
        for _ in 0..<20 where odometer == 0 { await AppModel.shared.sync(force: true); odometer = AppModel.shared.garage.vehicle(vehicle)?.odometer ?? 0; await pause(1) }
        check(odometer > 1000, "the odometer in Glovebox: \(odometer)")
        if was != vehicle { check(AppModel.shared.garage.vehicle(was)?.odometer == 0, "and nothing of it on the car it was in before") }
        check(AppModel.shared.garage.vehicle(vehicle)?.canaryDevice?.onPhone == true && p.enabled, "the server knows it as a phone, and it goes on")
        check(await until(200) { p.link == .waiting }, "then it lets go of the dongle")

        // the dongle on its own, as someone would who sends one in
        DongleTester.shared.start(n, withCar: o["parked"] == nil)
        check(await until(120) { if case .running = DongleTester.shared.state { return false }; return true }, "the test ends")
        if case let .done(_, verdict, summary, file, car) = DongleTester.shared.state {
            check(["full", "good", "basic"].contains(verdict), "\(verdict), car \(car): \(summary)")
            check((try? Data(contentsOf: file)).map { $0.count > 1500 } ?? false, file.lastPathComponent)
        } else { check(false, "the test: \(DongleTester.shared.state)") }
        DongleTester.shared.reset()
        // one nobody knows how to talk to still gives a file that says what it is
        let odd = UUID(uuidString: "6B1D3C5A-0000-4000-8000-0000000000CC")!
        StandInRadio.devices.append(.init(id: odd, name: "Odd OBD", host: at[0], port: UInt16(at[1])!, services: ["ABCD": [("ABCE", .read)]]))
        DongleTester.shared.start(Nearby(id: odd, name: "Odd OBD", label: "Odd OBD", score: 2, rssi: -50, services: [], maker: nil), withCar: true)
        check(await until(60) { if case .running = DongleTester.shared.state { return false }; return true }, "one with nothing to talk through ends too")
        if case let .done(_, verdict, summary, file, _) = DongleTester.shared.state { check(verdict == "no_channel" && (try? String(contentsOf: file, encoding: .utf8))?.contains("0000abce-") == true, "\(verdict): \(summary)") } else { check(false, "no file: \(DongleTester.shared.state)") }
        if let file = try? await DebugReport.make() { try? FileManager.default.removeItem(atPath: o["dir"]! + "/report.zip"); try? FileManager.default.copyItem(atPath: file.path, toPath: o["dir"]! + "/report.zip") } else { check(false, "the report") }
        p.stop()
        check(await until(20) { UIApplication.shared.open == 0 }, "no background task left open")
        print(bad == 0 ? "OK: all well" : "NOT DONE: \(bad) failed")
        return bad == 0 ? 0 : 1
    }

    private static func pause(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
}
