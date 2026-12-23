import Foundation
import UIKit

/// The Glovebox server's app routes (docs/apps.md) plus the upstream record API it shares with LubeLogger.
/// Everything authenticates with the phone's own token in the x-api-key header.
struct GloveboxClient {
    struct HttpError: LocalizedError {
        let code: Int
        let message: String
        /// The whole answer, for anything more the server said (such as `code` and `canEnable` from a CANary setup).
        var body: Data = Data()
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
    /// What a CANary device needs to send this car's drives here (Glovebox 0.7.1+): the car, its unit and, on a server with a login, a new key.
    func canarySetup(vehicleId: Int) async throws -> Data { try await request("POST", "/api/app/canary/setup?vehicleId=\(vehicleId)", body: Data("{}".utf8)) }
    /// The server's side of a car's CANary (Glovebox 0.8+): switched on or not, when it last heard from the device, its key.
    func canaryStatus(vehicleId: Int) async throws -> Data { try await request("GET", "/api/app/canary/status?vehicleId=\(vehicleId)") }
    /// Switches CANary on for the whole server (Glovebox 0.8+; the owner account only).
    func canaryEnable() async throws -> Data { try await request("POST", "/api/app/canary/enable", body: Data("{}".utf8)) }
    /// Which of this account's cars a VIN belongs to (Glovebox 0.8+).
    func canaryVehicle(vin: String) async throws -> Data { try await request("GET", "/api/app/canary/vehicle?vin=\(enc(vin))") }

    // MARK: VINs, and which car a CANary is in (Glovebox 0.14)

    /// What a VIN says about a car: year, make, model, fuel, a line of details, and a car in the garage that has it.
    func vin(_ vin: String) async throws -> [String: Any] { Json.object(try await request("GET", "/api/app/vin/\(enc(vin))")) ?? [:] }
    func setVin(_ vehicleId: Int, _ vin: String) async throws { _ = try await request("PUT", "/api/app/vehicles/\(vehicleId)/vin", body: try json(["vin": vin])) }
    /// Adds a vehicle; "newCar" names a car CANary found, whose drives then join it. Returns its number.
    func addVehicle(_ car: [String: Any]) async throws -> Int { Json.int((Json.object(try await request("POST", "/api/app/vehicles", body: try json(car))) ?? [:])["id"]) }
    /// "It's one of my cars": the new car's drives join `vehicleId`, which gets the VIN.
    func claimCar(_ newCar: Int, vehicleId: Int) async throws { _ = try await request("POST", "/api/app/canary/cars/\(newCar)/claim", body: try json(["vehicleId": vehicleId])) }
    /// "Not my car": what was kept of it goes, and nothing more is kept.
    func dismissCar(_ newCar: Int) async throws { _ = try await request("POST", "/api/app/canary/cars/\(newCar)/dismiss", body: Data("{}".utf8)) }
    /// This CANary is in that car, whatever Glovebox thinks.
    func canaryPut(_ device: String, vehicleId: Int) async throws { _ = try await request("POST", "/api/app/canary/devices/\(enc(device))/car", body: try json(["vehicleId": vehicleId])) }
    /// The name the drives with a phone get in the mileage log. Returns the one that counts now.
    func namePhone(_ phone: String, driver: String) async throws -> String { Json.str((Json.object(try await request("POST", "/api/app/canary/phones", body: try json(["phone": phone, "driver": driver]))) ?? [:])["driver"]) }

    func meta() async throws -> Data { try await request("GET", "/api/app/meta") }
    func records(vehicleId: Int, kind: String) async throws -> Data { try await request("GET", "/api/app/vehicles/\(vehicleId)/records/\(enc(kind))") }

    /// Downloads a file the server keeps (/documents/…, /images/…). It gets its name only once all of it has arrived and it
    /// isn't a web page sent in its place, so there is never half a document, or a sign-in page, under a document's name.
    func download(_ path: String, to target: URL) async throws {
        guard path.hasPrefix("/"), !path.hasPrefix("//") else { throw HttpError(code: 0, message: "Not a file on the Glovebox server") }
        var r = try urlRequest("GET", path, auth: true)
        r.timeoutInterval = 120
        r.setValue("*/*", forHTTPHeaderField: "Accept")
        let (tmp, resp) = try await NoRedirect.session.download(for: r)
        defer { try? FileManager.default.removeItem(at: tmp) }
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if (300..<400).contains(code) || code == 401 || code == 403 { throw HttpError(code: 401, message: "Signed out on the server. Sign in again.") }
        if code == 404 { throw HttpError(code: 404, message: "The server no longer has this file.") }
        guard (200..<300).contains(code) else { throw HttpError(code: code, message: "The server answered \(code) for this file.") }
        let size = (try? FileManager.default.attributesOfItem(atPath: tmp.path)[.size] as? Int) ?? 0
        let expected = resp.expectedContentLength
        if expected >= 0 && Int64(size) != expected { throw HttpError(code: 0, message: "The download stopped early. Try again.") }
        let head = (try? FileHandle(forReadingFrom: tmp).readData(ofLength: 1024)) ?? Data()
        guard DocumentNames.plausible(head, size: size, url: path) else {
            throw HttpError(code: size == 0 ? 0 : 401, message: size == 0 ? "The server sent an empty file." : "The server sent a web page instead of the file. Sign in again.")
        }
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: target)
        try FileManager.default.moveItem(at: tmp, to: target)
    }

