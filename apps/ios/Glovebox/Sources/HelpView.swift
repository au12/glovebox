import SwiftUI
import UIKit

/// Help and support: check every step, send a report, and debug mode for when a report has to say more.
/// The same as the Android app's `ui/HelpScreen.kt`.
struct HelpView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @State private var said: String?
    @State private var reporting = false
    @State private var marking = false
    @State private var note = ""
    @State private var marked = false
    @State private var recorded = 0
    @State private var wanted = false

    private var on: Bool { settings.debugUntil > Date().timeIntervalSince1970 }

    var body: some View {
        List {
            Section {
                NavigationLink { CheckView() } label: { row("checklist", "Check everything", "The phone, the car's device, the server") }
                Button { reporting = true } label: { row("doc.zipper", "Send a report", "One file with what's needed to find out why") }.tint(GB.text)
                NavigationLink { DongleTestView() } label: { row("testtube.2", "Test an OBD dongle", "See what it can do, and send it in") }
                NavigationLink { ActivityView() } label: { row("list.bullet.rectangle", "Activity", "What the app has been doing") }
            } footer: {
                Text("Something doesn't work? Check every step first: it says what's in the way and has a button to put it right. A report is for when that isn't enough.")
            }

            Section {
                Toggle(isOn: $wanted) {
                    row("ladybug", "Debug mode", on ? "On until \(Date(timeIntervalSince1970: settings.debugUntil).formatted(.dateTime.month(.abbreviated).day().hour().minute()))" : "Off. Records everything in detail, for finding a problem")
                }
                if on {
                    Button { note = ""; marking = true } label: { row("flag", "Mark this moment", marked ? "Marked" : "Tap it the moment something goes wrong") }.tint(GB.text)
                }
                if recorded > 0 {
                    HStack {
                        Text("Recorded so far: \(size(recorded))").font(.gbCallout).foregroundStyle(GB.text2)
                        Spacer()
                        Button("Delete") {
                            Trace.clear()
                            Crashes.clear()
                            recorded = 0
                        }
                        .buttonStyle(.borderless)
                    }
                }
                if let said { Text(said).font(.gbFootnote).foregroundStyle(GB.orangeText) }
            } header: {
                Text("Debug mode")
            } footer: {
                Text("Switch it on, let it go wrong again, then send a report. It covers this phone, the CANary it's connected to and, if you're an admin, the server. It switches itself off after a week. Passwords, keys, addresses, Wi-Fi names and the end of the VIN are never recorded.")
            }

            Section("About") {
                LabeledContent("This app", value: DebugMode.version)
                LabeledContent("The server", value: model.garage.serverVersion.isEmpty ? "unknown" : model.garage.serverVersion)
                Link(destination: URL(string: "https://github.com/au12/glovebox/issues")!) {
                    LabeledContent("Report a problem on GitHub") { Image(systemName: "arrow.up.forward").foregroundStyle(GB.text3) }
                }
                .tint(GB.text)
            }
        }
        .navigationTitle("Help and support")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
        .onAppear { wanted = on }
        .onChange(of: wanted) { _, v in
            if v == on { return }
            said = nil
            Task { said = await DebugMode.set(v) }
        }
        .sheet(isPresented: $reporting) { ReportSheet() }
        .alert("Mark this moment", isPresented: $marking) {
            TextField("What just happened? (optional)", text: $note)
            Button("Mark") {
                DebugMode.mark(note.trimmingCharacters(in: .whitespaces))
                marked = true
            }
            Button("Cancel", role: .cancel) {}
        }
        .task(id: on) {
            while !Task.isCancelled {
                recorded = await Task.detached { Trace.bytes() }.value
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func row(_ symbol: String, _ title: String, _ text: String) -> some View {
        HStack(spacing: 14) {
            IconChip(symbol: symbol)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(text).font(.gbFootnote).foregroundStyle(GB.text2)
            }
        }
    }
}

private func size(_ b: Int) -> String { b < 1024 * 1024 ? "\((b + 1023) / 1024) KB" : String(format: "%.1f MB", Double(b) / 1_048_576) }

/// Makes the report and offers the ways to send it.
struct ReportSheet: View {
    @EnvironmentObject private var settings: AppSettings
    @Environment(\.dismiss) private var dismiss
    @State private var doing: String? = "Starting"
    @State private var file: URL?
    @State private var bytes = 0
    @State private var said: String?
    @State private var sending = false

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                if let doing {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("\(doing)…").font(.gbBody)
                    }
                }
                if let file {
                    Text("\(file.lastPathComponent), \(size(bytes)). It leaves out passwords, keys, addresses and the end of the VIN.").font(.gbCallout).foregroundStyle(GB.text2)
                    ShareLink(item: file) { Label("Share it", systemImage: "square.and.arrow.up") }.buttonStyle(InkButtonStyle())
                    if settings.signedIn {
                        Button {
                            Task {
                                sending = true
                                said = await DebugReport.toServer(file) ?? "It's on your Glovebox: on the web, Admin › Help and diagnostics."
                                sending = false
                            }
                        } label: { Label(sending ? "Sending…" : "To my Glovebox", systemImage: "icloud.and.arrow.up") }
                        .buttonStyle(QuietButtonStyle()).disabled(sending)
                    }
                    Button {
                        Task {
                            UIPasteboard.general.string = await DebugReport.summary()
                            said = "Copied. Paste it into a message."
                        }
                    } label: { Label("Copy the summary", systemImage: "doc.on.doc") }
                    .buttonStyle(QuietButtonStyle())
                    Text("Share it, then Save to Files, keeps it on the phone.").font(.gbFootnote).foregroundStyle(GB.text2)
                }
                if let said { Text(said).font(.gbFootnote).foregroundStyle(GB.text2) }
                Spacer()
            }
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(GB.bg)
            .navigationTitle(file == nil ? "Making the report" : "The report is ready")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task {
            guard file == nil else { return }
            do {
                let f = try await DebugReport.make { doing = $0 }
                bytes = ((try? FileManager.default.attributesOfItem(atPath: f.path))?[.size] as? NSNumber)?.intValue ?? 0
                file = f
            } catch {
                said = "The report couldn't be made: \(error.localizedDescription)"
            }
            doing = nil
        }
    }
}

