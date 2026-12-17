import XCTest

final class LinkCodecTests: XCTestCase {
    func testSplitsLikeTheDevice() {
        let payload = Data("GET\n/api/status\n\n\n".utf8)
        let pieces = LinkCodec.pieces(kind: "A", payload: payload, pieceSize: 10)
        XCTAssertEqual(pieces[0].first, 0x80)
        XCTAssertTrue(pieces.dropFirst().allSatisfy { $0.first == 0 })
        XCTAssertTrue(pieces.allSatisfy { $0.count <= 10 })
        XCTAssertEqual([UInt8](pieces[0]), [0x80, 0x41, 0, 0, 0, UInt8(payload.count), 0x47, 0x45, 0x54, 0x0A])
        XCTAssertEqual(pieces.reduce(0) { $0 + $1.count - 1 }, 5 + payload.count)
    }

    func testPutsPiecesBackTogether() {
        let body = Data((0..<35_000).map { UInt8($0 % 251) })
        let a = LinkCodec.Assembler()
        var got: (Character, Data)?
        for p in LinkCodec.pieces(kind: "H", payload: body, pieceSize: 244) { got = a.feed(p) ?? got }
        XCTAssertEqual(got?.0, "H")
        XCTAssertEqual(got?.1, body)
    }

    func testEmptyAndStrayPieces() {
        let a = LinkCodec.Assembler()
        XCTAssertNil(a.feed(Data([0, 1, 2, 3])))
        let m = a.feed(LinkCodec.pieces(kind: "p", payload: Data(), pieceSize: 20)[0])
        XCTAssertEqual(m?.0, "p")
        XCTAssertEqual(m?.1.count, 0)
        XCTAssertNil(a.feed(Data([0x80, 0x41, 0x7F, 0, 0, 0, 1, 2])))
    }

    func testReadsReplies() {
        let ok = LinkCodec.pairReply(Data("ok wican-1a2b\nVW Tiguan".utf8))
        XCTAssertTrue(ok.ok)
        XCTAssertEqual(ok.deviceId, "wican-1a2b")
        XCTAssertEqual(ok.name, "VW Tiguan")
        XCTAssertEqual(LinkCodec.pairReply(Data("no wrong pairing code".utf8)).reason, "wrong pairing code")
        let api = LinkCodec.apiReply(Data("200\napplication/json\n\n{\"a\":\"x\\ny\"}".utf8))
        XCTAssertEqual(api.status, 200)
        XCTAssertEqual(String(decoding: api.body, as: UTF8.self), "{\"a\":\"x\\ny\"}")
        let h = LinkCodec.httpRequest(Data("POST\nhttps://cars.example.com/api/canary/upload\nKEY\napplication/octet-stream\n\n\u{0}\n\u{1}".utf8))
        XCTAssertEqual(h.apiKey, "KEY")
        XCTAssertEqual([UInt8](h.body), [0, 10, 1])
        XCTAssertEqual(String(decoding: LinkCodec.httpReply(status: 201, serverTime: 1765000000, location: "/x\n", body: Data("ok".utf8)), as: UTF8.self),
                       "201\n1765000000\n/x\n\nok")
    }

    func testOnlyRelaysToTheSignedInServer() {
        let base = "https://cars.example.com/glovebox"
        XCTAssertTrue(LinkCodec.sameServer("https://cars.example.com/glovebox/api/canary/checkin", base: base))
        XCTAssertTrue(LinkCodec.sameServer("https://CARS.example.com:443/glovebox/api/canary/upload?x=1", base: base))
        XCTAssertFalse(LinkCodec.sameServer("http://cars.example.com/glovebox/api/canary/checkin", base: base))
        XCTAssertFalse(LinkCodec.sameServer("https://cars.example.com.evil.net/glovebox/api", base: base))
        XCTAssertFalse(LinkCodec.sameServer("https://cars.example.com:8443/glovebox/api", base: base))
        XCTAssertFalse(LinkCodec.sameServer("https://cars.example.com/other/api", base: base))
        XCTAssertFalse(LinkCodec.sameServer("https://cars.example.com/glovebox/../admin", base: base))
        XCTAssertFalse(LinkCodec.sameServer("https://user@cars.example.com/glovebox/api", base: base))
        XCTAssertFalse(LinkCodec.sameServer("not a url", base: base))
    }
}

final class GarageTests: XCTestCase {
    let sample = Data("""
    {"version":"3f2a","server":{"glovebox":"0.6.0","canary":true},
     "vehicles":[{"id":1,"year":2016,"make":"BMW","model":"435i","odometer":61234,"odometerUnit":"mi","canEdit":true,"canary":true,
       "canaryDevice":{"id":"wican-1a2b","name":"BMW 435i","linkCode":"482913","firmware":"0.3.0"},
       "due":[{"id":4,"description":"Oil change","urgency":"PastDue","dueDate":null,"dueOdometer":61000,"dueDays":0,"dueDistance":-234,"notes":""}],
       "notes":[{"id":2,"title":"Tyres","text":"Michelin PS4S","pinned":true,"files":[{"name":"receipt.pdf","url":"/documents/abc.pdf"},{"name":"x","url":"http://elsewhere/x"}]}],
       "documents":[]},
      {"id":2,"year":2018,"make":"Volkswagen","model":"Tiguan","canEdit":false,"canary":false,"due":[],"notes":[],"documents":[]}]}
    """.utf8)

    func testParsesTheGarage() throws {
        let g = try GarageParser.parse(sample)
        XCTAssertEqual(g.vehicles.count, 2)
        XCTAssertTrue(g.canaryOnServer)
        let bmw = g.vehicles[0]
        XCTAssertEqual(bmw.name, "2016 BMW 435i")
        XCTAssertEqual(bmw.canaryDevice?.linkCode, "482913")
        XCTAssertNil(g.vehicles[1].canaryDevice)
        XCTAssertEqual(bmw.due[0].urgency, .pastDue)
        XCTAssertEqual(bmw.due[0].dueOdometer, 61000)
        XCTAssertEqual(bmw.notes[0].files.count, 1) // only files on the server
        XCTAssertEqual(dueWords(bmw.due[0], unit: "mi"), "234 mi over")
    }

    func testReadsTheLinkCode() {
        XCTAssertEqual(Links.parse("glovebox://link?server=https%3A%2F%2Fcars.example.com%2F&token=0123456789abcdef0123456789abcdef"),
                       Links.Link(server: "https://cars.example.com", token: "0123456789abcdef0123456789abcdef"))
        XCTAssertNil(Links.parse("glovebox://link?server=javascript%3Aalert(1)&token=0123456789abcdef0123"))
        XCTAssertNil(Links.parse("glovebox://link?server=https%3A%2F%2Fa.example&token=short"))
        XCTAssertEqual(Links.normalise("cars.example.com/"), "https://cars.example.com")
    }
}
