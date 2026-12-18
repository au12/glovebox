import Foundation
import UIKit

/// The Glovebox server's app routes (docs/apps.md) plus the upstream record API it shares with LubeLogger.
/// Everything authenticates with the phone's own token in the x-api-key header.
struct GloveboxClient {
    struct HttpError: LocalizedError {
        let code: Int
        let message: String
        var errorDescription: String? { message }
    }

    let base: String
    let token: String

    init(base: String, token: String) {
        self.base = Links.normalise(base)
        self.token = token
    }

    init(_ s: AppSettings = .shared) { self.init(base: s.server, token: s.token) }

    struct SignIn { let token: String; let userName: String }

    static var deviceName: String { UIDevice.current.name }

    func signIn(username: String, password: String) async throws -> SignIn {
        let body = try JSONSerialization.data(withJSONObject: ["username": username, "password": password, "device": Self.deviceName])
        let data = try await request("POST", "/api/app/signin", body: body, auth: false)
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any], json["ok"] as? Bool == true,
              let token = json["token"] as? String else {
            let msg = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String
            throw HttpError(code: 0, message: msg ?? "Sign-in failed")
        }
        return SignIn(token: token, userName: ((json["user"] as? [String: Any])?["name"] as? String) ?? "")
    }

    func signOut() async { _ = try? await request("POST", "/api/app/signout") }

    /// The offline bundle, or nil when nothing changed since `version`.
    func sync(version: String?) async throws -> Data? {
        let q = version.map { "?version=" + enc($0) } ?? ""
        let data = try await request("GET", "/api/app/sync" + q)
        if let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any], j["unchanged"] as? Bool == true { return nil }
        return data
    }

    func canary(vehicleId: Int) async throws -> Data { try await request("GET", "/api/app/canary?vehicleId=\(vehicleId)") }
    func guide() async throws -> Data { try await request("GET", "/api/app/guide") }

    func download(_ path: String, to target: URL) async throws {
        let (tmp, resp) = try await URLSession.shared.download(for: urlRequest("GET", path, auth: true))
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: "HTTP \(code) while downloading") }
        try? FileManager.default.removeItem(at: target)
        try FileManager.default.moveItem(at: tmp, to: target)
    }

    /// The address that opens a web page inside the app, signed in (send the token header with it).
    func webRequest(_ page: String) -> URLRequest {
        var r = URLRequest(url: URL(string: base + "/api/app/web?to=" + enc(page))!)
        r.setValue(token, forHTTPHeaderField: "x-api-key")
        return r
    }

    // MARK: records
    //
    // Added through /api/app, where a number is a number: upstream's API reads "41.07" with the server's
    // language, and a server set to German or French stored it as 4107. Numbers go as text written with a
    // decimal point, which /api/app also takes, so no floating-point tail can creep in on the way.
    // A server older than Glovebox 0.6 doesn't have /api/app's records (404) and gets upstream's API as before.

    func addOdometer(vehicleId: Int, odometer: Int, notes: String, tags: String, date: Date) async throws {
        try await add("odometer", vehicleId,
                      ["date": day(date), "odometer": odometer, "notes": notes, "tags": tagList(tags)],
                      "/api/vehicle/odometerrecords/add?vehicleId=\(vehicleId)",
                      ["date": day(date), "odometer": String(odometer), "notes": notes, "tags": tags])
    }

    func addFuel(vehicleId: Int, odometer: Int, fuel: Double, cost: Double, full: Bool, notes: String, date: Date) async throws {
        try await add("fuel", vehicleId,
                      ["date": day(date), "odometer": odometer, "fuelConsumed": num(fuel), "cost": num(cost),
                       "isFillToFull": full, "missedFuelUp": false, "notes": notes],
                      "/api/vehicle/gasrecords/add?vehicleId=\(vehicleId)",
                      ["date": day(date), "odometer": String(odometer), "fuelConsumed": num(fuel), "cost": num(cost),
                       "isFillToFull": full ? "true" : "false", "missedFuelUp": "false", "notes": notes])
    }

    func addService(vehicleId: Int, odometer: Int, description: String, cost: Double, notes: String, date: Date) async throws {
        try await add("service", vehicleId,
                      ["date": day(date), "odometer": odometer, "description": description, "cost": num(cost), "notes": notes],
                      "/api/vehicle/servicerecords/add?vehicleId=\(vehicleId)",
                      ["date": day(date), "odometer": String(odometer), "description": description, "cost": num(cost), "notes": notes])
    }

    func addNote(vehicleId: Int, description: String, text: String, tags: String) async throws {
        try await add("note", vehicleId,
                      ["description": description, "noteText": text, "tags": tagList(tags), "pinned": false],
                      "/api/vehicle/notes/add?vehicleId=\(vehicleId)",
                      ["description": description, "noteText": text, "tags": tags, "pinned": "false"])
    }

    private func add(_ kind: String, _ vehicleId: Int, _ typed: [String: Any], _ legacyPath: String, _ legacy: [String: String]) async throws {
        do {
            _ = try await request("POST", "/api/app/vehicles/\(vehicleId)/records/\(kind)", body: try JSONSerialization.data(withJSONObject: typed))
            return
        } catch let e as HttpError where e.code == 404 || e.code == 405 {
            // an older server: fall through to upstream's API
        }
        try await post(legacyPath, legacy)
    }

    /// "oil diy" → ["oil", "diy"]: /api/app takes tags as a list.
    func tagList(_ tags: String) -> [String] {
        var seen = Set<String>()
        return tags.split(separator: " ").map(String.init).filter { seen.insert($0).inserted }
    }

    private func post(_ path: String, _ fields: [String: String]) async throws {
        let data = try await request("POST", path, body: try JSONSerialization.data(withJSONObject: fields))
        if let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let ok = j["success"] as? Bool, !ok {
            throw HttpError(code: 400, message: (j["message"] as? String) ?? "The server refused it")
        }
    }

    // MARK: plumbing

    private func urlRequest(_ method: String, _ path: String, body: Data? = nil, auth: Bool) throws -> URLRequest {
        guard base.hasPrefix("http"), let url = URL(string: base + path) else {
            throw HttpError(code: 0, message: "The server address must start with http:// or https://")
        }
        var r = URLRequest(url: url, timeoutInterval: 30)
        r.httpMethod = method
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        r.setValue("true", forHTTPHeaderField: "culture-invariant")
        if auth { r.setValue(token.trimmingCharacters(in: .whitespaces), forHTTPHeaderField: "x-api-key") }
        if let body {
            r.httpBody = body
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        return r
    }

    private func request(_ method: String, _ path: String, body: Data? = nil, auth: Bool = true) async throws -> Data {
        let r = try urlRequest(method, path, body: body, auth: auth)
        let (data, resp) = try await NoRedirect.session.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if (300..<400).contains(code) { throw HttpError(code: 401, message: "Signed out on the server. Sign in again.") }
        guard (200..<300).contains(code) else {
            let msg = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String
            throw HttpError(code: code, message: msg ?? {
                switch code {
                case 401, 403: return "Signed out on the server. Sign in again."
                case 404: return "Not found on this server. Is it Glovebox 0.5 or later?"
                default: return "HTTP \(code)"
                }
            }())
        }
        if let first = data.first(where: { $0 > 0x20 }), first == UInt8(ascii: "<") {
            throw HttpError(code: 401, message: "Got a web page instead of data: sign in again.")
        }
        return data
    }

    func enc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s }
    func day(_ d: Date) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: d)
    }
    func num(_ v: Double) -> String {
        if v == v.rounded() { return String(Int64(v)) }
        var s = String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), v)
        while s.hasSuffix("0") { s.removeLast() }
        if s.hasSuffix(".") { s.removeLast() }
        return s
    }
}

/// A session that doesn't follow redirects: a redirect means the sign-in page, i.e. signed out.
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    static let session = URLSession(configuration: .default, delegate: NoRedirect(), delegateQueue: nil)
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}
