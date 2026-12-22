using System.IO.Compression;
using System.Text.Json;
using CarCareTracker.Canary;

// Self-test for the CANary analysis code. Exits non-zero when anything disagrees with the device.
int checks = 0, failures = 0;
void Check(bool ok, string what)
{
    checks++;
    if (!ok)
    {
        failures++;
        Console.WriteLine($"  FAIL {what}");
    }
}

string dir = Path.Combine(AppContext.BaseDirectory, "fixtures");

// 1. The expression language: every vector the firmware passes, this must pass too.
{
    using var doc = JsonDocument.Parse(File.ReadAllText(Path.Combine(dir, "expr_vectors.json")));
    var names = doc.RootElement.GetProperty("vars").EnumerateArray().Select(x => x.GetString()!).ToList();
    foreach (var c in doc.RootElement.GetProperty("cases").EnumerateArray())
    {
        string source = c.GetProperty("expr").GetString()!;
        var vars = names.Select(_ => double.NaN).ToArray();
        foreach (var v in c.GetProperty("vars").EnumerateObject())
        {
            vars[names.IndexOf(v.Name)] = v.Value.ValueKind == JsonValueKind.Null ? double.NaN : v.Value.GetDouble();
        }
        var expr = CanaryExpr.Compile(source, n => names.IndexOf(n), out string error);
        bool wantError = c.TryGetProperty("error", out var e) && e.ValueKind == JsonValueKind.True;
        if (wantError)
        {
            Check(expr == null, $"'{source}' should not compile");
            continue;
        }
        Check(expr != null, $"'{source}' failed to compile: {error}");
        if (expr == null)
        {
            continue;
        }
        double got = expr.Eval(vars);
        var expect = c.GetProperty("expect");
        if (expect.ValueKind == JsonValueKind.Null)
        {
            Check(double.IsNaN(got), $"'{source}' = {got}, expected no value");
        }
        else
        {
            Check(Math.Abs(got - expect.GetDouble()) < 1e-9, $"'{source}' = {got}, expected {expect.GetDouble()}");
        }
    }
    Console.WriteLine($"expressions: {checks} checks");
}

// 1b. The same for a drive read through an OBD dongle (CANary 0.9): a reading every few seconds, held for longer ("#hold"),
//     and a quick one counts only when it was taken under the check's conditions.
{
    int before = checks;
    var profile = CanaryProfile.Parse(File.ReadAllText(Path.Combine(dir, "profile.json")), "fixture");
    CanaryTrip trip;
    using (var raw = new GZipStream(File.OpenRead(Path.Combine(dir, "dongle-trip.cnl.gz")), CompressionMode.Decompress))
    {
        trip = CanaryLog.Analyze(raw, _ => profile);
    }
    using var device = JsonDocument.Parse(File.ReadAllText(Path.Combine(dir, "dongle-summary.json")));
    int found = 0;
    foreach (var f in device.RootElement.GetProperty("findings").EnumerateArray())
    {
        string id = f.GetProperty("id").GetString()!;
        var mine = trip.Checks.First(x => x.Id == id);
        var check = profile.Checks.First(x => x.Id == id);
        double theirs = f.GetProperty("value").GetDouble();
        string theirStatus = f.GetProperty("status").GetString()!;
        double tolerance = Math.Max(Math.Abs(theirs) * 0.12, check.Unit == "s" ? 5 : 1);
        Check(mine.Value != null && Math.Abs(mine.Value.Value - theirs) <= tolerance, $"dongle {id}: value {mine.Value} vs device {theirs}");
        bool nearThreshold = check.Levels.Any(l => Math.Abs(l.Value - theirs) <= tolerance);
        Check(mine.Status.Name() == theirStatus || nearThreshold, $"dongle {id}: status {mine.Status.Name()} vs device {theirStatus}");
        found += theirStatus is "advisory" or "warning" or "critical" ? 1 : 0;
    }
    Check(found >= 4 && device.RootElement.GetProperty("findings").GetArrayLength() >= 20, $"dongle: {found} findings on a worn car");
    Check(Math.Abs(trip.DistanceKm - device.RootElement.GetProperty("distance_km").GetDouble()) <= 0.5, $"dongle: distance {trip.DistanceKm}");
    // The boost just before the pedal went down is no evidence about the time after it.
    string held = "#CNL 1\n#device d\n#fw 0.9.0\n#vin X\n#profile p 0\n#trip t\n#start 1790000000\n#hold fast=8000 medium=16000\n"
        + "#sig 0 rpm rpm fast Engine speed\n#sig 1 accel_pedal % fast Pedal\n#sig 2 boost_actual kPa fast Boost\n#sig 3 boost_target kPa fast Wanted\n#sig 4 baro kPa slow Air pressure\n";
    var line = new System.Text.StringBuilder(held).Append("0 4 100\n");
    for (int t = 0; t < 240; t += 6)
    {
        line.Append($"{t * 1000} 2 110\n{t * 1000} 3 200\n{t * 1000 + 100} 0 3000\n{t * 1000 + 100} 1 90\n{t * 1000 + 5000} 1 10\n{t * 1000 + 5000} 0 1500\n");
    }
    var judged = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(line.ToString())), _ => profile);
    Check(judged.Checks.First(x => x.Id == "boost_under_target").Value == null, "dongle: a reading from before the conditions held is not judged");
    Console.WriteLine($"drive through a dongle: {checks - before} checks");
}

