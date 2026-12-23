import Foundation

/// Vehicle identification numbers, as far as a phone has to know them: tidying up what someone typed or the camera
/// read, telling a slip from a VIN, and the Code 39 bars on the label. What a VIN says about the car is the server's to
/// look up.
///
/// Plain Swift. The same as the Android app's `Vin.kt` and the server's `Helper/Vin.cs`; change them together.
enum Vin {
    static let length = 17
    private static let weights = [8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2]

    /// Capitals and digits only. An import label's barcode starts with an I that isn't part of the VIN.
    static func clean(_ text: String) -> String {
        let kept = text.uppercased().filter { ("A"..."Z").contains($0) || ("0"..."9").contains($0) }
        return kept.utf8.count == length + 1 && kept.hasPrefix("I") ? String(kept.dropFirst()) : kept
    }

    private static func digit(_ c: UInt8) -> Bool { c >= 48 && c <= 57 }
    private static func letter(_ c: UInt8) -> Bool { c >= 65 && c <= 90 }
    private static func allowed(_ c: UInt8) -> Bool { digit(c) || letter(c) && c != UInt8(ascii: "I") && c != UInt8(ascii: "O") && c != UInt8(ascii: "Q") }

    /// 17 characters that a VIN can have, and not the same few over and over.
    static func isFull(_ vin: String) -> Bool { vin.utf8.count == length && vin.utf8.allSatisfy(allowed) && Set(vin.utf8).count >= 5 }

    /// Whether the ninth character is right. North America (first character 1 to 5) and China (L) require it; elsewhere it says nothing: nil.
    static func checkDigit(_ vin: String) -> Bool? {
        let v = Array(vin.utf8)
        guard isFull(vin), (v[0] >= UInt8(ascii: "1") && v[0] <= UInt8(ascii: "5")) || v[0] == UInt8(ascii: "L") else { return nil }
        let sum = zip(v, weights).reduce(0) { $0 + value($1.0) * $1.1 }
        return v[8] == (sum % 11 == 10 ? UInt8(ascii: "X") : UInt8(48 + sum % 11))
    }

    private static func value(_ c: UInt8) -> Int {
        switch c {
        case 48...57: return Int(c) - 48
        case 65...72: return Int(c) - 65 + 1 // A to H
        case 74...82: return Int(c) - 74 + 1 // J to R
        default: return Int(c) - 83 + 2 // S to Z
        }
    }

    /// What to say while someone types. `warn`: something is wrong, not just unfinished.
    struct Said: Equatable { let text: String; let warn: Bool }

    /// Nil when there is nothing to say.
    static func whileTyping(_ vin: String) -> Said? {
        if vin.isEmpty { return nil }
        if hasStray(vin) { return Said(text: "A VIN has no I, O or Q: look for a 1 or a 0.", warn: true) }
        if vin.utf8.count < length { return Said(text: "\(vin.utf8.count) of 17 characters. Cars from before 1981 have shorter ones.", warn: false) }
        if vin.utf8.count > length { return Said(text: "That's \(vin.utf8.count) characters; a VIN has 17.", warn: true) }
        if checkDigit(vin) == false { return Said(text: "Something is off: the VIN's own check digit doesn't fit. Compare it with the car once more.", warn: true) }
        return nil
    }

    /// It has a character that no VIN has.
    static func hasStray(_ vin: String) -> Bool { !vin.utf8.allSatisfy(allowed) }

    /// The VIN in what a barcode or QR code says; nil when there is none. Such a code may hold more than the VIN.
    static func scanned(_ text: String) -> String? {
        // the runs of capitals and digits in it; one of 18 that starts with an I is an import label's
        let runs = text.uppercased().split { !(("A"..."Z").contains($0) || ("0"..."9").contains($0)) }.map(String.init)
        return runs.map { $0.utf8.count == length + 1 && $0.hasPrefix("I") ? String($0.dropFirst()) : $0 }
            .first { isFull($0) && $0.utf8.contains(where: digit) && $0.utf8.contains(where: letter) }
    }

    // MARK: the label

    /// Code 39: nine elements a character, bar and gap in turn, 1 for a wide one. The server's table.
    private static let characters = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ*")
    private static let patterns = ("000110100 100100001 001100001 101100000 000110001 100110000 001110000 000100101 100100100 001100100 " +
        "100001001 001001001 101001000 000011001 100011000 001011000 000001101 100001100 001001100 000011100 " +
        "100000011 001000011 101000010 000010011 100010010 001010010 000000111 100000110 001000110 000010110 " +
        "110000001 011000001 111000000 010010001 110010000 011010000 010010100").split(separator: " ").map(String.init)

    /// The barcode that says `text`: bars and gaps in turn, beginning and ending with a bar; true for the wide ones.
    static func elements(_ text: String) -> [Bool] {
        var out: [Bool] = []
        for (n, c) in "*\(text)*".enumerated() {
            if n > 0 { out.append(false) } // the gap between two characters
            if let i = characters.firstIndex(of: c) { out += patterns[i].map { $0 == "1" } }
        }
        return out
    }

    /// How many pixels a narrow and a wide element get on `room` pixels: whole ones, so every bar has sharp edges.
    static func widths(_ elements: [Bool], room: Int) -> (narrow: Int, wide: Int) {
        let wide = elements.filter { $0 }.count
        func total(_ n: Int) -> Int { (elements.count - wide) * n + wide * ((n * 5 + 1) / 2) }
        var narrow = 1
        while total(narrow + 1) <= room { narrow += 1 }
        return (narrow, (narrow * 5 + 1) / 2)
    }
}
