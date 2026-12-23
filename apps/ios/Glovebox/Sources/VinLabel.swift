import AVFoundation
import SwiftUI
import UIKit

/// The sticker's own colours: paper and ink in either theme, so its barcode always scans.
private enum Sticker {
    static let paper = UIColor(red: 0.969, green: 0.969, blue: 0.957, alpha: 1)
    static let edge = UIColor(red: 0.725, green: 0.729, blue: 0.706, alpha: 1)
    static let ink = UIColor(red: 0.106, green: 0.110, blue: 0.118, alpha: 1)
    static let soft = UIColor(red: 0.333, green: 0.345, blue: 0.361, alpha: 1)
    static let green = UIColor(red: 0.082, green: 0.478, blue: 0.286, alpha: 1)
}

/// "View VIN" under a car's name, which opens the label from the car's door frame; "Add the VIN" when there is none yet.
/// The same as the web's and the Android app's (`ui/VinLabel.kt`).
struct VinSection: View {
    let vehicle: GVehicle
    let canEdit: Bool
    @State private var open = false
    @State private var editing = false
    @Environment(\.accessibilityReduceMotion) private var still

    private var words: String { vehicle.vin.isEmpty ? "Add the VIN" : open ? "Hide VIN" : "View VIN" }

    var body: some View {
        if !vehicle.vin.isEmpty || canEdit {
            VStack(alignment: .leading, spacing: 0) {
                Button(action: tap) {
                    HStack(spacing: 8) {
                        BarsGlyph().fill(GB.text2).frame(width: 18, height: 18)
                        Text(words).font(.gbSub).foregroundStyle(GB.text2)
                    }
                    .padding(.vertical, 10).padding(.trailing, 12).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                if open && !vehicle.vin.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        VinLabel(car: vehicle.name, vin: vehicle.vin)
                        if canEdit {
                            Button { editing = true } label: {
                                Text("Correct it").font(.gbFootnote).foregroundStyle(GB.text2).padding(.horizontal, 4).padding(.vertical, 9).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .transition(.opacity)
                }
            }
            .sheet(isPresented: $editing) {
                VinEditor(vehicle: vehicle) { saved in if saved { open = true } }
            }
        }
    }

    private func tap() {
        if vehicle.vin.isEmpty { editing = true } else if still { open.toggle() } else { withAnimation(.easeInOut(duration: 0.22)) { open.toggle() } }
    }
}

/// A few bars, as the web's icon has them.
struct BarsGlyph: Shape {
    func path(in r: CGRect) -> Path {
        let u = r.width / 16
        var p = Path()
        for (x, w) in [(1, 1), (3, 1), (5, 1), (7, 2), (10, 1), (12, 1), (14, 1)] as [(CGFloat, CGFloat)] {
            p.addRect(CGRect(x: r.minX + x * u, y: r.minY + 3 * u, width: w * u, height: 10 * u))
        }
        return p
    }
}

/// The label: the car, a Code 39 barcode a scanner reads, and the VIN to select or copy.
struct VinLabel: View {
    let car: String
    let vin: String
    @State private var copied = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        VStack(spacing: 8) {
            HStack {
                Text(car).lineLimit(1)
                Spacer(minLength: 12)
                Text(copied ? "Copied" : "VIN").foregroundStyle(Color(uiColor: copied ? Sticker.green : Sticker.ink))
            }
            .font(.barlow(13, .medium, relativeTo: .footnote)).foregroundStyle(Color(uiColor: Sticker.ink))
            VinBars(vin: vin).frame(height: 46).accessibilityLabel("Barcode of the VIN")
            // on a small screen, or one set to show everything larger, the number is smaller rather than cut off
            ViewThatFits(in: .horizontal) {
                number(21)
                number(18)
                number(15)
            }
        }
        .padding(.horizontal, 14).padding(.top, 11).padding(.bottom, 7)
        .frame(maxWidth: .infinity)
        .background(Color(uiColor: Sticker.paper), in: shape)
        .overlay(shape.strokeBorder(Color(uiColor: Sticker.edge), lineWidth: 1.5))
        .task(id: copied) {
            guard copied else { return }
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            copied = false
        }
    }

    private func number(_ size: CGFloat) -> some View {
        HStack(spacing: 2) {
            SelectableVin(vin: vin, size: size).accessibilityLabel(vin.map(String.init).joined(separator: " "))
            Button(action: copy) {
                Image(systemName: copied ? "checkmark" : "doc.on.doc").font(.system(size: 17)).foregroundStyle(Color(uiColor: copied ? Sticker.green : Sticker.soft))
                    .frame(width: 40, height: 40).contentShape(Rectangle())
            }
            .buttonStyle(.plain).accessibilityLabel("Copy the VIN")
        }
    }

    private func copy() {
        UIPasteboard.general.string = vin
        copied = true
    }
}

/// The barcode, every bar a whole number of pixels wide.
private struct VinBars: View {
    let vin: String
    @Environment(\.displayScale) private var scale

    var body: some View {
        let elements = Vin.elements(vin), px = max(scale, 1)
        Canvas { context, size in
            let room = Int(size.width * px), w = Vin.widths(elements, room: room)
            var x = max(0, (room - elements.reduce(0) { $0 + ($1 ? w.wide : w.narrow) }) / 2)
            var bars = Path()
            for (i, wide) in elements.enumerated() {
                let n = wide ? w.wide : w.narrow
                if i % 2 == 0 { bars.addRect(CGRect(x: CGFloat(x) / px, y: 0, width: CGFloat(n) / px, height: size.height)) }
                x += n
            }
            context.fill(bars, with: .color(Color(uiColor: Sticker.ink)))
        }
    }
}

/// The VIN as text to select: SwiftUI's own selection only takes the whole of it, this one any part.
private struct SelectableVin: UIViewRepresentable {
    let vin: String
    let size: CGFloat