// 2. A recorded drive: the server must reach the verdicts the device reached on its own.
{
    int before = checks;
    var profile = CanaryProfile.Parse(File.ReadAllText(Path.Combine(dir, "profile.json")), "fixture");
    Check(profile.Checks.Count >= 15 && profile.Signals.Count >= 40, "profile has its checks and signals");
    Check(profile.Checks.First(x => x.Id == "fuel_trim_idle").Low != null, "two-sided check keeps its low side");

    CanaryTrip trip;
    using (var raw = new GZipStream(File.OpenRead(Path.Combine(dir, "trip.cnl.gz")), CompressionMode.Decompress))
    {
        trip = CanaryLog.Analyze(raw, _ => profile);
    }
    using var device = JsonDocument.Parse(File.ReadAllText(Path.Combine(dir, "device-summary.json")));
    var d = device.RootElement;
    Check(trip.Id == d.GetProperty("id").GetString(), "trip id");
    Check(trip.Start == d.GetProperty("start").GetInt64(), "start time");
    Check(Math.Abs(trip.DurationS - d.GetProperty("duration_s").GetDouble()) <= 3, $"duration {trip.DurationS}");
    Check(Math.Abs(trip.DistanceKm - d.GetProperty("distance_km").GetDouble()) <= 0.2, $"distance {trip.DistanceKm}");
    Check(Math.Abs(trip.MaxSpeed - d.GetProperty("max_speed").GetDouble()) <= 1, $"top speed {trip.MaxSpeed}");
    Check(Math.Abs(trip.FuelL - d.GetProperty("fuel_l").GetDouble()) <= 0.05, $"fuel {trip.FuelL}");
    Check(trip.OdoEndKm != null && Math.Abs(trip.OdoEndKm.Value - d.GetProperty("odo_end_km").GetDouble()) <= 1, "odometer");
    Check(trip.Codes.Select(x => x.Code).OrderBy(x => x).SequenceEqual(d.GetProperty("dtcs").EnumerateArray().Select(x => x.GetProperty("code").GetString()!).OrderBy(x => x)), "trouble codes");

    Check(trip.Codes.First(x => x.Code == "P0299").Kind == "pending" && trip.Codes.First(x => x.Code == "C10B8").Kind == "stored", "code kinds");
    Check(trip.Codes.First(x => x.Code == "C10B8").Module == "Brakes / ABS" && trip.Codes.First(x => x.Code == "P0299").Module == "Engine (OBD-II)", "codes name their control unit");
    Check(profile.ModuleName("abs") == "Brakes / ABS" && profile.ModuleName("obd") == "Engine (OBD-II)", "control unit names");

    // Logs from the first firmware builds wrote the kind as a number and left the control unit's name out.
    string early = "#CNL 1\n#device d\n#fw 0.0.9\n#vin X\n#profile p 00000000\n#trip 20260101T000000Z-aaaa\n#start 1790000000\n#sig 0 rpm rpm fast Engine speed\n"
        + "!0 dtc {\"codes\":[{\"code\":\"P0299\",\"kind\":2,\"src\":2024},{\"code\":\"P0299\",\"kind\":1,\"src\":2024},{\"code\":\"P0171\",\"kind\":2,\"src\":2024},"
        + "{\"code\":\"C10B8\",\"kind\":1,\"ecu\":\"abs\",\"status\":9},{\"code\":\"P0420\",\"kind\":3,\"src\":2024},{\"code\":\"U0121\",\"kind\":1,\"ecu\":\"mystery\"}]}\n"
        + "500 0 800\n1000 0 810\n!1500 end {\"reason\":\"ignition off\"}\n";
    var old = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(early)), _ => profile);
    string Kind(string code) => old.Codes.First(x => x.Code == code).Kind;
    Check(old.Codes.Count == 5, $"early log: {old.Codes.Count} codes, expected 5");
    Check(Kind("P0299") == "stored" && Kind("P0171") == "pending" && Kind("P0420") == "permanent", "early log: numeric kinds are understood, stored wins over pending");
    Check(old.Codes.First(x => x.Code == "C10B8").Module == "Brakes / ABS" && old.Codes.First(x => x.Code == "P0171").Module == "Engine (OBD-II)", "early log: control units are named from the profile");
    Check(old.Codes.First(x => x.Code == "U0121").Module == "mystery", "early log: an unknown control unit keeps its id");
    Check(old.EndReason == "ignition off" && old.Samples == 2, "early log: events and samples");

    foreach (var f in d.GetProperty("findings").EnumerateArray())
    {
        string id = f.GetProperty("id").GetString()!;
        var mine = trip.Checks.FirstOrDefault(x => x.Id == id);
        var check = profile.Checks.First(x => x.Id == id);
        Check(mine != null, $"{id}: missing from the server's analysis");
        if (mine == null)
        {
            continue;
        }
        double theirs = f.GetProperty("value").GetDouble();
        string theirStatus = f.GetProperty("status").GetString()!;
        // The device ticks on its own clock, the replay on an even grid: values agree closely, not exactly.
        double tolerance = Math.Max(Math.Abs(theirs) * 0.06, check.Unit == "s" ? 3 : 0.5);
        Check(mine.Value != null && Math.Abs(mine.Value.Value - theirs) <= tolerance, $"{id}: value {mine.Value} vs device {theirs}");
        bool nearThreshold = check.Levels.Any(l => Math.Abs(l.Value - theirs) <= tolerance);
        Check(mine.Status.Name() == theirStatus || nearThreshold, $"{id}: status {mine.Status.Name()} vs device {theirStatus}");
    }
    // A four-cylinder has one bank and this car reports no catalyst temperature: those checks are not
    // waiting for more driving, they cannot run on this car, and the report should say so.
    var bank = trip.Checks.First(x => x.Id == "fuel_trim_bank_split");
    Check(bank.Status == CanarySeverity.Unavailable && bank.Missing == "Total fuel trim, bank 2", $"a check on a reading the car never sends is unavailable ({bank.Status}, {bank.Missing})");
    Check(trip.Checks.First(x => x.Id == "catalyst_overheat").Status == CanarySeverity.Unavailable, "catalyst temperature is not reported by this car");
    /* and the simulated car has no transmission readings, and this drive did not follow four hours parked */
    var unavailable = trip.Checks.Where(x => x.Status == CanarySeverity.Unavailable).Select(x => x.Id).OrderBy(x => x).ToList();
    Check(unavailable.SequenceEqual(new[] { "battery_rest_low", "catalyst_overheat", "fuel_trim_bank_split", "oil_pressure_trend", "tcc_slip_cruise", "trans_temp_high" }),
        $"and only those ({string.Join(", ", unavailable)})");

    var idle = trip.Checks.First(x => x.Id == "fuel_trim_idle");
    Check(idle.Status == CanarySeverity.Advisory && !idle.Low, "lean idle is an advisory on the high side");
    Check(profile.Checks.First(x => x.Id == "fuel_trim_idle").Headline(idle.Status, idle.Low) == "Running lean at idle", "headline follows the side");

    // Lessons from a real 2018 Tiguan (CANary 0.5): a reading marked "moves" that never changes gives no verdict,
    // filler codes are not codes, a 2110 start is not believed, and "allowed 0 to 65535" limits nothing.
    {
        string Log(string lp, long start = 1790000000)
        {
            var sb = new System.Text.StringBuilder($"#CNL 1\n#device d\n#fw 0.5.0\n#vin X\n#profile vw-tiguan-mk2 fixture\n#trip t\n#start {start}\n"
                + "#sig 0 rpm rpm fast Engine speed\n#sig 1 lp_fuel_pressure kPa medium Low-side fuel pressure\n"
                + "!100 dtc {\"codes\":[{\"code\":\"U3FFF\",\"kind\":\"stored\",\"ecu\":\"cluster\",\"ftb\":60,\"status\":8}]}\n");
            for (int ms = 0; ms <= 150000; ms += 1000)
            {
                sb.Append($"{ms} 0 {900 + (ms / 1000 % 7)}\n{ms} 1 {(lp == "dead" ? "0" : (480 + ms / 1000 % 9).ToString())}\n");
            }
            return sb.Append("!150000 end {\"reason\":\"ignition off\"}\n").ToString();
        }
        var dead = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(Log("dead"))), _ => profile);
        var lp = dead.Checks.First(x => x.Id == "lp_fuel_low");
        Check(lp.Status == CanarySeverity.NoData && lp.Stuck == "Low-side fuel pressure", $"a frozen reading is not judged ({lp.Status}, {lp.Stuck})");
        Check(dead.Worst != CanarySeverity.Critical, "and a dead sensor does not make the drive critical");
        Check(dead.Codes.Count == 0, "FFFF in a code list is not a code");
        var live = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(Log("live"))), _ => profile);
        var lp2 = live.Checks.First(x => x.Id == "lp_fuel_low");
        Check(lp2.Status == CanarySeverity.Ok && lp2.Stuck == null, $"a live reading is judged ({lp2.Status})");
        var y2110 = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(Log("live", 4423230827))), _ => profile, 1797000000);
        Check(y2110.Start == 1797000000, $"a start in 2110 gives way to the one sent with the upload ({y2110.Start})");
        var older = CanaryLog.Analyze(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(Log("live", 4423230827))), _ => profile);
        Check(older.Start == 0, "and with none, the drive is undated rather than wrong");
        var count = new CanarySelfTest { Value = 1, Min = 0, Max = 65535, Unit = "", Passed = true };
        Check(count.RealLimits == "none" && !count.Close, $"a misfire count allowed 0 to 65535 has no limit ({count.RealLimits})");
        var lean = new CanarySelfTest { Value = 0.2916, Min = 0, Max = 0.3001, Unit = "V", Passed = true };
        Check(lean.RealLimits == "max" && lean.Close, "an oxygen sensor just under its only limit is close");
        var cat = new CanarySelfTest { Value = 262.79, Min = 100, Max = 655.35, Unit = "%", Passed = true, Uas = 0x2F };
        Check(cat.RealLimits == "min" && !cat.Close, "a catalyst well above its minimum is not close");
        var judged = new CanarySelfTest { Value = 5, Min = 0, Max = 10, Unit = "", Passed = true, Limits = "max", Near = false };
        Check(judged.RealLimits == "max" && !judged.Close, "the device's own judgement wins");
        /* one figure checked against an upper and a lower limit, as older firmware sent it (rounded): one window */
        using var split = JsonDocument.Parse("[{\"mid\":129,\"tid\":144,\"name\":\"Fuel system, bank 1\",\"value\":1.0223,\"min\":0.0000,\"max\":1.1194,\"unit\":\"\",\"passed\":true},"
            + "{\"mid\":129,\"tid\":145,\"name\":\"Fuel system, bank 1\",\"value\":1.0223,\"min\":0.8695,\"max\":1.9988,\"unit\":\"\",\"passed\":true},"
            + "{\"mid\":1,\"tid\":138,\"name\":\"Oxygen sensor, bank 1 sensor 1\",\"value\":-0.0074,\"min\":-0.9994,\"max\":0.0700,\"unit\":\"\",\"passed\":true}]");
        var pair = CanaryLog.ReadSelfTests(split.RootElement);
        Check(pair[0].RealLimits == "max" && pair[1].RealLimits == "min" && !pair[0].Close && !pair[1].Close, $"a split window is judged whole ({pair[0].RealLimits}/{pair[0].Close}, {pair[1].RealLimits}/{pair[1].Close})");
        Check(pair[2].RealLimits == "max" && !pair[2].Close, $"a rounded end of a signed scaling is still no limit ({pair[2].RealLimits})");
    }

    // 3. Merging drives: one drive merged alone is itself; two copies keep the statistics that should not move.
    foreach (var result in trip.Checks.Where(x => x.State != null && x.State.N > 0))
    {
        var check = profile.Checks.First(x => x.Id == result.Id);
        if (check.PerTrip)
        {
            continue; /* "time to warm up" and the like are judged drive by drive, never pooled */
        }
        var alone = CanaryCheckEngine.Evaluate(check, CanaryCheckEngine.Merge(check.Id, new[] { result.State! }), trip.DurationS);
        Check(alone.Status == result.Status && Nearly(alone.Value, result.Value, 1e-9), $"{check.Id}: merging one drive changes nothing");
        var twice = CanaryCheckEngine.Evaluate(check, CanaryCheckEngine.Merge(check.Id, new[] { result.State!, result.State! }), trip.DurationS);
        double slack = check.Stat.StartsWith('p') ? Math.Max(Math.Abs(result.Value ?? 0) * 0.15, 0.6) : 1e-6;
        Check(Nearly(twice.Value, result.Value, slack), $"{check.Id}: two identical drives give {twice.Value}, one gives {result.Value}");
    }
    Console.WriteLine($"recorded drive: {checks - before} checks ({trip.Samples} samples, {trip.Checks.Count} health checks)");

    // Watched figures (CANary 0.6): worked out like a check, never judged, not among the findings.
    foreach (var id in new[] { "misfires_counted_c2", "fuel_in_oil_trend", "battery_resistance_trend", "oil_wear_trend" })
    {
        var w = trip.Checks.FirstOrDefault(x => x.Id == id);
        Check(profile.Checks.First(x => x.Id == id).Watch && w != null && w.Status == CanarySeverity.Ok && w.Value != null, $"{id} is a watched figure with a value ({w?.Status}, {w?.Value})");
    }
    Check(trip.Checks.First(x => x.Id == "misfires_counted_c2").Value >= 1, "the simulated car's misfires on cylinder 2 are counted");
    Check(trip.Checks.First(x => x.Id == "battery_resistance_trend").Value is > 8 and < 9, "a tired battery's resistance, as its monitor reports it");
    Check(!d.GetProperty("findings").EnumerateArray().Any(x => profile.Checks.First(c => c.Id == x.GetProperty("id").GetString()).Watch), "the device lists no watched figure among its findings");
    Check(trip.ServiceCounts.Any(x => x.Item == "oil" && x.Name == "Oil service"), "the oil wear counter is kept with the drive");

    // 4. Charts read straight from the raw log.
    using var again = new GZipStream(File.OpenRead(Path.Combine(dir, "trip.cnl.gz")), CompressionMode.Decompress);
    var (duration, series) = CanaryLog.ReadSeries(again, new[] { "rpm", "speed", "no_such_signal" }, 200);
    Check(series.Count == 2 && series[0].T.Count > 100 && series[0].T.Count <= 200, "series are downsampled");
    Check(Math.Abs(duration - trip.DurationS) <= 1, "series duration");
    Check(series[1].Hi.Max() >= trip.MaxSpeed - 1, "series keep the extremes");
}

