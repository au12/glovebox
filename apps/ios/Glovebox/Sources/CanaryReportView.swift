import SwiftUI

/// A car's CANary week from Glovebox (/api/app/canary), kept for offline use.
struct CanaryReportView: View {
    let vehicleId: Int
    @State private var report: [String: Any]?
    @State private var error: String?

    var body: some View {
        Group {
            if let r = report {
                content(r)
            } else if let error {
                Text(error).foregroundStyle(.secondary)
            } else {
                ProgressView()
            }
        }
        .task(id: vehicleId) { await load() }
    }

    private func load() async {
        if let d = try? Data(contentsOf: Files.canary(vehicleId)) { report = try? JSONSerialization.jsonObject(with: d) as? [String: Any] }
        do {
            let d = try await GloveboxClient().canary(vehicleId: vehicleId)
            try? d.write(to: Files.canary(vehicleId), options: .atomic)
            report = try JSONSerialization.jsonObject(with: d) as? [String: Any]
            error = nil
        } catch {
            if report == nil { self.error = error.localizedDescription }
        }
    }

    @ViewBuilder private func content(_ r: [String: Any]) -> some View {
        let stats = r["stats"] as? [String: Any] ?? [:]
        let findings = GarageParser.list(r["findings"])
        let codes = GarageParser.list(r["codes"])
        let device = r["device"] as? [String: Any]
        let tests = GarageParser.list(r["selfTests"])
        let watched = GarageParser.list(r["watched"])
        VStack(alignment: .leading, spacing: 2) {
            Text("Week of \(GarageParser.str(r["week"]))").font(.headline)
            Text("\(GarageParser.int(stats["drives"])) drives · \(GarageParser.str(stats["distance"])) · \(GarageParser.str(stats["duration"]))")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        if findings.isEmpty && codes.isEmpty {
            Label("Nothing needs attention this week", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
        }
        ForEach(Array(findings.enumerated()), id: \.offset) { _, f in
            DisclosureGroup {
                let first = (f["first"] as? [String]) ?? []
                if !first.isEmpty {
                    Text("What to check first").font(.footnote.weight(.semibold))
                    ForEach(Array(first.enumerated()), id: \.offset) { i, s in Text("\(i + 1). \(s)").font(.footnote) }
                }
                let causes = (f["causes"] as? [String]) ?? []
                if !causes.isEmpty {
                    Text("Likely causes").font(.footnote.weight(.semibold))
                    ForEach(causes, id: \.self) { Text("• \($0)").font(.footnote) }
                }
                if let u = f["urgencyText"] as? String, !u.isEmpty { Text(u).font(.footnote.italic()) }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    HStack {
                        Circle().fill(severity(GarageParser.str(f["severity"]))).frame(width: 8, height: 8)
                        Text(GarageParser.str(f["headline"]).isEmpty ? GarageParser.str(f["title"]) : GarageParser.str(f["headline"])).font(.body.weight(.medium))
                    }
                    Text(GarageParser.str(f["sentence"])).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
        if !codes.isEmpty {
            Text("Trouble codes").font(.headline).padding(.top, 6)
            ForEach(Array(codes.enumerated()), id: \.offset) { _, c in
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(GarageParser.str(c["code"])) · \(GarageParser.str(c["kind"]).capitalized)").font(.body.monospaced().weight(.medium))
                    Text(GarageParser.str(c["meaning"])).font(.footnote)
                    let first = (c["first"] as? [String]) ?? []
                    if !first.isEmpty { Text("First: " + first[0]).font(.footnote).foregroundStyle(.secondary) }
                }
            }
        }
        if !tests.isEmpty {
            let failed = tests.filter { !GarageParser.bool($0["passed"]) }.count
            Text(failed == 0 ? "The car's own tests: all \(tests.count) passed" : "The car's own tests: \(failed) of \(tests.count) failed")
                .font(.subheadline).foregroundStyle(failed == 0 ? Color.secondary : Color.red)
        }
        if !watched.isEmpty {
            Text("Watched").font(.headline).padding(.top, 6)
            Text("Followed week by week, without a verdict").font(.footnote).foregroundStyle(.secondary)
            ForEach(Array(watched.enumerated()), id: \.offset) { _, w in
                VStack(alignment: .leading, spacing: 2) {
                    Text(GarageParser.str(w["title"])).font(.body.weight(.medium))
                    Text(GarageParser.str(w["sentence"])).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
        if let device {
            Text("\(GarageParser.str(device["name"])) · firmware \(GarageParser.str(device["firmware"])) · last seen \(GarageParser.str(device["seen"]).replacingOccurrences(of: "T", with: " "))")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func severity(_ s: String) -> Color {
        switch s {
        case "critical", "bad", "warning": return .red
        case "advisory", "watch": return .orange
        default: return .green
        }
    }
}
