import XCTest

/// When the iPhone reads the car through a dongle that is always on, and when it leaves it alone.
final class DongleWatchTests: XCTestCase {
    private typealias W = DongleWatch
    private let off = EngineNow(state: 5), running = EngineNow(state: 3, driving: true)

    /// Runs a watch from `t` for `s` seconds with what `see` says, and gives the first time it reads and leaves.
    private func run(_ w: inout W, from t: Double, for s: Double, _ see: (Double) -> W.Seen) -> (read: Double?, left: (at: Double, pause: Double)?) {
        var read: Double?, now = t
        while now < t + s {
            var x = see(now)
            x.now = now
            switch w.next(x) {
            case .read: read = read ?? now; now += 0.3
            case let .listen(n): now += n
            case let .leave(p): return (read, (now, p))
            }
        }
        return (read, nil)
    }

    func testAParkedCarIsNeverSpokenTo() {
        var w = W(), t = 10_000.0, connected = 0.0
        w.connected(t)
        for i in 0..<20 {
            let from = t
            let r = run(&w, from: t, for: 3600) { _ in W.Seen(now: 0, voltage: 12.5) }
            XCTAssertNil(r.read, "read a parked car")
            guard let left = r.left else { return XCTFail("stayed for an hour") }
            XCTAssertLessThan(left.at - from, i == 0 ? 190 : 10)
            connected += left.at - from
            w.ended(left.at)
            t = left.at + left.pause
            w.connected(t)
        }
        XCTAssertLessThan(connected, 400, "and the phone hardly stays connected")
        XCTAssertGreaterThan(t - 10_000, 2.5 * 3600)
    }

    func testAChargingBatteryStartsIt() {
        var w = W()
        w.connected(1000)
        // sits down, starts the engine a minute and a half later
        let r = run(&w, from: 1000, for: 150) { t in W.Seen(now: 0, voltage: t < 1090 ? 12.4 : 14.1, engine: t < 1093 ? EngineNow() : running) }
        XCTAssertEqual(1092, try XCTUnwrap(r.read), accuracy: 5)
        XCTAssertNil(r.left)
        XCTAssertTrue(w.reading)
    }

    func testAnAutomationStartsItAtOnceAndTheEndIsNoticed() {
        var w = W()
        w.connected(1000)
        let r = run(&w, from: 1000, for: 5) { _ in W.Seen(now: 0, inCar: true, voltage: 12.4) }
        XCTAssertEqual(1000, r.read)
        XCTAssertTrue(w.wake)
        _ = run(&w, from: 1005, for: 600) { _ in W.Seen(now: 0, voltage: 14.0, engine: running) }
        XCTAssertTrue(w.reading)
        // parked: it stops asking within a minute, and doesn't start again on what is left of the alternator's charge
        let end = run(&w, from: 1605, for: 600) { t in W.Seen(now: 0, voltage: t < 1650 ? 13.3 : 12.7, engine: off) }
        XCTAssertLessThan(try XCTUnwrap(end.left).at, 1605 + 60)
        XCTAssertFalse(w.reading)
    }

    func testDrivesAreSentBeforeItLetsGo() {
        var w = W()
        w.connected(1000)
        _ = run(&w, from: 1000, for: 100) { _ in W.Seen(now: 0, inCar: true, voltage: 14.0, engine: running) }
        let end = run(&w, from: 1100, for: 600) { t in W.Seen(now: 0, voltage: 12.8, engine: off, sending: t < 1200) }
        XCTAssertEqual(1200, try XCTUnwrap(end.left).at, accuracy: 5)
        w.ended(1200)
        w.connected(1260)
        let stuck = run(&w, from: 1260, for: 900) { _ in W.Seen(now: 0, voltage: 12.8, sending: true) }
        XCTAssertLessThan(try XCTUnwrap(stuck.left).at, 1260 + 190, "but not for ever")
    }

    func testNotByItselfWhenThatIsOff() {
        var w = W()
        w.byItself = false
        w.connected(1000)
        let r = run(&w, from: 1000, for: 600) { _ in W.Seen(now: 0, voltage: 14.2) }
        XCTAssertNil(r.read)
        XCTAssertNotNil(r.left)
        w.connected(2000)
        XCTAssertEqual(2000, run(&w, from: 2000, for: 5) { _ in W.Seen(now: 0, looking: true, voltage: 12.4) }.read, "opening the pages reads the car anyway")
    }

    func testACarThatNeverAnswersIsGivenUp() {
        var w = W()
        w.connected(1000)
        let r = run(&w, from: 1000, for: 3600) { _ in W.Seen(now: 0, voltage: 13.6, engine: off) } // on a charger
        XCTAssertEqual(1000, r.read)
        XCTAssertLessThan(try XCTUnwrap(r.left).at, 1000 + 240)
    }
}
