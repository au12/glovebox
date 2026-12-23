import XCTest

/// The same tests as the Android app's `VinTest.kt`.
final class VinTests: XCTestCase {
    func testTidiesWhatWasTyped() {
        XCTAssertEqual("1HGCM82633A004352", Vin.clean(" 1hgcm8-2633a 004352\n"))
        XCTAssertEqual("WBA4B3C57GG000001", Vin.clean("IWBA4B3C57GG000001"), "an import label's barcode")
        XCTAssertEqual("", Vin.clean("é–"))
    }

    func testKnowsAVinWhenItSeesOne() {
        XCTAssertTrue(Vin.isFull("3VV2B7AX5JM012345"))
        for bad in ["", "3VV2B7AX5JM01234", "3VV2B7AX5JM0123456", "3VV2B7AX5JM01234O", "11111111111111111", "3VV2B7AX5JM0123é5"] { XCTAssertFalse(Vin.isFull(bad), bad) }
        XCTAssertEqual(true, Vin.checkDigit("1HGCM82633A004352"))
        XCTAssertEqual(false, Vin.checkDigit("1HGCM82633A004353"))
        XCTAssertEqual(true, Vin.checkDigit("1M8GDM9AXKP042788"), "an X for ten")
        XCTAssertNil(Vin.checkDigit("WBA4B3C57GG000001"), "Europe doesn't use it")
    }

    func testSaysWhatIsMissingWhileTyping() {
        XCTAssertNil(Vin.whileTyping(""))
        XCTAssertEqual(false, Vin.whileTyping("3VV2B7")?.warn)
        XCTAssertEqual(true, Vin.whileTyping("3VV2B7")?.text.hasPrefix("6 of 17"))
        XCTAssertEqual(true, Vin.whileTyping("3VV2O7")?.warn)
        XCTAssertEqual(true, Vin.whileTyping("1HGCM82633A004353")?.warn)
        XCTAssertNil(Vin.whileTyping("1HGCM82633A004352"))
    }

    func testFindsTheVinInACode() {
        XCTAssertEqual("1HGCM82633A004352", Vin.scanned("1HGCM82633A004352"))
        XCTAssertEqual("WBA4B3C57GG000001", Vin.scanned("IWBA4B3C57GG000001"))
        XCTAssertEqual("1HGCM82633A004352", Vin.scanned("https://example.com/v?vin=1HGCM82633A004352&x=1"))
        XCTAssertEqual("1HGCM82633A004352", Vin.scanned("VIN:1HGCM82633A004352;COLOR:NH-603P"))
        XCTAssertNil(Vin.scanned("5N0 937 087 A"), "the part number beside it")
        XCTAssertNil(Vin.scanned("12345678901234567"), "17 digits are a serial number")
        XCTAssertNil(Vin.scanned(""))
    }

    /// Reads the bars back the way a scanner does: nine elements at a time, three of them wide.
    func testTheBarsSayTheVin() {
        let vin = "3VV2B7AX5JM012345", e = Vin.elements(vin)
        XCTAssertEqual(19 * 9 + 18, e.count, "19 characters and the gaps between them")
        let each = (0..<19).map { n in (0..<9).map { e[n * 10 + $0] } }
        XCTAssertTrue(each.allSatisfy { $0.filter { $0 }.count == 3 })
        let known: [Character: String] = ["*": "010010100", "3": "101100000", "V": "011000001", "J": "000011100", "0": "000110100"]
        for (n, c) in "*\(vin)*".enumerated() { if let k = known[c] { XCTAssertEqual(k, each[n].map { $0 ? "1" : "0" }.joined(), String(c)) } }
        XCTAssertEqual([3, 8], [Vin.widths(e, room: 912).narrow, Vin.widths(e, room: 912).wide], "whole pixels")
        XCTAssertEqual([2, 5], [Vin.widths(e, room: 700).narrow, Vin.widths(e, room: 700).wide])
        XCTAssertEqual([1, 3], [Vin.widths(e, room: 10).narrow, Vin.widths(e, room: 10).wide], "never nothing")
    }
}