    /// Stores files on the server (photos of receipts, PDFs) and returns what to put in a record's "files".
    func upload(_ files: [(name: String, url: URL)]) async throws -> [GFile] {
        if files.isEmpty { return [] }
        let boundary = "glovebox" + UUID().uuidString.replacingOccurrences(of: "-", with: "")
        var body = Data()
        for f in files {
            let safe = String(f.name.map { $0 == "\"" || $0 == "\\" || $0.isNewline ? "_" : $0 })
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"documents\"; filename=\"\(safe.isEmpty ? "file" : safe)\"\r\nContent-Type: application/octet-stream\r\n\r\n".utf8))
            body.append(try Data(contentsOf: f.url))
            body.append(Data("\r\n".utf8))
        }
        body.append(Data("--\(boundary)--\r\n".utf8))
        var r = try urlRequest("POST", "/api/app/files", auth: true)
        r.timeoutInterval = 120
        r.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        let (data, resp) = try await NoRedirect.session.upload(for: r, from: body)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        guard (200..<300).contains(code) else {
            throw HttpError(code: code, message: (json?["error"] as? String) ?? {
                switch code {
                case 300..<400, 401, 403: return "This phone isn't allowed to add files."
                case 404: return "This server can't take files from the app. Is it Glovebox 0.6 or later?"
                case 413: return "The file is too big for the server."
                default: return "HTTP \(code)"
                }
            }())
        }
        let stored = GarageParser.files(json?["files"])
        if stored.count != files.count { throw HttpError(code: 0, message: "The server kept \(stored.count) of \(files.count) files.") }
        return stored
    }

    /// The address that opens a web page inside the app, signed in (send the token header with it).
    func webRequest(_ page: String) -> URLRequest {
        var r = URLRequest(url: URL(string: base + "/api/app/web?to=" + enc(page))!)
        r.setValue(token, forHTTPHeaderField: "x-api-key")
        return r
    }

    // MARK: records
    //
    // Added and changed through /api/app, where a number is a number: upstream's API reads "41.07" with the server's
    // language, and a server set to German or French stored it as 4107. A server older than Glovebox 0.6 doesn't have
    // /api/app's records (404); it gets upstream's API for the four kinds the app could add then.

    /// Adds a record of any kind.
    func addRecord(vehicleId: Int, kind: String, body: [String: Any]) async throws {
        do {
            _ = try await request("POST", "/api/app/vehicles/\(vehicleId)/records/\(enc(kind))", body: try json(body))
        } catch let e as HttpError where e.code == 404 || e.code == 405 {
            guard let legacy = legacy(kind, vehicleId, body) else { throw HttpError(code: e.code, message: "This server is too old for that. Update Glovebox to 0.6 or later.") }
            try await post(legacy.0, legacy.1)
        }
    }

    /// Changes a record: only the fields in `body` change.
    func updateRecord(vehicleId: Int, kind: String, id: Int, body: [String: Any]) async throws {
        _ = try await request("PUT", "/api/app/vehicles/\(vehicleId)/records/\(enc(kind))/\(id)", body: try json(body))
    }

    func deleteRecord(vehicleId: Int, kind: String, id: Int) async throws {
        _ = try await request("DELETE", "/api/app/vehicles/\(vehicleId)/records/\(enc(kind))/\(id)")
    }

    /// Moves a repeating reminder on to its next interval, counted from the work that was just logged.
    func reminderDone(vehicleId: Int, id: Int, date: String?, odometer: Int?) async throws {
        var body: [String: Any] = [:]
        if let date, !date.isEmpty { body["date"] = date }
        if let odometer, odometer > 0 { body["odometer"] = odometer }
        _ = try await request("POST", "/api/app/vehicles/\(vehicleId)/reminders/\(id)/done", body: try json(body))
    }

    /// JSONSerialization stops the app outright on anything that isn't JSON, so the body is checked first.
    private func json(_ body: [String: Any]) throws -> Data {
        guard JSONSerialization.isValidJSONObject(body) else { throw HttpError(code: 0, message: "Something in this record can't be sent. Check the numbers.") }
        return try JSONSerialization.data(withJSONObject: body)
    }

    /// The same record for upstream's API, which reads every value as text. Nil for kinds it can't add.
    private func legacy(_ kind: String, _ vehicleId: Int, _ b: [String: Any]) -> (String, [String: String])? {
        func s(_ k: String) -> String { GarageParser.str(b[k]) }
        func n(_ k: String) -> String { num(GarageParser.dbl(b[k]) ?? 0) }
        let tags = GarageParser.strings(b["tags"]).joined(separator: " ")
        let odo = String(GarageParser.int(b["odometer"]))
        switch kind {
        case "odometer": return ("/api/vehicle/odometerrecords/add?vehicleId=\(vehicleId)", ["date": s("date"), "odometer": odo, "notes": s("notes"), "tags": tags])
        case "fuel": return ("/api/vehicle/gasrecords/add?vehicleId=\(vehicleId)", ["date": s("date"), "odometer": odo, "fuelConsumed": n("fuelConsumed"), "cost": n("cost"),
                                                                                    "isFillToFull": GarageParser.bool(b["isFillToFull"]) ? "true" : "false", "missedFuelUp": GarageParser.bool(b["missedFuelUp"]) ? "true" : "false", "notes": s("notes")])
        case "service": return ("/api/vehicle/servicerecords/add?vehicleId=\(vehicleId)", ["date": s("date"), "odometer": odo, "description": s("description"), "cost": n("cost"), "notes": s("notes")])
        case "note": return ("/api/vehicle/notes/add?vehicleId=\(vehicleId)", ["description": s("description"), "noteText": s("noteText"), "tags": tags, "pinned": GarageParser.bool(b["pinned"]) ? "true" : "false"])
        default: return nil
        }
    }

    /// "oil diy" → ["oil", "diy"]: /api/app takes tags as a list.
    func tagList(_ tags: String) -> [String] {
        var seen = Set<String>()
        return tags.split(separator: " ").map(String.init).filter { seen.insert($0).inserted }
    }

    private func post(_ path: String, _ fields: [String: String]) async throws {
        let data = try await request("POST", path, body: try json(fields))
        if let j = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let ok = j["success"] as? Bool, !ok {
            throw HttpError(code: 400, message: (j["message"] as? String) ?? "The server refused it")
        }
    }

    // MARK: plumbing

    func urlRequest(_ method: String, _ path: String, body: Data? = nil, auth: Bool) throws -> URLRequest {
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

    /// With debug mode on, each request gets a number the server's own record shows too.
    private static func numbered(_ r: inout URLRequest) -> String {
        guard Trace.on else { return "" }
        let id = "i-" + String(format: "%06x", Int.random(in: 0..<(1 << 24)))
        r.setValue(id, forHTTPHeaderField: "X-Request-Id")
        return id
    }

    private func request(_ method: String, _ path: String, body: Data? = nil, auth: Bool = true) async throws -> Data {
        var r = try urlRequest(method, path, body: body, auth: auth)
        let id = Self.numbered(&r), started = Date()
        func ms() -> Int { Int(Date().timeIntervalSince(started) * 1000) }
        do {
            let data = try await answer(r)
            Trace.log("http", "id=\(id) \(method) \(path) -> ok, \(data.count) B in \(ms()) ms")
            return data
        } catch {
            Trace.log("http", "id=\(id) \(method) \(path) -> \((error as? HttpError)?.code ?? 0) \(error.localizedDescription) in \(ms()) ms")
            throw error
        }
    }

    private func answer(_ r: URLRequest) async throws -> Data {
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
            }(), body: data.prefix(4000))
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

