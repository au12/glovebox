import Foundation

/// The app's short diary, always on: when it connected, what it copied and delivered, what went wrong. A few hundred
/// lines, so that what happened on yesterday's drive can still be looked up without debug mode.
final class EventLog: ObservableObject {
    static let shared = EventLog()
    private static let maxLines = 400

    /// Oldest first.
    @Published private(set) var lines: [String] = []
    private let file = Files.activity
    private let queue = DispatchQueue(label: "com.au12.glovebox.activity", qos: .utility)
    private let stamp: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "MM-dd HH:mm:ss"
        return f
    }()

    private init() {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return }
        let all = text.split(separator: "\n").map(String.init)
        lines = Array(all.suffix(Self.maxLines))
        if all.count > 2 * Self.maxLines { try? Data((lines.joined(separator: "\n") + "\n").utf8).write(to: file) }
    }

    static func log(_ text: String) { shared.add(text) }

    private func add(_ text: String) {
        let line = stamp.string(from: Date()) + "  " + text.replacingOccurrences(of: "\n", with: " ")
        Trace.log("app", text)
        DispatchQueue.main.async {
            self.lines.append(line)
            if self.lines.count > Self.maxLines { self.lines.removeFirst(self.lines.count - Self.maxLines) }
        }
        queue.async { [file] in
            let data = Data((line + "\n").utf8)
            if let h = try? FileHandle(forWritingTo: file) {
                h.seekToEndOfFile()
                h.write(data)
                try? h.close()
            } else {
                try? data.write(to: file)
            }
        }
    }

    func clear() {
        lines = []
        queue.async { [file] in try? FileManager.default.removeItem(at: file) }
    }
}