/// Every step of a drive's way, with what's in the way and a button for it.
struct CheckView: View {
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var carrier: Carrier
    @State private var asked = FactsNow.Asked()
    @State private var choosing = false
    @State private var adding = false
    @State private var setUp = false
    @State private var account = false
    @State private var automate = false
    @ObservedObject private var phone = PhoneCanary.shared

    var body: some View {
        let facts = FactsNow.now(asked)
        let checks = Checkup.run(facts), problem = Checkup.problem(facts)
        List {
            Section { headline(problem, Checkup.allWell(facts)) }
            Section {
                ForEach(checks, id: \.title) { check($0) }
            }
            Section {
                Button { again() } label: { Label("Check again", systemImage: "arrow.clockwise") }
            }
        }
        .navigationTitle("Check everything")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
        .followed($asked)
        .onAppear { again() }
        .navigationDestination(isPresented: $setUp) { CarDeviceView() }
        .navigationDestination(isPresented: $automate) { AutomationView() }
        .navigationDestination(isPresented: $account) { AccountSettingsView() }
        .confirmationDialog("Which car is it in?", isPresented: $choosing, titleVisibility: .visible) {
            ForEach(model.garage.vehicles) { v in
                Button(v.name) {
                    if settings.canary == nil { settings.vehicleId = v.id; phone.refresh() }
                    if let d = settings.canary?.device, !d.isEmpty { Task { await carrier.choose(d, vehicleId: v.id, name: v.name) } }
                }
            }
        }
        .sheet(isPresented: $adding) { AddCarView(newCar: model.garage.newCars.first?.id ?? 0) { _ in } }
    }

    private func again() {
        carrier.retry()
        link.poke()
        if settings.canary != nil && !link.state.isReady { link.connectAll() }
        if settings.canary == nil && settings.dongle != nil { phone.refresh() }
        Task { asked = await FactsNow.ask() }
    }

    private var fixer: Fixer { Fixer(setUp: { setUp = true }, chooseCar: { choosing = true }, addCar: { adding = true }, signIn: { account = true }, automate: { automate = true }) }

    @ViewBuilder private func headline(_ problem: Check?, _ allWell: String) -> some View {
        if let problem {
            Label("\(problem.title): \(problem.text)", systemImage: "exclamationmark.triangle.fill").foregroundStyle(problem.verdict == .bad ? GB.redText : GB.orangeText)
        } else {
            Label(allWell, systemImage: "checkmark.circle.fill").foregroundStyle(GB.greenText)
        }
    }

    private func check(_ c: Check) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Circle().fill(color(c.verdict)).frame(width: 9, height: 9)
            VStack(alignment: .leading, spacing: 3) {
                Text(c.title)
                Text(c.text).font(.gbFootnote).foregroundStyle(GB.text2)
                if c.verdict != .good, let l = label(c.fix) {
                    Button(l) { fixer.fix(c.fix) }.buttonStyle(.borderless).font(.gbSub).padding(.vertical, 6)
                }
            }
        }
    }
}

/// The app's short diary, newest first.
struct ActivityView: View {
    @ObservedObject private var log = EventLog.shared

    var body: some View {
        List {
            if log.lines.isEmpty { Text("Nothing yet.").foregroundStyle(GB.text2) }
            ForEach(Array(log.lines.enumerated().reversed()), id: \.offset) { _, line in
                Text(line).font(.system(.footnote, design: .monospaced)).foregroundStyle(GB.text2).textSelection(.enabled)
            }
        }
        .navigationTitle("Activity")
        .navigationBarTitleDisplayMode(.inline)
        .scrollContentBackground(.hidden)
        .background(GB.bg)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                ShareLink(item: log.lines.joined(separator: "\n")).disabled(log.lines.isEmpty)
                Button("Clear") { log.clear() }.disabled(log.lines.isEmpty)
            }
        }
    }
}
