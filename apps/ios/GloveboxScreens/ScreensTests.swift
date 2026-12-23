import SwiftUI
import UIKit
import XCTest
@testable import Glovebox

/// Pictures of the screens, filled by a made-up server (tools/screens-server.py), for someone without a Mac to look at:
/// what the Android app's `ScreensTest` is there. Started by hand (.github/workflows/screens.yml); no part of a
/// release's tests.
@MainActor
final class ScreensTests: XCTestCase {
    private let car = "WBA4B3C57GG000001"
    private var folder = URL(fileURLWithPath: NSTemporaryDirectory())

    func testScreens() async throws {
        let env = ProcessInfo.processInfo.environment
        guard let out = env["SCREENS"], let server = env["SCREENS_SERVER"] else {
            throw XCTSkip("SCREENS and SCREENS_SERVER say where the pictures go and where the data comes from")
        }
        folder = URL(fileURLWithPath: out)
        let s = AppSettings.shared, model = AppModel.shared
        // the server knows whose phone this is
        let me = Carrier.phone.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        let hello = try XCTUnwrap(URL(string: "\(server)/this-is?phone=\(me)"))
        _ = try await URLSession.shared.data(from: hello)
        s.server = server
        s.token = "made-up"
        s.accountName = "alex"
        await model.sync(force: true)
        XCTAssertEqual(2, model.garage.vehicles.count, "the made-up server didn't answer: \(model.lastError ?? "")")
        drives()

        try await shoot("garage", MainView(), height: 1500)
        try await shoot("garage-dark", MainView(), height: 1500, dark: true)
        try await shoot("vehicle", NavigationStack { VehicleView(vehicleId: 1) }, height: 1500)
        try await shoot("vehicle-connect", NavigationStack { VehicleView(vehicleId: 2) })
        try await shoot("vin", label)
        try await shoot("vin-dark", label, dark: true)
        try await shoot("vin-narrow", label, width: 320)
        try await shoot("vin-typing", fields)
        try await shoot("add-car-found", AddCarView(newCar: 3) { _ in })
        try await shoot("add-car", AddCarView { _ in })
        try await shoot("connect", ConnectView(device: "canary-demo07", car: "2018 Volkswagen Tiguan"))
        try await shoot("car-device", NavigationStack { CarDeviceView() }, height: 1700)
        try await shoot("car-device-dark", NavigationStack { CarDeviceView() }, height: 1700, dark: true)
        try await shoot("elsewhere", Form { ElsewhereSection(who: "Sam") }.scrollContentBackground(.hidden).background(GB.bg))
        if let home = model.garage.canary("canary-demo01") { try await shoot("stays", NavigationStack { StaysView(home: home) }) }
        try await shoot("settings", SettingsView(), height: 1100)
        try await shoot("check", NavigationStack { CheckView() }, height: 1300)
    }

    /// The label at the size the vehicle page gives it, and the button that opens it.
    private var label: some View {
        VStack(alignment: .leading, spacing: 20) {
            VinLabel(car: "2016 BMW 435i xDrive Gran Coupe", vin: car)
            if let v = AppModel.shared.garage.vehicles.first { VinSection(vehicle: v, canEdit: true) }
            Spacer()
        }
        .padding(16).padding(.top, 40).frame(maxWidth: .infinity, maxHeight: .infinity).background(GB.bg)
    }

    /// The field while somebody types: too short, a letter no VIN has, one that doesn't add up, and a good one.
    private var fields: some View {
        VStack(alignment: .leading, spacing: 24) {
            VinField(vin: .constant(""))
            VinField(vin: .constant("3VV2B7AX5JM01"), said: Vin.whileTyping("3VV2B7AX5JM01"))
            VinField(vin: .constant("3VV2B7AX5JMO12345"), said: Vin.whileTyping("3VV2B7AX5JMO12345"))
            VinField(vin: .constant("3VV2B7AX5JM012354"), said: Vin.whileTyping("3VV2B7AX5JM012354"))
            VinField(vin: .constant("1FTFW1E51NFA00001"), good: "2022 Ford F-150: SuperCrew, Pickup, 5.0 L, 8 cylinders")
            Spacer()
        }
        .padding(16).padding(.top, 40).frame(maxWidth: .infinity, maxHeight: .infinity).background(GB.bg)
    }

    /// A CANary that is asleep: one drive still on it, the others with Glovebox.
    private func drives() {
        AppSettings.shared.sawCanary(id: "6F3B2C1A-7B1D-4E55-9A52-2B7C00000001", name: "CANary", device: "canary-demo01")
        let now = Int(Date().timeIntervalSince1970), store = Carrier.shared.store, device = "canary-demo01"
        let hours: [Double] = [1.2, 9.5, 27, 50]
        let list = hours.map { h in
            Listed(id: "20261223-\(Int(h * 10))-demo", start: now - Int(h * 3600), durationS: 1500, km: 18.4, raw: 60_000, state: "ready", enc: "cnz", size: 10_000, final: true, vin: car)
        }
        _ = store.listed(CanaryOutbox(device: device, firmware: "0.10.0", vin: car, drives: list))
        store.placed(device, vehicleId: 1, name: "2016 BMW 435i xDrive Gran Coupe", how: "vin")
        for d in list.dropFirst() { store.delivered(device, d.id) }
        store.checkin(device, Data("{}".utf8), at: now - 1800)
        store.checkinDelivered(device, at: now - 1800, haveProfile: true)
    }

    private func shoot<V: View>(_ name: String, _ view: V, width: CGFloat = 393, height: CGFloat = 852, dark: Bool = false) async throws {
        var scene: UIWindowScene?
        for _ in 0..<50 where scene == nil { // the app itself is still coming up
            scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
            if scene == nil { try await Task.sleep(nanoseconds: 200_000_000) }
        }
        let window = UIWindow(windowScene: try XCTUnwrap(scene))
        window.frame = CGRect(x: 0, y: 0, width: width, height: height)
        window.overrideUserInterfaceStyle = dark ? .dark : .light
        window.rootViewController = UIHostingController(rootView: view
            .environmentObject(AppSettings.shared)
            .environmentObject(AppModel.shared)
            .environmentObject(CanaryLink.shared)
            .environmentObject(Carrier.shared)
            .environmentObject(Presenter())
            .tint(GB.text))
        window.isHidden = false
        window.layoutIfNeeded()
        try await Task.sleep(nanoseconds: 2_000_000_000)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        let picture = UIGraphicsImageRenderer(size: window.bounds.size, format: format).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        try XCTUnwrap(picture.jpegData(compressionQuality: 0.85)).write(to: folder.appendingPathComponent(name + ".jpg"))
        window.isHidden = true
        window.rootViewController = nil
    }
}