extension GloveboxClient: GloveboxServer {
    /// One request, whatever comes of it: the answer's status and body, or 0 and why when the server couldn't be
    /// reached. Being sent to the sign-in page means this phone's sign-in no longer works (401). Any other web page or
    /// redirect is somebody else's: a hotel's Wi-Fi, a proxy.
    func send(_ method: String, _ path: String, contentType: String? = nil, body: Data? = nil) async -> ServerAnswer {
        let started = Date()
        var id = ""
        let a: ServerAnswer
        do {
            var r = try urlRequest(method, path, auth: true)
            r.timeoutInterval = 90 // the last piece of a drive is answered once the server has unpacked and analysed it
            id = Self.numbered(&r)
            if let body, method != "GET" {
                r.httpBody = body
                r.setValue(contentType ?? "application/octet-stream", forHTTPHeaderField: "Content-Type")
            }
            let (data, resp) = try await NoRedirect.session.data(for: r)
            let h = resp as? HTTPURLResponse
            let code = h?.statusCode ?? 0
            let toSignIn = (300..<400).contains(code) && (h?.value(forHTTPHeaderField: "Location") ?? "").lowercased().contains("/login")
            a = toSignIn ? ServerAnswer(401, "") : ServerAnswer(code, data)
        } catch {
            a = ServerAnswer(0, error.localizedDescription)
        }
        Trace.log("http", "id=\(id) \(method) \(path) out=\(body?.count ?? 0) -> \(a.status) in \(Int(Date().timeIntervalSince(started) * 1000)) ms \(String(decoding: a.body.prefix(300), as: UTF8.self))")
        return a
    }
}

/// A session that doesn't follow redirects: a redirect means the sign-in page, i.e. signed out.
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    static let session = URLSession(configuration: .default, delegate: NoRedirect(), delegateQueue: nil)
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}
