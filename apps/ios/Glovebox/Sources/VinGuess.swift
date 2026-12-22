import Foundation

/// Which of someone's cars a VIN could be, from the VIN alone: its first letters say who made the car and its tenth
/// which model year it is (cars made for North America). Used the first time a CANary is in a car Glovebox hasn't seen
/// it in, so that a drive is never put on the wrong car because it happened to be the phone's.
///
/// The same as the Android app's `VinGuess.kt`; change both together.
enum VinGuess {
    struct Car: Equatable { let id: Int; let year: Int; let make: String }

    private static let makers: [(make: String, starts: [String])] = [
        ("bmw", ["WBA", "WBS", "WBY", "WBX", "WB1", "WB3", "WB4", "WB5", "4US", "5UX", "5YM", "5UJ", "3MW", "3MF", "X4X"]),
        ("mini", ["WMW", "WMZ"]),
        ("volkswagen", ["WVW", "WVG", "WV1", "WV2", "WV3", "1VW", "1V2", "2V4", "2V8", "3VW", "3VV", "9BW", "LFV", "LSV"]),
        ("audi", ["WAU", "WUA", "WA1", "TRU", "93U"]),
        ("skoda", ["TMB"]), ("seat", ["VSS"]), ("porsche", ["WP0", "WP1"]),
        ("mercedes", ["WDB", "WDC", "WDD", "WDF", "W1K", "W1N", "W1V", "W1W", "W1Y", "4JG", "55S", "8BM"]),
        ("toyota", ["JTD", "JTE", "JTK", "JTL", "JTM", "JTN", "JT2", "JT3", "JT4", "JT5", "JT6", "JT7", "JT8", "4T1", "4T3", "4T4", "5TB", "5TD", "5TE", "5TF", "5TY", "5YF", "2T1", "2T3", "3TM", "3TY", "7MU", "SB1", "VNK"]),
        ("lexus", ["JTH", "JTJ", "2T2", "58A"]),
        ("honda", ["JHM", "JHL", "1HG", "19X", "2HG", "2HK", "2HJ", "3CZ", "5FN", "5FP", "5J6", "7FA", "SHH", "SHS"]),
        ("acura", ["JH4", "19U", "5J8"]),
        ("ford", ["1FA", "1FB", "1FC", "1FD", "1FM", "1FT", "2FA", "2FM", "2FT", "3FA", "3FM", "3FT", "WF0", "NM0", "MAJ"]),
        ("lincoln", ["1LN", "2LM", "3LN", "5LM"]),
        ("chevrolet", ["1G1", "1GC", "1GN", "1GB", "2G1", "2GN", "3G1", "3GC", "3GN", "KL1", "KL7", "KL8"]),
        ("gmc", ["1GK", "1GT", "2GK", "2GT", "3GK", "3GT"]), ("cadillac", ["1G6", "1GY", "3GY"]), ("buick", ["1G4", "2G4", "5GA", "KL4", "LRB"]),
        ("nissan", ["JN1", "JN8", "1N4", "1N6", "3N1", "3N6", "3N8", "5N1", "KNM"]), ("infiniti", ["JNK", "JNR", "3PC", "5N3"]),
        ("hyundai", ["KMH", "KM8", "5NM", "5NP", "5NT", "3KP"]), ("kia", ["KNA", "KND", "5XX", "5XY", "3KM"]), ("genesis", ["KMT", "KMU"]),
        ("mazda", ["JM1", "JM3", "JM7", "1YV", "3MZ", "3MV", "3MY", "4F2", "4F4", "7MM"]),
        ("subaru", ["JF1", "JF2", "4S3", "4S4", "4S6"]), ("volvo", ["YV1", "YV4", "7JR", "7JD", "LYV", "LVY"]),
        ("jeep", ["1C4", "1J4", "1J8", "3C4", "ZAC"]), ("ram", ["1C6", "3C6", "3C7"]), ("dodge", ["1B3", "1C3", "1D7", "2B3", "2C3", "2D3", "3D7"]), ("chrysler", ["2C4", "2C8"]),
        ("tesla", ["5YJ", "7SA", "LRW", "XP7"]), ("mitsubishi", ["JA3", "JA4", "4A3", "4A4", "ML3"]), ("land rover", ["SAL"]), ("jaguar", ["SAJ", "SAD"]),
        ("fiat", ["ZFA", "3C3"]), ("alfa", ["ZAR", "ZAS"]), ("renault", ["VF1"]), ("peugeot", ["VF3"]), ("citroen", ["VF7"]), ("opel", ["W0L", "W0V"]),
    ]
    private static let letters = Array("ABCDEFGHJKLMNPRSTVWXY123456789")

    static func make(_ vin: String) -> String? {
        guard vin.count == 17 else { return nil }
        let start = String(vin.uppercased().prefix(3))
        return makers.first { $0.starts.contains(start) }?.make
    }

    /// The model year the tenth letter can stand for (it repeats every 30 years), newest first; empty when it says nothing.
    static func years(_ vin: String) -> [Int] {
        guard vin.count == 17, let i = letters.firstIndex(of: Array(vin.uppercased())[9]) else { return [] }
        return [2010 + i, 1980 + i]
    }

    /// The one car it can be; nil when it can be several, or none.
    static func match(_ vin: String, _ cars: [Car]) -> Car? {
        guard let make = make(vin) else { return nil }
        let same = cars.filter { car in
            let m = car.make.lowercased()
            return m.contains(make) || (!m.isEmpty && make.contains(m)) || (make == "volkswagen" && m == "vw")
        }
        let year = years(vin)
        let right = same.filter { year.contains($0.year) }
        return right.count == 1 ? right[0] : year.isEmpty && same.count == 1 ? same[0] : nil
    }
}