    func makeUIView(context: Context) -> UITextView {
        let v = UITextView()
        v.isEditable = false
        v.isSelectable = true
        v.isScrollEnabled = false
        v.backgroundColor = .clear
        v.textContainerInset = .zero
        v.textContainer.lineFragmentPadding = 0
        v.textContainer.maximumNumberOfLines = 1
        v.tintColor = Sticker.green
        v.setContentHuggingPriority(.required, for: .horizontal)
        return v
    }

    func updateUIView(_ v: UITextView, context: Context) {
        let font = UIFont(name: "BarlowSemiCondensed-SemiBold", size: size) ?? .monospacedSystemFont(ofSize: size * 0.85, weight: .semibold)
        v.attributedText = NSAttributedString(string: vin, attributes: [.font: font, .foregroundColor: Sticker.ink, .kern: size / 10])
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView v: UITextView, context: Context) -> CGSize? {
        v.sizeThatFits(CGSize(width: 1000, height: 200))
    }
}

// MARK: - typing or scanning one

/// The VIN as it is typed: capitals, a camera button, and a word when something can't be right.
struct VinField: View {
    @Binding var vin: String
    var said: Vin.Said?
    var good: String?
    @State private var scanning = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                TextField("", text: $vin)
                    .textInputAutocapitalization(.characters).autocorrectionDisabled().keyboardType(.asciiCapable).textFieldStyle(GBField())
                    .accessibilityLabel("VIN")
                    .onChange(of: vin) { _, now in
                        let c = String(Vin.clean(now).prefix(20))
                        if c != now { vin = c }
                    }
                Button { scanning = true } label: {
                    Image(systemName: "barcode.viewfinder").font(.title3).foregroundStyle(GB.text).frame(width: 46, height: 44)
                        .background(GB.raised, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(GB.lineStrong))
                }
                .buttonStyle(.plain).accessibilityLabel("Scan it with the camera")
            }
            Text(good ?? said?.text ?? "On the driver's door frame, behind the windshield or on the insurance card")
                .font(.gbFootnote).foregroundStyle(good != nil ? GB.greenText : said?.warn == true ? GB.orangeText : GB.text2)
        }
        .sheet(isPresented: $scanning) {
            VinScanner { vin = $0 }
        }
    }
}

/// Reads a VIN with the camera: the barcode on the sticker in the driver's door frame, or the one on the papers.
struct VinScanner: View {
    let onVin: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var missed = false

    var body: some View {
        NavigationStack {
            QRScannerView(onCode: { text in
                if let v = Vin.scanned(text) { onVin(v) }
                dismiss()
            }, types: [.code39, .code128, .dataMatrix, .qr], accepts: { text in
                let ok = Vin.scanned(text) != nil
                if !ok { missed = true }
                return ok
            })
            .ignoresSafeArea(edges: .bottom)
            .overlay(alignment: .bottom) {
                Text(missed ? "There's no VIN in that code. The sticker may have a second one." : "The barcode on the sticker in the driver's door frame")
                    .font(.gbCallout).foregroundStyle(.white).multilineTextAlignment(.center)
                    .padding(.horizontal, 14).padding(.vertical, 10).background(.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .padding(.horizontal, 24).padding(.bottom, 32)
            }
            .navigationTitle("Scan the VIN")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}

private struct VinEditor: View {
    let vehicle: GVehicle
    /// True when a VIN was saved, false when it was taken out.
    let onSaved: (Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var vin: String
    @State private var busy = false
    @State private var problem: String?

    init(vehicle: GVehicle, onSaved: @escaping (Bool) -> Void) {
        self.vehicle = vehicle
        self.onSaved = onSaved
        _vin = State(initialValue: vehicle.vin)
    }

    /// A car from before 1981 has a shorter one, and an odd one may still be right: only what can't be a VIN is held back.
    private var can: Bool { !busy && vin != vehicle.vin && (vin.isEmpty || (5...17).contains(vin.count) && !Vin.hasStray(vin)) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("Of the \(vehicle.name). CANary finds its car by it.").font(.gbCallout).foregroundStyle(GB.text2)
                    VinField(vin: $vin, said: Vin.whileTyping(vin))
                    if let problem { Notice(text: problem, symbol: "exclamationmark.circle", tone: .overdue) }
                }
                .padding(16)
            }
            .background(GB.bg)
            .navigationTitle(vehicle.vin.isEmpty ? "Add the VIN" : "Correct the VIN")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(busy) }
                ToolbarItem(placement: .confirmationAction) { Button(busy ? "Saving…" : "Save") { save() }.disabled(!can) }
            }
            .onChange(of: vin) { problem = nil }
        }
        .interactiveDismissDisabled(busy)
        .presentationDetents([.medium, .large])
    }

    private func save() {
        busy = true
        Task {
            defer { busy = false }
            do {
                try await GloveboxClient().setVin(vehicle.id, vin)
                AppModel.shared.setVin(vehicle.id, vin)
                Task { await AppModel.shared.sync(force: true) }
                onSaved(!vin.isEmpty)
                dismiss()
            } catch {
                problem = whyNot(error)
            }
        }
    }
}

/// The server's own reason, or that it couldn't be asked.
func whyNot(_ error: Error) -> String { (error as? GloveboxClient.HttpError)?.message ?? "The server couldn't be reached. Try again when you're online." }
