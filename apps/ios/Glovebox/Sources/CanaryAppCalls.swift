import UIKit

/// What CANary's pages ask of the app beyond the device's /api: saving a file (the share sheet, with
/// Save to Files), opening a link in the phone's browser, and fetching a CANary release from GitHub so
/// the phone can carry an update to a device without internet. The pages learn these from
/// window.CANARY_APP_FEATURES. Mirrors CanaryAppCalls.kt.
@MainActor
enum CanaryAppCalls {
    /// 'link': the app itself says when the connection to CANary is gone.
    nonisolated static let features = "['save','open','fetch','link']"
    private static let maxFetch = 8 * 1024 * 1024

    private final class Job {
        var got = 0
        var size = 0
        var done = false
        var error: String?
        var data = Data()
    }
    private static var jobs: [String: Job] = [:]

    static func handle(_ kind: String, _ m: [String: Any]) async -> [String: Any] {
        switch kind {
        case "save": return await save(m)
        case "open":
            guard let s = m["url"] as? String, let url = URL(string: s), url.scheme == "https" else { return fail("Only web links open from here.") }
            _ = await UIApplication.shared.open(url)
            return ["ok": true]
        case "fetchStart": return fetchStart(m["url"] as? String ?? "")
        case "fetchStatus":
            guard let j = jobs[m["id"] as? String ?? ""] else { return fail("The download is gone. Try again.") }
            var r: [String: Any] = ["got": j.got, "size": j.size, "done": j.done]
            if let e = j.error { r["error"] = e }
            return r
        case "fetchChunk":
            guard let j = jobs[m["id"] as? String ?? ""] else { return fail("The download is gone. Try again.") }
            let from = min(max((m["offset"] as? Int) ?? 0, 0), j.data.count)
            let to = min(from + max((m["length"] as? Int) ?? 0, 0), j.data.count)
            return ["data": j.data.subdata(in: from..<to).base64EncodedString()]
        case "fetchDone":
            jobs[m["id"] as? String ?? ""] = nil
            return ["ok": true]
        default:
            return fail("This app can't do that.")
        }
    }

    private static func fail(_ why: String) -> [String: Any] { ["ok": false, "error": why] }

    private static func save(_ m: [String: Any]) async -> [String: Any] {
        let raw = (m["name"] as? String) ?? "canary.txt"
        let name = String(raw.map { $0.isLetter || $0.isNumber || ".-_".contains($0) ? $0 : "-" }.prefix(100))
        guard let data = Data(base64Encoded: (m["data"] as? String) ?? ""), let top = topController() else { return fail("The phone could not save it.") }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(name.isEmpty ? "canary.txt" : name)
        do { try data.write(to: url, options: .atomic) } catch { return fail("The phone could not write the file.") }
        let done: Bool = await withCheckedContinuation { cont in
            let sheet = UIActivityViewController(activityItems: [url], applicationActivities: nil)
            sheet.completionWithItemsHandler = { _, completed, _, _ in cont.resume(returning: completed) }
            if let pop = sheet.popoverPresentationController { // iPad
                pop.sourceView = top.view
                pop.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 1, height: 1)
                pop.permittedArrowDirections = []
            }
            top.present(sheet, animated: true)
        }
        return done ? ["ok": true, "where": ""] : ["ok": false, "cancelled": true]
    }

    private static func topController() -> UIViewController? {
        let window = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)
        var c = window?.rootViewController
        while let next = c?.presentedViewController { c = next }
        return c
    }

    /// Only CANary-style releases: a repo's latest-release record, and files attached to a release.
    nonisolated static func allowed(_ s: String) -> Bool {
        guard let u = URLComponents(string: s), u.scheme == "https", u.query == nil else { return false }
        let p = u.path
        if u.host == "api.github.com" { return p.range(of: #"^/repos/[\w.-]+/[\w.-]+/releases/latest$"#, options: .regularExpression) != nil }
        if u.host == "github.com" { return p.range(of: #"^/[\w.-]+/[\w.-]+/releases/download/[\w.+-]+/[\w.+-]+$"#, options: .regularExpression) != nil }
        return false
    }

    private static func fetchStart(_ s: String) -> [String: Any] {
        guard allowed(s), let url = URL(string: s) else { return fail("The app only downloads CANary releases from GitHub.") }
        let id = UUID().uuidString
        let job = Job()
        jobs[id] = job
        Task {
            do {
                var req = URLRequest(url: url, timeoutInterval: 30)
                req.setValue("Glovebox", forHTTPHeaderField: "User-Agent")
                if url.host == "api.github.com" { req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept") }
                let (bytes, resp) = try await URLSession.shared.bytes(for: req) // follows GitHub's redirect to its download host
                guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
                    throw NSError(domain: "canary", code: 0, userInfo: [NSLocalizedDescriptionKey: "GitHub answered \((resp as? HTTPURLResponse)?.statusCode ?? 0)."])
                }
                job.size = max(Int(resp.expectedContentLength), 0)
                var data = Data()
                data.reserveCapacity(job.size)
                var buf = [UInt8]()
                buf.reserveCapacity(65536)
                for try await b in bytes {
                    buf.append(b)
                    if buf.count == 65536 {
                        data.append(contentsOf: buf)
                        buf.removeAll(keepingCapacity: true)
                        job.got = data.count
                        if data.count > maxFetch { throw NSError(domain: "canary", code: 0, userInfo: [NSLocalizedDescriptionKey: "That file is too big to be CANary's firmware."]) }
                    }
                }
                data.append(contentsOf: buf)
                job.data = data
                job.got = data.count
                job.size = data.count
                job.done = true
            } catch {
                job.error = error.localizedDescription
            }
        }
        return ["id": id]
    }
}
