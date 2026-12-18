import QuickLook
import SwiftUI
import UniformTypeIdentifiers

func fileSymbol(_ f: GFile) -> String {
    switch f.type {
    case "image": "photo"
    case "pdf": "doc.richtext"
    case "video": "film"
    case "audio": "waveform"
    case "text", "markdown": "doc.plaintext"
    case "csv": "tablecells"
    case "link": "link"
    default: "doc"
    }
}

/// One attachment: what it is, whether it is on the phone, and a tap that opens it.
struct FileRow: View {
    let file: GFile
    var detail: String = ""
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var presenter: Presenter
    @Environment(\.openURL) private var openURL

    var body: some View {
        let _ = model.filesChanged
        Button { presenter.file(file, openURL: openURL) } label: {
            HStack(spacing: 12) {
                IconChip(symbol: fileSymbol(file))
                VStack(alignment: .leading, spacing: 2) {
                    Text(file.title).font(.gbSub).foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                    let parts = [detail, file.isLink ? (URL(string: file.url)?.host ?? "Link") : (model.has(file) ? "On this phone" : "")].filter { !$0.isEmpty }
                    if !parts.isEmpty { Text(parts.joined(separator: " · ")).font(.gbFootnote).foregroundStyle(GB.text3).lineLimit(1) }
                }
                Spacer(minLength: 6)
                Image(systemName: file.isLink ? "arrow.up.right" : "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(GB.text3)
            }
            .padding(.horizontal, 14).padding(.vertical, 11).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// One record's attachments, for the documents page.
struct DocGroup: Identifiable {
    let id: String
    let title: String
    let detail: String
    let route: Route
    let files: [GFile]

    static func all(_ v: GVehicle) -> [DocGroup] {
        var out: [DocGroup] = []
        for d in v.documents {
            let info = Kinds.of(d.kind)
            let detail = [info.one, Due.shortDate(d.date), d.odometer > 0 ? Due.distance(d.odometer, v.unit) : ""].filter { !$0.isEmpty }.joined(separator: " · ")
            out.append(DocGroup(id: d.id, title: d.description.isEmpty ? info.one : d.description, detail: detail, route: .record(v.id, d.kind, d.recordId), files: d.files))
        }
        for n in v.notes where !n.files.isEmpty {
            out.append(DocGroup(id: "note-\(n.id)", title: n.title.isEmpty ? "Note" : n.title, detail: "Note", route: .record(v.id, "note", n.id), files: n.files))
        }
        return out
    }
}

/// Everything attached to a car's records and notes, by record.
struct DocumentsView: View {
    let vehicleId: Int
    @EnvironmentObject private var model: AppModel

    var body: some View {
        if let v = model.garage.vehicle(vehicleId) {
            let groups = DocGroup.all(v)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    if groups.isEmpty {
                        EmptyState(title: "No documents yet", text: "Receipts, manuals and photos attached to this vehicle's records show up here.", symbol: "folder")
                    } else {
                        Text("\(v.name) · \(v.documentCount) \(v.documentCount == 1 ? "file" : "files")").font(.gbCallout).foregroundStyle(GB.text2)
                    }
                    ForEach(Array(groups.enumerated()), id: \.element.id) { i, g in
                        VStack(alignment: .leading, spacing: 0) {
                            NavigationLink(value: g.route) {
                                HStack {
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(g.title).font(.gbHeadline).foregroundStyle(GB.text).lineLimit(2).multilineTextAlignment(.leading)
                                        Text(g.detail).font(.gbFootnote).monospacedDigit().foregroundStyle(GB.text3)
                                    }
                                    Spacer()
                                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(GB.text3)
                                }
                                .padding(.horizontal, 14).padding(.vertical, 12).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            ForEach(g.files) { f in Divider().overlay(GB.line); FileRow(file: f) }
                        }
                        .card()
                        .reveal(i)
                    }
                }
                .padding(16)
            }
            .background(GB.bg)
            .navigationTitle("Documents")
            .refreshable { await model.sync(force: true) }
        } else {
            EmptyState(title: "This vehicle is no longer in your garage", text: "", symbol: "car.side")
        }
    }
}

/// A document, opened right in the app: PDFs, photos, text and the rest through Quick Look, notes as rich text.
/// Share hands it on under its real name; Save to Files keeps a copy wherever the person chooses.
struct DocumentViewer: View {
    let file: GFile
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var local: URL?
    @State private var shared: URL?
    @State private var error: String?
    @State private var exporting = false
    @State private var saved = false

    var body: some View {
        NavigationStack {
            Group {
                if let local {
                    if file.type == "markdown", let text = try? String(contentsOf: local, encoding: .utf8) {
                        ScrollView { MarkdownText(source: text).padding(16) }.background(GB.bg)
                    } else {
                        QuickLookView(url: local).ignoresSafeArea(edges: .bottom)
                    }
                } else if let error {
                    EmptyState(title: "Couldn't open this document", text: error, symbol: "exclamationmark.triangle") {
                        Button("Try again") { self.error = nil; Task { await load() } }.buttonStyle(QuietButtonStyle()).frame(maxWidth: 200)
                    }
                } else {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text("Downloading \(file.title)…").font(.gbFootnote).foregroundStyle(GB.text2)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .navigationTitle(file.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                ToolbarItemGroup(placement: .primaryAction) {
                    if let shared {
                        Button { exporting = true } label: { Image(systemName: "square.and.arrow.down") }.accessibilityLabel("Save to Files")
                        ShareLink(item: shared) { Image(systemName: "square.and.arrow.up") }.accessibilityLabel("Share")
                    }
                }
            }
            .sheet(isPresented: $exporting) {
                if let shared { ExportPicker(url: shared) { ok in exporting = false; if ok { saved = true } }.ignoresSafeArea() }
            }
            .overlay(alignment: .bottom) {
                if saved {
                    Label("Saved", systemImage: "checkmark.circle.fill").font(.gbSub).foregroundStyle(GB.onInk).padding(.horizontal, 16).padding(.vertical, 10)
                        .background(GB.ink, in: Capsule()).padding(.bottom, 30).transition(.move(edge: .bottom).combined(with: .opacity))
                        .task { try? await Task.sleep(for: .seconds(1.6)); withAnimation { saved = false } }
                }
            }
            .animation(.snappy, value: saved)
        }
        .task { await load() }
    }

    private func load() async {
        do {
            let url = try await model.fetch(file)
            shared = Self.namedCopy(url, file.title)
            local = shared ?? url
        } catch {
            self.error = (error as? GloveboxClient.HttpError)?.message ?? "It isn't on this phone yet, and the server couldn't be reached."
        }
    }

    /// The phone keeps documents under safe names of its own; what is shown, shared or saved carries the real one.
    static func namedCopy(_ url: URL, _ title: String) -> URL? {
        let name = title.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: ":", with: "-")
        let target = Files.shared.appendingPathComponent(name.isEmpty ? url.lastPathComponent : name)
        try? FileManager.default.removeItem(at: target)
        do { try FileManager.default.copyItem(at: url, to: target); return target } catch { return nil }
    }
}

private struct QuickLookView: UIViewControllerRepresentable {
    let url: URL
    func makeCoordinator() -> Coordinator { Coordinator(url) }
    func makeUIViewController(context: Context) -> QLPreviewController {
        let c = QLPreviewController()
        c.dataSource = context.coordinator
        return c
    }
    func updateUIViewController(_ c: QLPreviewController, context: Context) {
        if context.coordinator.url != url { context.coordinator.url = url; c.reloadData() }
    }

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        var url: URL
        init(_ url: URL) { self.url = url }
        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }
        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem { url as NSURL }
    }
}

/// The system's "Save to Files", for a copy.
private struct ExportPicker: UIViewControllerRepresentable {
    let url: URL
    let done: (Bool) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(done) }
    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let p = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
        p.delegate = context.coordinator
        return p
    }
    func updateUIViewController(_ p: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let done: (Bool) -> Void
        init(_ done: @escaping (Bool) -> Void) { self.done = done }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { done(true) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { done(false) }
    }
}
