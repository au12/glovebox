import Foundation
#if canImport(MachO)
import MachO
#endif

/// Puts the crash report iOS hands over (MetricKit's JSON: numbers only) into words: what happened, and the stack of
/// the thread it happened on, with the names of the functions where they can be known. Plain Swift, tested.
///
/// The names come from the app itself: the next start runs the same build, and its symbols are left in
/// (`STRIP_INSTALLED_PRODUCT` in project.yml). Swift's names are in their long form; `swift demangle` reads them.
enum CrashText {
    private static let frames = 80

    /// `build` and `system`: what is running now. A crash of another build, or on another iOS, gets no names from it.
    static func text(_ payload: [String: Any], build: String, system: String, name: (_ binary: String, _ offset: UInt) -> String?) -> String {
        var b: [String] = []
        for (kind, key) in [("Crash", "crashDiagnostics"), ("Hang", "hangDiagnostics")] {
            guard let d = (payload[key] as? [[String: Any]])?.last else { continue }
            let m = d["diagnosticMetaData"] as? [String: Any] ?? [:]
            func say(_ k: String) -> String { m[k].map { "\($0)" } ?? "" }
            var head = "\(kind) of Glovebox \(say("appVersion")) (build \(say("appBuildVersion"))) on \(say("osVersion")), \(say("deviceType"))"
            for (label, k) in [("type", "exceptionType"), ("code", "exceptionCode"), ("signal", "signal"), ("lasting", "hangDuration")] where !say(k).isEmpty { head += ", \(label) \(say(k))" }
            b.append(head)
            if !say("terminationReason").isEmpty { b.append("ended because: \(say("terminationReason"))") }
            if let why = m["exceptionReason"] as? [String: Any] { b.append("said: \(why["exceptionName"] ?? "") \(why["composedMessage"] ?? "")") }
            if !say("virtualMemoryRegionInfo").isEmpty { b.append("memory: \(say("virtualMemoryRegionInfo").replacingOccurrences(of: "\n", with: " ").prefix(300))") }
            let sameBuild = say("appBuildVersion") == build, sameSystem = systemBuild(say("osVersion")) == systemBuild(system)
            let stacks = (d["callStackTree"] as? [String: Any])?["callStacks"] as? [[String: Any]] ?? []
            guard let stack = stacks.first(where: { ($0["threadAttributed"] as? Bool) == true }) ?? stacks.first else { b.append("no stack was recorded\n"); continue }
            var next = stack["callStackRootFrames"] as? [[String: Any]]
            var n = 0
            // a hang is a tree of what was seen: the way seen most often
            while n < frames, let f = next?.max(by: { count($0) < count($1) }) {
                let binary = f["binaryName"] as? String ?? "?", offset = (f["offsetIntoBinaryTextSegment"] as? NSNumber)?.uintValue ?? 0
                let known = (binary == "Glovebox" ? sameBuild : sameSystem) && offset < 1 << 32 ? name(binary, offset) : nil
                b.append("  #\(n < 10 ? "0" : "")\(n) \(binary) 0x\(String(offset, radix: 16))\(known.map { " \($0)" } ?? "")")
                next = f["subFrames"] as? [[String: Any]]
                n += 1
            }
            b.append("")
        }
        return b.joined(separator: "\n")
    }

    private static func count(_ f: [String: Any]) -> Int { (f["sampleCount"] as? NSNumber)?.intValue ?? 0 }

    /// "22C152", from "iPhone OS 18.2 (22C152)" and "Version 18.2 (Build 22C152)" alike.
    static func systemBuild(_ s: String) -> String {
        guard let from = s.lastIndex(of: "("), let to = s.lastIndex(of: ")"), from < to else { return s }
        return String(s[s.index(after: from)..<to].split(separator: " ").last ?? "")
    }
}

/// The names of the functions in this app and in what it uses, by where they are.
struct Symbols {
    #if canImport(MachO)
    private let images: [String: UInt]

    init() {
        var found: [String: UInt] = [:]
        for i in 0..<_dyld_image_count() {
            guard let path = _dyld_get_image_name(i), let header = _dyld_get_image_header(i) else { continue }
            let file = (String(cString: path) as NSString).lastPathComponent
            if found[file] == nil { found[file] = UInt(bitPattern: header) }
        }
        images = found
    }

    /// The nearest function before `offset` in `binary`, and how far into it that is.
    func name(_ binary: String, _ offset: UInt) -> String? {
        guard let base = images[binary], let at = UnsafeRawPointer(bitPattern: base &+ offset) else { return nil }
        var info = Dl_info()
        guard dladdr(at, &info) != 0, UInt(bitPattern: info.dli_fbase) == base, let symbol = info.dli_sname, let start = info.dli_saddr else { return nil }
        return "\(String(cString: symbol))+\(base &+ offset &- UInt(bitPattern: start))"
    }
    #else
    func name(_ binary: String, _ offset: UInt) -> String? { nil }
    #endif
}
