import SwiftUI
import WebKit

/// CANary's own pages (the ones the WiCAN Pro serves) over the Bluetooth link: live readings,
/// checks, codes, the car's tests. The pages come from the app; their calls to /api go to the
/// device over the link. Nothing else loads in this view.
struct CanaryPagesView: View {
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var settings: AppSettings
    @State private var code = ""
    @State private var said: String?

    /// "Mark this moment": a marker in the drive CANary is recording, shown on the drive's charts in Glovebox.
    private func mark() {
        Task {
            let r = await link.api(method: "POST", path: "/api/mark", query: nil, body: Data("{}".utf8))
            let error = (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["error"] as? String
            said = r.status == 200 ? "Moment marked" : (error ?? "Couldn't mark it")
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            said = nil
        }
    }

    var body: some View {
        Group {
            switch link.state {
            case .ready:
                Pages().ignoresSafeArea(edges: .bottom)
            case let .refused(reason, _):
                Form {
                    Section {
                        Text("\(reason). Enter the 6-digit code from CANary's page under Settings › Phone app. Glovebox fills it in by itself once CANary has checked in over Wi-Fi.")
                        TextField("Pairing code", text: $code).keyboardType(.numberPad)
                        Button("Pair") { link.retry(code: code) }.disabled(code.count != 6 || !code.allSatisfy(\.isNumber))
                    }
                }
            case let .failed(why):
                VStack(spacing: 12) {
                    Text(why).multilineTextAlignment(.center).foregroundStyle(.secondary)
                    Button("Try again") { link.retry(code: nil) }
                }
                .padding()
            default:
                VStack(spacing: 12) {
                    ProgressView()
                    Text(link.state == .pairing ? "Signing in to \(settings.canaryName ?? "CANary")…"
                         : "Waiting for \(settings.canaryName ?? "CANary"). It connects by itself when the car is on.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)
                }
                .padding()
            }
        }
        .navigationTitle(settings.canaryName ?? "CANary")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if link.state.isReady {
                ToolbarItem(placement: .primaryAction) {
                    Button { mark() } label: { Label("Mark this moment", systemImage: "bookmark") }
                }
            }
        }
        .overlay(alignment: .bottom) {
            if let said { Text(said).font(.footnote).padding(10).background(.regularMaterial, in: Capsule()).padding(.bottom, 24) }
        }
        .onAppear { link.connectIfPaired() }
    }

    private struct Pages: UIViewRepresentable {
        func makeCoordinator() -> Bridge { Bridge() }

        func makeUIView(context: Context) -> WKWebView {
            let config = WKWebViewConfiguration()
            config.setURLSchemeHandler(context.coordinator, forURLScheme: Bridge.scheme)
            // POST and the like go through a message handler that answers (WebKit drops some request bodies).
            config.userContentController.addScriptMessageHandler(context.coordinator, contentWorld: .page, name: "canary")
            config.userContentController.addUserScript(WKUserScript(source: Bridge.script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
            let w = WKWebView(frame: .zero, configuration: config)
            w.navigationDelegate = context.coordinator
            w.load(URLRequest(url: URL(string: "\(Bridge.scheme)://device/index.html")!))
            return w
        }

        func updateUIView(_ w: WKWebView, context: Context) {}
    }
}

/// Serves the pages from the app bundle and their /api calls from CANary over Bluetooth.
final class Bridge: NSObject, WKURLSchemeHandler, WKScriptMessageHandlerWithReply, WKNavigationDelegate {
    static let scheme = "canary-app"
    static let script = """
    window.CANARY_APP = true;
    window.CANARY_APP_FEATURES = \(CanaryAppCalls.features);
    (function () {
      const f = window.fetch.bind(window);
      window.fetch = function (input, init) {
        init = init || {};
        const m = (init.method || 'GET').toUpperCase();
        const url = typeof input === 'string' ? input : input.url;
        if (m === 'GET' || !/^(\\/|canary-app:\\/\\/device\\/)api\\//.test(url)) return f(input, init);
        return window.webkit.messageHandlers.canary.postMessage({ method: m, url: url, body: typeof init.body === 'string' ? init.body : null })
          .then(r => new Response(r.body, { status: r.status, headers: { 'Content-Type': 'application/json' } }));
      };
    })();
    """

    private static var webRoot: URL? { Bundle.main.url(forResource: "web", withExtension: nil) }
    private var stopped = Set<ObjectIdentifier>()

    func webView(_ w: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        decisionHandler(action.request.url?.scheme == Self.scheme ? .allow : .cancel)
    }

    func webView(_ w: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url else { return }
        let path = url.path.isEmpty || url.path == "/" ? "/index.html" : url.path
        if path.hasPrefix("/api/") {
            Task { @MainActor in
                let r = await CanaryLink.shared.api(method: task.request.httpMethod ?? "GET", path: path, query: url.query, body: task.request.httpBody)
                self.finish(task, url: url, status: r.status, type: r.contentType.isEmpty ? "application/json" : r.contentType, data: r.body)
            }
            return
        }
        guard !path.contains(".."), let root = Self.webRoot, let data = try? Data(contentsOf: root.appendingPathComponent(String(path.dropFirst()))) else {
            finish(task, url: url, status: 404, type: "text/plain", data: Data())
            return
        }
        let type: String = switch (path as NSString).pathExtension {
        case "html": "text/html"
        case "js": "text/javascript"
        case "css": "text/css"
        case "json": "application/json"
        case "svg": "image/svg+xml"
        case "png": "image/png"
        case "woff2": "font/woff2"
        default: "application/octet-stream"
        }
        finish(task, url: url, status: 200, type: type, data: data)
    }

    func webView(_ w: WKWebView, stop task: WKURLSchemeTask) { stopped.insert(ObjectIdentifier(task)) }

    private func finish(_ task: WKURLSchemeTask, url: URL, status: Int, type: String, data: Data) {
        guard !stopped.contains(ObjectIdentifier(task)) else { return }
        let resp = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1",
                                   headerFields: ["Content-Type": type, "Cache-Control": "no-store"])!
        task.didReceive(resp)
        task.didReceive(data)
        task.didFinish()
    }

    func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) async -> (Any?, String?) {
        // saving files, opening links, fetching CANary releases: see CanaryAppCalls
        if let m = message.body as? [String: Any], let kind = m["kind"] as? String {
            return (await CanaryAppCalls.handle(kind, m), nil)
        }
        guard let m = message.body as? [String: Any], let method = m["method"] as? String, let urlString = m["url"] as? String,
              let url = URL(string: urlString, relativeTo: URL(string: "\(Self.scheme)://device/")) else {
            return (["status": 400, "body": "{}"], nil)
        }
        let body = (m["body"] as? String).map { Data($0.utf8) }
        let r = await CanaryLink.shared.api(method: method, path: url.path, query: url.query, body: body)
        let text = String(decoding: r.body, as: UTF8.self)
        if url.path == "/api/codes/clear" && r.status == 200 { await Self.noteCleared(text) }
        return (["status": r.status, "body": text], nil)
    }

    /// Clearing codes goes into the car's history in Glovebox, through the outbox so it survives being offline.
    @MainActor private static func noteCleared(_ reply: String) {
        let vehicle = AppSettings.shared.vehicleId
        guard vehicle > 0 else { return }
        let codes = ((try? JSONSerialization.jsonObject(with: Data(reply.utf8)) as? [String: Any])?["cleared"] as? [String]) ?? []
        let when = DateFormatter.localizedString(from: Date(), dateStyle: .medium, timeStyle: .short)
        let text = "Cleared from the Glovebox app with CANary on \(when)" +
            (codes.isEmpty ? ". No stored codes were listed at the time." : ": \(codes.joined(separator: ", ")).") +
            " Permanent codes stay until the car has re-tested itself."
        AppModel.shared.queue("note", vehicleId: vehicle, body: ["description": "Trouble codes cleared", "noteText": text, "tags": ["canary"], "pinned": false])
        Task { await AppModel.shared.sync() }
    }
}
