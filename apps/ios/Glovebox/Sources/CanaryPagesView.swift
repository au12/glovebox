import SwiftUI
import WebKit

/// CANary's own pages (the ones the WiCAN Pro serves) over the Bluetooth link: live readings,
/// checks, codes, the car's tests. The pages come from the app; their calls to /api go to the
/// device over the link. Nothing else loads in this view.
struct CanaryPagesView: View {
    @EnvironmentObject private var link: CanaryLink
    @EnvironmentObject private var settings: AppSettings
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var phone = PhoneCanary.shared
    @State private var said: String?
    /// The pages have been up for this CANary: they stay through a drop.
    @State private var opened = false
    /// It has been gone long enough to say so.
    @State private var away = false

    /// The engine on this phone, with an OBD dongle, rather than a CANary device.
    private var onPhone: Bool { phone.pagesHere && phone.enabled }

    /// "Mark this moment": a marker in the drive CANary is recording, shown on the drive's charts in Glovebox.
    private func mark() {
        Task {
            let body = Data("{}".utf8)
            let r = onPhone ? await phone.api(method: "POST", path: "/api/mark", body: body) : await link.api(method: "POST", path: "/api/mark", body: body)
            let error = (try? JSONSerialization.jsonObject(with: r.body) as? [String: Any])?["error"] as? String
            said = r.status == 200 ? "Moment marked" : (error ?? "Couldn't mark it")
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            said = nil
        }
    }