// 5. Service resets on the dash (CANary 0.6): the counter since the oil service back to near 0, between
// drives or during one, and nothing for a counter that only grows or wobbles.
{
    int before = checks;
    CanaryTrip T(string id, long start, double first, double min, double last) => new CanaryTrip
    {
        Id = id, Start = start, OdoStartKm = 242000 + start % 1000,
        ServiceCounts = new() { new CanaryServiceCount { Item = "oil", Name = "Oil service", First = first, Min = min, Last = last } }
    };
    var resets = CanaryServiceResets.Find(new[] { T("a", 1000, 373, 373, 374), T("b", 2000, 374, 374, 374), T("c", 3000, 0, 0, 0), T("d", 4000, 0, 0, 9) });
    Check(resets.Count == 1 && resets[0].TripId == "c" && resets[0].From == 374 && resets[0].To == 0 && !resets[0].During, "a reset between two drives");
    resets = CanaryServiceResets.Find(new[] { T("a", 1000, 120, 0, 2) });
    Check(resets.Count == 1 && resets[0].During && resets[0].OdoKm > 0, "a reset during a drive (ignition on at the workshop)");
    resets = CanaryServiceResets.Find(new[] { T("a", 1000, 10, 10, 12), T("b", 2000, 1, 1, 3), T("c", 3000, 50, 45, 52), T("d", 4000, 40, 40, 41) });
    Check(resets.Count == 0, "small counts and small dips are not resets");
    Console.WriteLine($"service resets: {checks - before} checks");
}

