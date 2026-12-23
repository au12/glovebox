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
        XCTAssertEqual(bmw.notes[0].files.count, 2) // the stored file and the web link
        XCTAssertTrue(bmw.notes[0].files[1].isLink)
        XCTAssertEqual(Due.headline(bmw.due[0], unit: "mi"), "Overdue by 234 mi")
        XCTAssertFalse(g.full)
    }

    func testReadsWhatA08ServerAddsForCanary() throws {
        let text = String(decoding: sample, as: UTF8.self)
            .replacingOccurrences(of: "\"vehicles\":[", with: "\"account\":{\"name\":\"root\",\"permissions\":[\"View\",\"Edit\"],\"owner\":true,\"admin\":true},\"vehicles\":[")
            .replacingOccurrences(of: "\"firmware\":\"0.3.0\"}", with: "\"firmware\":\"0.4.0\",\"seenAt\":1766246400,\"vin\":\"WBA4B3C55GG123456\",\"odometer\":61234,\"odometerAt\":1766246000,\"recordsOdometer\":false}")
        let g = try GarageParser.parse(Data(text.utf8))
        XCTAssertTrue(g.account.owner)
        XCTAssertTrue(g.account.admin)
        XCTAssertEqual(g.vehicles[0].canaryDevice?.seenAt, 1766246400)
        XCTAssertEqual(g.vehicles[0].canaryDevice?.vin, "WBA4B3C55GG123456")
        XCTAssertEqual(g.vehicles[0].canaryDevice?.odometer, 61234)
        XCTAssertEqual(g.vehicles[0].canaryDevice?.odometerAt, 1766246000)
        XCTAssertEqual(g.vehicles[0].canaryDevice?.recordsOdometer, false)
        let older = try GarageParser.parse(sample)
        XCTAssertFalse(older.account.owner)
        XCTAssertEqual(older.vehicles[0].canaryDevice?.seenAt, 0)
        XCTAssertEqual(older.vehicles[0].canaryDevice?.vin, "")
        XCTAssertEqual(older.vehicles[0].canaryDevice?.odometer, 0)
        XCTAssertEqual(older.vehicles[0].canaryDevice?.recordsOdometer, true)
    }

    func testReadsWhatA014ServerKnowsAboutTheCars() throws {
        let text = String(decoding: sample, as: UTF8.self)
            .replacingOccurrences(of: #""canary":true},"#, with: #""canary":true,"canaryByVin":true},"#)
            .replacingOccurrences(of: #"{"id":1,"#, with: #"{"id":1,"vin":"WBA4B3C57GG000001","#)
            .replacingOccurrences(of: #""vehicles":["#, with: #"""
            "newCars":[{"id":3,"vin":"1FTFW1E51NFA00001","name":"2022 Ford F-150","year":2022,"make":"Ford","model":"F-150","fuelType":"Gasoline","details":"3.5L V6","device":"canary-1a7b","deviceName":"CANary","since":1766246400,"seenAt":1766250000,"drives":2,"near":{"id":2,"name":"2018 Volkswagen Tiguan"}},{"id":0}],
            "canaries":[{"device":"canary-1a7b","linkCode":"271828","name":"CANary","firmware":"0.10.0","vehicleId":0,"newCar":3,"vin":"1FTFW1E51NFA00001","seenAt":1766250000,"unsure":false,
              "stays":[{"vehicleId":0,"car":"2022 Ford F-150","vin":"1FTFW1E51NFA00001","from":1766246400,"to":0,"how":"new","by":""},{"vehicleId":1,"car":"2016 BMW 435i","from":1760000000,"to":1766246400,"how":"person","by":"adam"}]},{"device":""}],
            "canaryPhones":[{"phone":"iPhone 3c4","driver":"Sarah"},{"phone":"","driver":"x"}],"vehicles":[
            """#)
        let g = try GarageParser.parse(Data(text.utf8))
        XCTAssertTrue(g.canaryByVin)
        XCTAssertEqual("WBA4B3C57GG000001", g.vehicle(1)?.vin)
        XCTAssertEqual(1, g.byVin("wba4b3c57gg000001")?.id)
        XCTAssertNil(g.byVin(""))
        XCTAssertEqual(1, g.newCars.count)
        XCTAssertEqual(["3", "2022 Ford F-150", "2", "2"], g.newCars.first.map { ["\($0.id)", $0.title, "\($0.drives)", "\($0.nearId)"] })
        XCTAssertEqual(1, g.canaries.count)
        XCTAssertEqual(["not in the garage", "put there by adam"], g.canary("canary-1a7b")?.stays.map(\.said))
        XCTAssertEqual(["iPhone 3c4": "Sarah"], g.canaryPhones)
        // the code to pair with: by its id, or by the name it has over Bluetooth
        XCTAssertEqual("271828", g.codeFor(device: "canary-1a7b", name: "", mine: 1))
        XCTAssertEqual("271828", g.codeFor(device: "", name: "CANary-1A7B", mine: 1))
        XCTAssertEqual("482913", g.codeFor(device: "", name: "CANary-1a2b", mine: 0))
        XCTAssertNil(g.codeFor(device: "", name: "CANary-9999", mine: 1), "one Glovebox doesn't know gets no other one's code")
        XCTAssertEqual("482913", g.codeFor(device: "", name: "CANary", mine: 1), "a name that says nothing")
        XCTAssertNil(g.codeFor(device: "", name: "CANary", mine: 0))
        let older = try GarageParser.parse(sample)
        XCTAssertFalse(older.canaryByVin)
        XCTAssertTrue(older.newCars.isEmpty && older.canaries.isEmpty)
        XCTAssertEqual("", older.vehicle(1)?.vin)
    }

    func testReadsTheLinkCode() {
        XCTAssertEqual(Links.parse("glovebox://link?server=https%3A%2F%2Fcars.example.com%2F&token=0123456789abcdef0123456789abcdef"),
                       Links.Link(server: "https://cars.example.com", token: "0123456789abcdef0123456789abcdef"))
        XCTAssertNil(Links.parse("glovebox://link?server=javascript%3Aalert(1)&token=0123456789abcdef0123"))
        XCTAssertNil(Links.parse("glovebox://link?server=https%3A%2F%2Fa.example&token=short"))
        XCTAssertEqual(Links.normalise("cars.example.com/"), "https://cars.example.com")
    }
}


final class DueTests: XCTestCase {
    private func day(_ iso: String) -> Date { Due.date(iso)! }

    private func item(_ d: String, _ s: DueStatus, date: String? = nil, odo: Int? = nil, days: Int = 0, dist: Int = 0, est: Int? = nil) -> GDue {
        GDue(id: 1, description: d, urgency: s == .overdue ? .pastDue : s == .urgent ? .veryUrgent : s == .soon ? .urgent : .notUrgent,
             dueDate: date, dueOdometer: odo, dueDays: days, dueDistance: dist, notes: "", status: s, estimatedDays: est)
    }

    private func car(_ due: [GDue]) -> GVehicle {
        GVehicle(id: 1, year: 2018, make: "VW", model: "Tiguan", plate: "", image: nil, odometer: 51500, odometerUnit: "mi", usesHours: false,
                 canEdit: true, canary: false, canaryDevice: nil, due: due, notes: [], documents: [])
    }

    /// The bug that started this: the garage showed the most urgent kind of reminder, not the one due soonest.
    func testSoonestFirstWhateverItIsDueBy() {
        let v = car([
            item("Tires", .ok, odo: 55000, dist: 3500, est: 140),
            item("Wipers", .ok, date: "2027-02-01", days: 45, est: 45),
            item("Oil", .info, odo: 52300, dist: 800, est: 32),
            item("Inspection", .overdue, date: "2026-12-15", days: -3, est: -3),
            item("Coolant", .soon, odo: 51560, dist: 60, est: 2),
        ]).today(day("2026-12-18"))
        XCTAssertEqual(v.due.map(\.description), ["Inspection", "Coolant", "Oil", "Wipers", "Tires"])
    }

    func testCountsFromTodayAfterAnOldSync() {
        let d = Due.live(item("Wipers", .soon, date: "2026-12-15", days: 5, est: 5), odometer: 51500, today: day("2026-12-18"))
        XCTAssertEqual(d.dueDays, -3)
        XCTAssertEqual(d.status, .overdue)
        XCTAssertEqual(Due.headline(d, unit: "mi"), "Overdue by 3 days")
        let today = Due.live(item("Plates", .soon, date: "2026-12-18", days: 1), odometer: 0, today: day("2026-12-18"))
        XCTAssertEqual(Due.headline(today, unit: "mi"), "Due today")
        let ahead = Due.live(item("Oil", .ok, odo: 52300, dist: 1200, est: 48), odometer: 51500, today: day("2026-12-18"))
        XCTAssertEqual(Due.headline(ahead, unit: "mi"), "Due in 800 mi")
        XCTAssertEqual(Due.pace(ahead), "about 7 weeks at your pace")
    }

    func testWords() {
        XCTAssertEqual(Due.inDays(1), "tomorrow")
        XCTAssertEqual(Due.inDays(21), "in 3 weeks")
        XCTAssertEqual(Due.inDays(913), "in 2.5 years")
        XCTAssertEqual(Due.span(16), "2 weeks")
        XCTAssertNil(Due.parseDate("2026-02-30"))
        XCTAssertNil(Due.parseDate("12/01/2026"))
    }
}

/// Service goals (0.9): the same cases as the server's tools/goal-regression and the Android GoalsTest.
final class GoalsTests: XCTestCase {
    private func item(_ id: Int, _ name: String, _ urgency: Urgency, est: Int?, days: Int = 0, dist: Int = 0, date: String? = "2027-01-01", odo: Int? = 50000,
                      goal: String? = nil, parent: Int? = nil, kind: String = "service") -> GDue {
        GDue(id: id, description: name, urgency: urgency, dueDate: date, dueOdometer: odo, dueDays: days, dueDistance: dist, notes: "",
             status: urgency == .pastDue ? .overdue : urgency == .veryUrgent ? .urgent : urgency == .urgent ? .soon : .ok, estimatedDays: est,
             recurring: true, goalId: goal, goalKind: kind, goalParentId: parent)
    }
    private func sorted(_ items: [GDue]) -> [GDue] { items.sorted { a, b in a.sortKey != b.sortKey ? a.sortKey < b.sortKey : a.description < b.description } }

    func testLinesFoldIntoTheirJobUnlessTheyComeUpSooner() {
        let rows = Goals.nest(sorted([
            item(1, "Oil change", .urgent, est: 10, goal: "g1"),
            item(2, "Oil filter", .urgent, est: 10, goal: "g1", parent: 1),
            item(3, "Tire rotation", .pastDue, est: -5, goal: "g1", parent: 1),
            item(4, "Engine air filter", .notUrgent, est: 400, goal: "g1", parent: 1),
            item(5, "Cabin filter", .notUrgent, est: 35, goal: "g1", parent: 1),
            item(6, "Wipers", .notUrgent, est: 20),
        ]))
        XCTAssertEqual(rows.map(\.id), [3, 1, 6])
        let job = rows.first { $0.id == 1 }!
        XCTAssertEqual(job.nestedLines.map(\.id), [2, 5, 4])
        XCTAssertEqual(Set(job.goalLines.map(\.due.id)), [2, 3, 4, 5])
        let with = Dictionary(uniqueKeysWithValues: job.goalLines.map { ($0.due.id, $0.dueWith) })
        XCTAssertTrue(with[2]! && with[3]! && with[5]!)
        XCTAssertFalse(with[4]!)
        XCTAssertEqual(rows.first { $0.id == 3 }!.goalName, "Oil change")
    }

    func testAGoalWithoutItsJobDoesNothing() {
        let rows = Goals.nest(sorted([item(2, "Oil filter", .urgent, est: 10, goal: "g1", parent: 1), item(3, "Tires", .urgent, est: 10, goal: "g1", parent: 1)]))
        XCTAssertEqual(rows.map(\.id), [2, 3])
    }

    func testDueTogetherByDistanceOrDateAlone() {
        let job = item(1, "Inspection", .notUrgent, est: nil, dist: 3000, date: nil)
        XCTAssertTrue(Goals.together(job, item(2, "Belts", .notUrgent, est: nil, dist: 3900, date: nil)))
        XCTAssertFalse(Goals.together(job, item(3, "Plugs", .notUrgent, est: nil, dist: 4100, date: nil)))
        let dateJob = item(4, "Inspection", .notUrgent, est: nil, days: 100, odo: nil)
        XCTAssertFalse(Goals.together(dateJob, item(5, "Horn", .notUrgent, est: nil, days: 131, odo: nil)))
    }

    func testNotesAndSuggestions() {
        XCTAssertEqual(Goals.note(kind: "service", done: ["Oil filter"], notDone: ["Cabin filter"]), "Done: Oil filter\nNot done (still due): Cabin filter")
        XCTAssertEqual(Goals.note(kind: "inspection", done: ["Lights"], notDone: ["Horn"]), "Passed: Lights\nFailed (still due): Horn")
        XCTAssertEqual(Goals.withNote(" Synthetic ", "Done: Oil filter"), "Synthetic\n\nDone: Oil filter")
        let recent = ["oil change", "Bumper"], catalog = ["Oil change", "Oil filter", "Engine air filter", "Tire rotation"]
        XCTAssertEqual(Goals.suggestions(recent: recent, catalog: catalog, typed: "", limit: 3), ["oil change", "Bumper", "Oil filter"])
        XCTAssertEqual(Goals.suggestions(recent: recent, catalog: catalog, typed: "filter"), ["Oil filter", "Engine air filter"])
        XCTAssertEqual(Goals.suggestions(recent: recent, catalog: catalog, typed: "oil"), ["oil change", "Oil filter"])
        XCTAssertEqual(Goals.suggestions(recent: recent, catalog: catalog, typed: "Oil change"), [])
    }

    func testTheSyncCarriesGoalsNamesAndRecentDescriptions() throws {
        let json = """
        {"version":"x","server":{},"account":{"name":"a"},"serviceNames":["Oil change"," Spark plugs ","oil change",""],
         "vehicles":[{"id":1,"recentDescriptions":["Oil change"],"due":[
           {"id":10,"description":"Oil change","urgency":"Urgent","status":"soon","goalId":"g1","goalKind":"service"},
           {"id":11,"description":"Oil filter","urgency":"Urgent","status":"soon","goalId":"g1","goalKind":"service","goalParentId":10},
           {"id":12,"description":"Wipers","urgency":"NotUrgent","status":"ok","goalId":null,"goalParentId":null}]}]}
        """
        let g = try GarageParser.parse(Data(json.utf8))
        XCTAssertEqual(g.serviceNames, ["Oil change", "Spark plugs"])
        let v = g.vehicles[0]
        XCTAssertEqual(v.recentDescriptions, ["Oil change"])
        XCTAssertTrue(v.due[0].isGoalParent)
        XCTAssertEqual(v.due[1].goalParentId, 10)
        XCTAssertEqual(v.rows.map(\.id), [10, 12])
    }

    func testTheOutboxKeepsTheLinesToMoveOn() {
        let item = OutboxItem(id: 5, kind: "service", vehicleId: 1, body: ["description": "Oil change"], reminderId: 10, alsoDone: [11, 12])
        let back = OutboxItem.parse(OutboxItem.write([item]))
        XCTAssertEqual(back.first?.alsoDone, [11, 12])
        let old = OutboxItem.parse(Data(#"[{"v":2,"id":1,"kind":"service","vehicleId":1,"body":{},"error":"","attachments":[],"reminderId":3}]"#.utf8))
        XCTAssertEqual(old.first?.alsoDone, [])
    }
}

final class MarkdownTests: XCTestCase {
    func testBlocks() {
        let b = Markdown.parse("# Tires\n\n- [x] rotated\n- [ ] balanced\n1. first\n\n| Axle | Size |\n|---|---|\n| Front | 225/40R19 |\n\n---\n> quoted")
        XCTAssertEqual(b[0], .heading(1, [.text("Tires")]))
        XCTAssertEqual(b[1], .item(0, false, 0, true, [.text("rotated")]))
        XCTAssertEqual(b[2], .item(0, false, 0, false, [.text("balanced")]))
        XCTAssertEqual(b[3], .item(0, true, 1, nil, [.text("first")]))
        if case .table(let h, let rows) = b[4] { XCTAssertEqual(h.count, 2); XCTAssertEqual(rows[0][1], [.text("225/40R19")]) } else { XCTFail("no table") }
        XCTAssertEqual(b[5], .rule)
    }

    func testInline() {
        let i = Markdown.inline("**bold** *it* ~~gone~~ `code` [web](https://example.com) a_b_c")
        XCTAssertEqual(i[0], .bold([.text("bold")]))
        XCTAssertEqual(i[2], .italic([.text("it")]))
        XCTAssertEqual(i[4], .strike([.text("gone")]))
        XCTAssertEqual(i[6], .code("code"))
        XCTAssertEqual(i[8], .link([.text("web")], "https://example.com"))
        XCTAssertEqual(i[9], .text(" a_b_c"))
        XCTAssertEqual(Markdown.inline("***both***"), [.bold([.italic([.text("both")])])])
        XCTAssertEqual(Markdown.inline("[x](javascript:alert(1))"), [.text("[x](javascript:alert(1))")])
        XCTAssertEqual(Markdown.plain("# Tires\n- **rotated** and *balanced*"), "Tires rotated and balanced")
    }
}

final class RecordsTests: XCTestCase {
    func testNumbers() {
        XCTAssertEqual(Numbers.parse("41,07", decimalComma: false), 41.07)
        XCTAssertEqual(Numbers.parse("1,250", decimalComma: false), 1250)
        XCTAssertEqual(Numbers.parse("1,250", decimalComma: true), 1.25)
        XCTAssertEqual(Numbers.parse("1.234,5"), 1234.5)
        XCTAssertNil(Numbers.parse("12.3.4"))
        XCTAssertNil(Numbers.parse("4-2"))
        XCTAssertEqual(Numbers.whole("61,207"), 61207)
        XCTAssertEqual(Numbers.plain(12.5), "12.5")
    }

    func testFileNames() {
        XCTAssertEqual(DocumentNames.displayName("Insurance card", "/documents/3f1e_card.pdf"), "Insurance card.pdf")
        XCTAssertEqual(DocumentNames.displayName("a/b", "/documents/x.jpg"), "a_b.jpg")
        XCTAssertEqual(DocumentNames.cacheName("/documents/abc_tires.jpg"), "abc_tires.jpg")
        XCTAssertNotEqual(DocumentNames.cacheName("/documents/réçu 1.pdf"), DocumentNames.cacheName("/documents/réçu 2.pdf"))
        XCTAssertEqual(DocumentNames.kindOf("/documents/a.PDF?x=1"), "pdf")
        XCTAssertFalse(DocumentNames.plausible(Data("<!DOCTYPE html>".utf8), size: 15, url: "/documents/a.pdf"))
        XCTAssertTrue(DocumentNames.plausible(Data("%PDF-1.7".utf8), size: 8, url: "/documents/a.pdf"))
    }

    /// What Glovebox 0.5 and 0.6 left on the phone still goes to the server after the update.
    func testReadsAnOlderOutbox() {
        let old = Data("""
        [{"id":5,"kind":"fuel","vehicleId":2,"fields":{"date":"2026-12-02","odometer":"61207","fuel":"11.5","cost":"41.07","full":"true","notes":"x"}},
         {"id":6,"kind":"note","vehicleId":2,"fields":{"description":"Trouble codes cleared","text":"P0300","tags":"canary"}},
         {"id":7,"kind":"","vehicleId":2,"fields":{}}]
        """.utf8)
        let items = OutboxItem.parse(old)
        XCTAssertEqual(items.count, 2)
        XCTAssertEqual(GarageParser.int(items[0].body["odometer"]), 61207)
        XCTAssertEqual(GarageParser.dbl(items[0].body["cost"]), 41.07)
        XCTAssertEqual(items[1].body["noteText"] as? String, "P0300")
        let back = OutboxItem.parse(OutboxItem.write(items))
        XCTAssertEqual(back.map(\.id), items.map(\.id))
    }
}

/// Throws random and half-broken input at everything the app reads from outside, as the Android app's FuzzTest
/// does. FUZZ_SECONDS sets how long (5 by default); a failure prints the seed, and FUZZ_SEED replays it.
final class FuzzTests: XCTestCase {
    private var seconds: Double { Double(ProcessInfo.processInfo.environment["FUZZ_SECONDS"] ?? "") ?? 5 }

    private struct Rng: RandomNumberGenerator {
        var state: UInt64
        mutating func next() -> UInt64 { state &+= 0x9E3779B97F4A7C15; var z = state; z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9; z = (z ^ (z >> 27)) &* 0x94D049BB133111EB; return z ^ (z >> 31) }
    }

    private let pieces = ["*", "**", "***", "_", "__", "~~", "`", "```", "[", "]", "(", ")", "![", "<", ">", "&", "&amp;", "&#x1F697;", "&#99999999;",
        "#", "## ", "- ", "- [ ] ", "- [x] ", "1. ", "> ", "|", "|---|", "\n", "\n\n", "    ", "\t", "\\", "https://example.com/a", "javascript:x", "<br>",
        "<https://x.y>", "word", " ", "é", "🚗", "\u{0}", "\r", "\u{202E}", "---", "===", "x", "a_b", "[t](https://e.com)", "](", "e\u{301}"]

    private func soup(_ r: inout Rng, _ max: Int) -> String {
        var s = ""
        for _ in 0..<Int.random(in: 0..<max, using: &r) {
            switch Int.random(in: 0..<10, using: &r) {
            case 0: if let u = Unicode.Scalar(UInt32.random(in: 0x20..<0x2FFFF, using: &r)) { s.unicodeScalars.append(u) }
            case 1: s += String(repeating: pieces.randomElement(using: &r)!, count: Int.random(in: 1..<40, using: &r))
            default: s += pieces.randomElement(using: &r)!
            }
        }
        return s
    }

    private func value(_ r: inout Rng, _ depth: Int) -> Any {
        switch Int.random(in: 0..<(depth > 3 ? 6 : 9), using: &r) {
        case 0: return NSNull()
        case 1: return Bool.random(using: &r)
        case 2: return [0, -1, 1, Int(Int32.max), Int(Int32.min), Int.random(in: -1_000_000...1_000_000, using: &r)].randomElement(using: &r)!
        case 3: return [0.5, -1e308, 1e308, 3.14159, -0.0].randomElement(using: &r)!
        case 4: return ["", "2026-12-01", "9999-99-99", "/documents/a.pdf", "https://x.y/z", "//evil", "NaN", "1e999", "-5", "PastDue", "overdue", "Both"].randomElement(using: &r)!
        case 5: return soup(&r, 4)
        case 6: return (0..<Int.random(in: 0..<4, using: &r)).map { _ in value(&r, depth + 1) }
        default:
            var o: [String: Any] = [:]
            for _ in 0..<Int.random(in: 0..<5, using: &r) { o[["id", "url", "name", "files", "due", "text", "x"].randomElement(using: &r)!] = value(&r, depth + 1) }
            return o
        }
    }

    private func mutate(_ r: inout Rng, _ node: Any, _ depth: Int = 0) -> Any {
        if Int.random(in: 0..<14, using: &r) == 0 { return value(&r, depth) }
        if let o = node as? [String: Any] {
            var out: [String: Any] = [:]
            for (k, v) in o where Int.random(in: 0..<25, using: &r) != 0 { out[k] = mutate(&r, v, depth + 1) }
            return out
        }
        if let a = node as? [Any] { return a.map { mutate(&r, $0, depth + 1) } }
        return node
    }

    private let realSync = """
    {"version":"3f2a","server":{"glovebox":"0.7.0","canary":true,"locale":"en-US","currency":"$"},
     "account":{"name":"adam","permissions":["View","Edit"],"sections":["service","fuel"],"hideCosts":false},
     "vehicles":[{"id":1,"year":2016,"make":"BMW","model":"435i","plate":"ABC","identifier":"ABC","image":"/images/a.jpg","odometer":103017,"odometerDate":"2026-12-10",
       "odometerUnit":"mi","dailyDistance":31.5,"usesHours":false,"electric":false,"canEdit":true,"canDelete":false,"canary":true,
       "canaryDevice":{"id":"w","name":"n","linkCode":"482913","firmware":"0.3.0"},
       "due":[{"id":4,"description":"Oil","urgency":"Urgent","status":"soon","dueDate":null,"dueOdometer":105005,"dueDays":0,"dueDistance":1988,
               "estimatedDays":63,"progress":0.8,"headsUpMark":0.9,"headsUpDistance":1000,"headsUpDays":30,"recurring":true,"muted":false,"notes":"","tags":["a"]}],
       "notes":[{"id":7,"title":"T","text":"# x","pinned":true,"tags":[],"files":[{"name":"t.jpg","url":"/documents/t.jpg","kind":"image"}]}],
       "documents":[{"kind":"service","recordId":12,"date":"2026-11-03","odometer":102400,"description":"B","files":[{"name":"i.pdf","url":"/documents/i.pdf","kind":"pdf"}]}],
       "history":[{"kind":"service","id":12,"date":"2026-11-03","odometer":102400,"description":"B","cost":412.5,"files":1}],
       "counts":{"service":12},"stats":{"fuelEconomy":"24.6","fuelEconomyUnit":"mpg","costTotal":5123.4},
       "fillUps":[{"tripId":"t1","date":"2026-12-01","odometer":61000,"from":12,"to":96}],
       "recalls":[{"campaign":"26V1","component":"Brakes","summary":"s","remedy":"r","date":"2026-01-01","parkIt":false}]}]}
    """

    private func fuzz(_ name: String, _ share: Double, _ body: (inout Rng) throws -> String) rethrows {
        let fixed = ProcessInfo.processInfo.environment["FUZZ_SEED"].flatMap(UInt64.init)
        let until = Date().addingTimeInterval(seconds * share)
        var seed = fixed ?? UInt64(Date().timeIntervalSince1970 * 1000)
        var runs = 0
        repeat {
            var r = Rng(state: seed)
            let input = try body(&r)
            if Thread.current.threadDictionary["fuzzFailed"] != nil { XCTFail("\(name) failed with seed \(seed) (replay with FUZZ_SEED=\(seed)); input: \(input.prefix(600))"); return }
            runs += 1
            seed &+= 1
        } while fixed == nil && Date() < until
        print("fuzz \(name): \(runs) runs")
    }

    /// JSON for a mutated tree; JSONSerialization traps on anything that isn't JSON, so that is checked first.
    private func json(_ v: Any) -> Data { JSONSerialization.isValidJSONObject(v) ? ((try? JSONSerialization.data(withJSONObject: v)) ?? Data()) : Data() }

    private func check(_ ok: Bool) { if !ok { Thread.current.threadDictionary["fuzzFailed"] = true } }

    func testEverything() throws {
        let base = try JSONSerialization.jsonObject(with: Data(realSync.utf8))
        let today = Due.date("2026-12-18")!
        fuzz("sync", 0.3) { r in
            let data: Data
            switch Int.random(in: 0..<5, using: &r) {
            case 0: data = Data(soup(&r, 30).utf8)
            case 1:
                let cut = Int.random(in: 0..<realSync.count, using: &r)
                data = Data((String(realSync.prefix(cut)) + soup(&r, 3) + String(realSync.dropFirst(cut))).utf8)
            default: data = json(mutate(&r, base))
            }
            guard let g = try? GarageParser.parse(data) else { return String(decoding: data, as: UTF8.self) }
            let t = g.today(today)
            _ = t.attention()
            for v in t.vehicles {
                _ = (v.name, v.unit, v.plateText, v.pressing, v.documentCount)
                check(zip(v.due, v.due.dropFirst()).allSatisfy { $0.sortKey <= $1.sortKey })
                for d in v.due {
                    _ = (Due.headline(d, unit: v.unit), Due.short(d, unit: v.unit), Due.target(d, unit: v.unit), Due.pace(d), Due.headsUp(d, unit: v.unit))
                    if let p = d.progress { check((0...1).contains(p)) }
                }
                for f in v.documents.flatMap(\.files) + v.notes.flatMap(\.files) {
                    check((f.url.hasPrefix("/") && !f.url.hasPrefix("//")) || f.isLink)
                    _ = (f.title, f.type, f.cacheName)
                }
                if let i = v.image { check(i.hasPrefix("/") && !i.hasPrefix("//")) }
                _ = Due.monthDay(v.odometerDate)
                _ = t.money(v.stats.costTotal)
            }
            return String(decoding: data, as: UTF8.self)
        }
        fuzz("markdown", 0.3) { r in
            let text = Int.random(in: 0..<20, using: &r) == 0 ? String(repeating: soup(&r, 4), count: Int.random(in: 1..<1500, using: &r)) : soup(&r, 120)
            let start = Date()
            let blocks = Markdown.parse(text)
            _ = Markdown.plain(text)
            check(Date().timeIntervalSince(start) < 3)
            func inl(_ n: [MdInline]) {
                for x in n {
                    switch x {
                    case .link(let c, let u): check(Markdown.safeUrl(u) == u); inl(c)
                    case .image(_, let u): check(Markdown.safeUrl(u) == u)
                    case .bold(let c), .italic(let c), .strike(let c): inl(c)
                    default: break
                    }
                }
            }
            func walk(_ bs: [MdBlock]) {
                for b in bs {
                    switch b {
                    case .heading(let l, let t): check((1...6).contains(l)); inl(t)
                    case .paragraph(let t): inl(t)
                    case .item(let indent, _, _, _, let t): check((0...6).contains(indent)); inl(t)
                    case .quote(let inner): walk(inner)
                    case .table(let h, let rows): check(rows.allSatisfy { $0.count == h.count })
                    default: break
                    }
                }
            }
            walk(blocks)
            let plain = text.filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
            if !plain.isEmpty && plain.count <= Markdown.maxInput && !plain.lowercased().hasPrefix("http") { check(Markdown.parse(plain) == [.paragraph([.text(plain)])]) }
            return text
        }
        fuzz("files", 0.15) { r in
            let url = ["/documents/", "/images/", "https://e.com/", "", "//", "/"].randomElement(using: &r)! + soup(&r, 6) + ["", ".pdf", ".JPG", ".", "..", "?a=.pdf", "#x"].randomElement(using: &r)!
            let name = soup(&r, 5)
            let cache = DocumentNames.cacheName(url)
            check(!cache.isEmpty && cache.count <= 130 && cache.allSatisfy { ($0.isASCII && ($0.isLetter || $0.isNumber)) || "._-".contains($0) } && cache != "." && cache != "..")
            let shown = DocumentNames.displayName(name, url)
            check(!shown.trimmingCharacters(in: .whitespaces).isEmpty && !shown.unicodeScalars.contains(where: { "/\\:*?\"<>|".unicodeScalars.contains($0) }) && shown.count <= 110)
            let ext = DocumentNames.extension_(url)
            if !ext.isEmpty { check(shown.utf8.suffix(ext.utf8.count + 1).elementsEqual(("." + ext).utf8)) } // some scripts have marks that join the dot
            _ = DocumentNames.plausible(Data(soup(&r, 8).utf8), size: 10, url: url)
            return name + " | " + url
        }
        fuzz("numbers and outbox", 0.25) { r in
            let text = String((0..<Int.random(in: 0..<14, using: &r)).map { _ in Array("0123456789,.-' \u{00A0}e+x").randomElement(using: &r)! })
            if let v = Numbers.parse(text, decimalComma: true) { check(v.isFinite) }
            if let v = Numbers.parse(text, decimalComma: false) { check(v.isFinite) }
            if let w = Numbers.whole(text) { check(w >= 0) }
            let n = Double.random(in: -1e9...1e9, using: &r)
            if let back = Numbers.parse(Numbers.plain(n), decimalComma: Bool.random(using: &r)) { check(abs(back - n) < 1e-5) } else { check(false) }
            _ = Money.format(n, locale: ["en-US", "de-DE", "", "xx", "!!"].randomElement(using: &r)!, symbol: ["$", "€", "", "¤"].randomElement(using: &r)!)
            let sample = OutboxItem(id: 1, kind: "fuel", vehicleId: 2, body: ["date": "2026-12-01", "odometer": 5], attachments: [.init(name: "a", path: "/x")], reminderId: 3)
            let data = Bool.random(using: &r) ? Data(soup(&r, 20).utf8)
                : json([mutate(&r, (try? JSONSerialization.jsonObject(with: OutboxItem.write([sample]))) ?? [])])
            let items = OutboxItem.parse(data)
            items.forEach { check($0.vehicleId > 0 && !$0.kind.isEmpty); _ = $0.summary }
            check(OutboxItem.parse(OutboxItem.write(items)).map(\.id) == items.map(\.id))
            return text
        }
    }
}