    var body: some View {
        Group {
            // The pages stay up when the connection drops: whatever someone was reading, typing or installing goes on a
            // moment later, once the phone has connected again.
            if onPhone {
                Pages(engine: true).id("phone").ignoresSafeArea(edges: .bottom)
                    // while they are open the engine reads the car, also when it is only parked with the ignition on
                    .onAppear { phone.looking(true) }
                    .onDisappear { phone.looking(false) }
            } else if opened || link.state.isReady {
                VStack(spacing: 0) {
                    if away { Notice(text: awayText, symbol: "antenna.radiowaves.left.and.right.slash", tone: .soon).padding(.horizontal, 16).padding(.vertical, 8) }
                    Pages(engine: false).id("device").ignoresSafeArea(edges: .bottom)
                }
            } else {
                waiting
            }
        }
        .navigationTitle(onPhone ? settings.dongle?.name ?? "OBD dongle" : settings.canaryName ?? "CANary")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if link.state.isReady || (onPhone && phone.now.driving) {
                ToolbarItem(placement: .primaryAction) {
                    Button { mark() } label: { Label("Mark this moment", systemImage: "bookmark") }
                }
            }
        }
        .overlay(alignment: .bottom) {
            if let said { Text(said).font(.footnote).padding(10).background(.regularMaterial, in: Capsule()).padding(.bottom, 24) }
        }
        .onAppear { link.connectAll() }
        .onChange(of: link.state, initial: true) { _, now in
            if now.isReady { opened = true }
            if case .refused = now { opened = false }
            if now.elsewhere != nil { opened = false } // another phone has it: its pages are that one's
        }
        .onChange(of: settings.canaryPeripheral) { opened = link.state.isReady }
        .task(id: link.state.isReady) {
            away = false
            if link.state.isReady { return }
            try? await Task.sleep(nanoseconds: 2_500_000_000) // a short drop isn't worth a word
            if !Task.isCancelled { away = true }
        }
    }

    private var awayText: String {
        if case let .failed(why, true) = link.state { return why }
        return "Connecting to CANary again. It's out of range, or asleep with the car off."
    }

    @ViewBuilder private var waiting: some View {
        switch link.state {
        case .refused:
            Form { CodeSection() }
        case let .elsewhere(_, _, by, _):
            Form { ElsewhereSection(who: model.garage.phoneWithCanary(by)) }.scrollContentBackground(.hidden).background(GB.bg)
        case let .failed(why, _):
            VStack(spacing: 12) {
                Text(why).multilineTextAlignment(.center).foregroundStyle(GB.text2)
                Button("Try again") { link.retry(code: nil) }
            }
            .padding()
        default:
            VStack(spacing: 12) {
                ProgressView()
                Text(link.state == .pairing ? "Signing in to \(settings.canaryName ?? "CANary")…"
                     : "Waiting for \(settings.canaryName ?? "CANary"). It connects by itself when the car is on, or while CANary is still awake after a drive.")
                    .multilineTextAlignment(.center).foregroundStyle(GB.text2)
            }
            .padding()
        }
    }

    private struct Pages: UIViewRepresentable {
        let engine: Bool
        func makeCoordinator() -> Bridge { Bridge(engine: engine) }

        func makeUIView(context: Context) -> WKWebView {
            let config = WKWebViewConfiguration()
            config.setURLSchemeHandler(context.coordinator, forURLScheme: Bridge.scheme)
            // POST and the like go through a message handler that answers (WebKit drops some request bodies).
            config.userContentController.addScriptMessageHandler(context.coordinator, contentWorld: .page, name: "canary")
            config.userContentController.addUserScript(WKUserScript(source: (engine ? "window.CANARY_APP_ENGINE = true;\n" : "") + Bridge.script, injectionTime: .atDocumentStart, forMainFrameOnly: true))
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
        return new Promise((ok, no) => {
          const s = init.signal, stop = () => no(new DOMException('Aborted', 'AbortError'));
          if (s) { if (s.aborted) return stop(); s.addEventListener('abort', stop); }
          window.webkit.messageHandlers.canary.postMessage({ method: m, url: url, body: typeof init.body === 'string' ? init.body : null }).then(r => {
            if (s) s.removeEventListener('abort', stop);
            ok(new Response(r.body, { status: r.status, headers: { 'Content-Type': 'application/json' } }));
          }, no);
        });
      };
    })();
    """

    /// Whether the answers come from the engine on this phone.
    private let engine: Bool
    init(engine: Bool) { self.engine = engine }

    private static var webRoot: URL? { Bundle.main.url(forResource: "web", withExtension: nil) }
    /// The page's requests being answered. Kept here so that a new one can't take the place in memory of one that was
    /// stopped and be mistaken for it.
    private var live: [ObjectIdentifier: WKURLSchemeTask] = [:]

    /// A request made during a short drop waits for the connection to come back.
    @MainActor private func ask(_ method: String, _ path: String, _ query: String?, _ body: Data?) async -> LinkCodec.ApiReply {
        if engine { return await PhoneCanary.shared.api(method: method, path: path, query: query, body: body) }
        _ = await CanaryLink.shared.ready(within: 8)
        return await CanaryLink.shared.api(method: method, path: path, query: query, body: body)
    }

    /// iOS ends the page's process to save memory, most often while the app is in the background: without this it stays blank.
    func webViewWebContentProcessDidTerminate(_ w: WKWebView) {
        Trace.log("app", "iOS ended CANary's page; loading it again")
        w.reload()
    }

    func webView(_ w: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        decisionHandler(action.request.url?.scheme == Self.scheme ? .allow : .cancel)
    }

    func webView(_ w: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url else { return }
        live[ObjectIdentifier(task)] = task
        let path = url.path.isEmpty || url.path == "/" ? "/index.html" : url.path
        if path.hasPrefix("/api/") {
            Task { @MainActor in
                let r = await self.ask(task.request.httpMethod ?? "GET", path, url.query, task.request.httpBody)
                self.finish(task, url: url, status: r.status, type: r.contentType.isEmpty ? "application/json" : r.contentType, data: r.body, total: r.total)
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

    func webView(_ w: WKWebView, stop task: WKURLSchemeTask) { live[ObjectIdentifier(task)] = nil }

    /// `total`: a part of a big answer says how big the whole is, for the page's progress.
    private func finish(_ task: WKURLSchemeTask, url: URL, status: Int, type: String, data: Data, total: Int? = nil) {
        guard live.removeValue(forKey: ObjectIdentifier(task)) != nil else { return }
        var headers = ["Content-Type": type, "Cache-Control": "no-store"]
        if let total { headers["X-Canary-Total"] = "\(total)" }
        let resp = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers)!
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
        let r = await ask(method, url.path, url.query, body)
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
        EventLog.log("CANary: trouble codes cleared\(codes.isEmpty ? "" : " (\(codes.joined(separator: " ")))")")
        AppModel.shared.queue("note", vehicleId: vehicle, body: ["description": "Trouble codes cleared", "noteText": text, "tags": ["canary"], "pinned": false])
        Task { await AppModel.shared.sync() }
    }
}