// 6. Packed uploads (CANary 0.6): steps added back up across gzip members, the same bytes or nothing.
{
    int before = checks;
    var raw = new System.Text.StringBuilder("#CNL 1\n#trip p\n");
    for (int i = 0; i < 6000; i++)
    {
        raw.Append(618 + i * 37).Append(' ').Append(i % 9).Append(' ').Append((800 + i % 311 * 3.25).ToString(System.Globalization.CultureInfo.InvariantCulture)).Append('\n');
        if (i == 3000) raw.Append("!1234 mark {\"n\": 1, \"note\": \"2 3 4\"}\n");
    }
    raw.Append("223456 4 14.6"); /* cut short: no newline */
    byte[] bytes = System.Text.Encoding.ASCII.GetBytes(raw.ToString());
    var steps = new System.Text.StringBuilder();
    long prev = 0;
    foreach (var line in raw.ToString().Split('\n'))
    {
        var f = line.Split(' ');
        if (f.Length == 3 && line.Length > 0 && char.IsDigit(line[0]))
        {
            long t = long.Parse(f[0]);
            steps.Append(t - prev).Append(line[f[0].Length..]);
            prev = t;
        }
        else
        {
            steps.Append(line);
        }
        steps.Append('\n');
    }
    steps.Length--; /* the last line had no newline */
    byte[] stepped = System.Text.Encoding.ASCII.GetBytes(steps.ToString());
    string packedPath = Path.GetTempFileName(), rawPath = Path.GetTempFileName();
    using (var file = File.Create(packedPath))
    {
        /* two gzip members, as the device writes them */
        foreach (var part in new[] { stepped.AsMemory(0, stepped.Length / 2), stepped.AsMemory(stepped.Length / 2) })
        {
            using var ms = new MemoryStream();
            using (var gz = new GZipStream(ms, CompressionLevel.Optimal, true))
            {
                gz.Write(part.Span);
            }
            file.Write(ms.ToArray());
        }
    }
    uint crc = CanaryStore.Crc32(bytes);
    Check(CanaryStore.Unpack(packedPath, rawPath, bytes.Length, crc) && File.ReadAllBytes(rawPath).AsSpan().SequenceEqual(bytes), "a packed drive unpacks to the same bytes");
    Check(!CanaryStore.Unpack(packedPath, rawPath, bytes.Length, crc ^ 1), "a wrong CRC is refused");
    Check(!CanaryStore.Unpack(packedPath, rawPath, bytes.Length - 1, crc), "a wrong size is refused");
    File.WriteAllBytes(packedPath, new byte[] { 1, 2, 3 });
    Check(!CanaryStore.Unpack(packedPath, rawPath, bytes.Length, crc), "a damaged packed drive is refused");
    File.Delete(packedPath);
    File.Delete(rawPath);
    Console.WriteLine($"packed uploads: {checks - before} checks");
}

Console.WriteLine(failures == 0 ? $"\n{checks} checks, all passed" : $"\n{checks} checks, {failures} FAILED");
return failures == 0 ? 0 : 1;

static bool Nearly(double? a, double? b, double tolerance) => a != null && b != null && Math.Abs(a.Value - b.Value) <= tolerance;
