using System.Text.Json;
using System.Text.Json.Serialization;

namespace CarCareTracker.Canary
{
    /// <summary>How serious a finding is. Ordered, so the larger value is the worse one.</summary>
    public enum CanarySeverity
    {
        Ok = 0,
        Advisory = 1,
        Warning = 2,
        Critical = 3,
        /// <summary>Not enough data to say.</summary>
        NoData = 100,
        /// <summary>The car does not report what this check needs.</summary>
        Unavailable = 101
    }

    public static class CanaryJson
    {
        /// <summary>
        /// A string from a device's JSON, or null. Text with broken UTF-8 (a name cut off in the middle
        /// of a character, say) counts as missing instead of failing the whole request.
        /// </summary>
        public static string? Str(JsonElement e)
        {
            if (e.ValueKind != JsonValueKind.String)
            {
                return null;
            }
            try
            {
                return e.GetString();
            }
            catch (InvalidOperationException)
            {
                return null;
            }
        }

        public static readonly JsonSerializerOptions Options = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            /* named literals: a stray infinity in a summary must never stop it being saved */
            NumberHandling = JsonNumberHandling.AllowReadingFromString | JsonNumberHandling.AllowNamedFloatingPointLiterals,
            PropertyNameCaseInsensitive = true,
            Converters = { new JsonStringEnumConverter(JsonNamingPolicy.CamelCase) }
        };

        public static string Name(this CanarySeverity s) => s switch
        {
            CanarySeverity.Ok => "ok",
            CanarySeverity.Advisory => "advisory",
            CanarySeverity.Warning => "warning",
            CanarySeverity.Critical => "critical",
            CanarySeverity.Unavailable => "unavailable",
            _ => "nodata"
        };

        public static CanarySeverity ParseSeverity(string? s) => s switch
        {
            "ok" => CanarySeverity.Ok,
            "advisory" => CanarySeverity.Advisory,
            "warning" => CanarySeverity.Warning,
            "critical" => CanarySeverity.Critical,
            "unavailable" => CanarySeverity.Unavailable,
            _ => CanarySeverity.NoData
        };

        /// <summary>True for advisory, warning and critical.</summary>
        public static bool IsFinding(this CanarySeverity s) => s >= CanarySeverity.Advisory && s <= CanarySeverity.Critical;

        /// <summary>NaN and infinity have no place in JSON; they become "no value".</summary>
        public static double? Clean(double v) => double.IsNaN(v) || double.IsInfinity(v) ? null : v;
    }

    /// <summary>One threshold of a check: "warning above 15".</summary>
    public sealed class CanaryLevel
    {
        public CanarySeverity Severity { get; set; }
        /// <summary>gt, ge, lt or le.</summary>
        public string Op { get; set; } = "gt";
        public double Value { get; set; }
        [JsonIgnore]
        public bool IsLow => Op.Length > 0 && Op[0] == 'l';
        public bool Hit(double v) => Op switch
        {
            "gt" => v > Value,
            "ge" => v >= Value,
            "lt" => v < Value,
            _ => v <= Value
        };
    }

    /// <summary>What a check says when it trips. A two-sided check has one of these for each direction.</summary>
    public sealed class CanaryCheckText
    {
        public string? Alert { get; set; }
        public string? Summary { get; set; }
        public string? Detail { get; set; }
        public List<string> Causes { get; set; } = new();
    }

    /// <summary>A health check as defined in a vehicle profile.</summary>
    public sealed class CanaryCheck
    {
        public string Id { get; set; } = string.Empty;
        /// <summary>Names the check, not the fault: "Fuel mixture at idle".</summary>
        public string Title { get; set; } = string.Empty;
        public string Category { get; set; } = "General";
        public string Unit { get; set; } = string.Empty;
        public string Stat { get; set; } = "mean";
        public int Dec { get; set; } = 1;
        public double MinTimeS { get; set; } = 10;
        public double SettleS { get; set; }
        public string When { get; set; } = string.Empty;
        public string Value { get; set; } = string.Empty;
        public List<CanaryLevel> Levels { get; set; } = new();
        public string? Ok { get; set; }
        public string? Needs { get; set; }
        /// <summary>A figure followed drive by drive and week by week, never judged and not counted among the checks.</summary>
        public bool Watch { get; set; }
        /// <summary>Default texts, also used for the "too high" side.</summary>
        public CanaryCheckText High { get; set; } = new();
        /// <summary>Texts for the "too low" side of a two-sided check; null when the check has one side.</summary>
        public CanaryCheckText? Low { get; set; }

        /// <summary>Stats that only make sense within one drive; a week reports the worst drive instead of pooling.</summary>
        [JsonIgnore]
        public bool PerTrip => Stat is "time_to" or "time" or "count" or "delta" or "first";

        public CanaryCheckText Says(bool low) => low && Low != null ? Low : High;
        public string Headline(CanarySeverity status, bool low) =>
            status.IsFinding() ? (Says(low).Alert ?? High.Alert ?? Title) : Title;
        public string? Template(CanarySeverity status, bool low)
        {
            if (status.IsFinding())
            {
                return Says(low).Summary ?? High.Summary ?? "Outside the expected range ({value}).";
            }
            return status == CanarySeverity.Ok ? (Ok ?? "Within the expected range ({value}).") : null;
        }
        public string? Detail(bool low) => Says(low).Detail ?? High.Detail;
        public List<string> Causes(bool low) => Says(low).Causes.Count > 0 ? Says(low).Causes : High.Causes;
    }

    public sealed class CanarySignalDef
    {
        public string Id { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Unit { get; set; } = string.Empty;
        public string Group { get; set; } = string.Empty;
        public string Rate { get; set; } = "medium";
        public int Dec { get; set; } = 1;
        /// <summary>One of the readings imported by the hundred ("tier": "extended"): recorded, used by no check.</summary>
        public bool Extended { get; set; }
        /// <summary>
        /// "moves": a live measurement that cannot sit on one exact figure for a whole drive. A check measuring
        /// it waits until it has changed, so a dead sensor or an identifier that answers a constant gives no verdict.
        /// </summary>
        public bool Moves { get; set; }
        /// <summary>A counter of the car's own that counts up from a service ("service": {"measures": "since"}): the item, such as "oil".</summary>
        public string? ServiceSince { get; set; }
        public string? ServiceName { get; set; }
    }

    /// <summary>The parts of a vehicle profile the server needs: signal names and the health checks.</summary>
    public sealed class CanaryProfile
    {
        public string Id { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Hash { get; set; } = string.Empty;
        public List<CanarySignalDef> Signals { get; set; } = new();
        public List<CanaryCheck> Checks { get; set; } = new();
        /// <summary>Control units by their short id: "abs" is "Brakes / ABS".</summary>
        public Dictionary<string, string> Modules { get; set; } = new();
        /// <summary>Resolved with a tuned engine's limits.</summary>
        public bool Tuned { get; set; }

        /// <summary>The name of a control unit, for codes that only carry its id.</summary>
        public string? ModuleName(string? id)
        {
            if (string.IsNullOrEmpty(id))
            {
                return null;
            }
            return id == "obd" ? "Engine (OBD-II)" : Modules.GetValueOrDefault(id);
        }

        /// <summary>Reads a resolved profile as the device uploads it.</summary>
        public static CanaryProfile Parse(string json, string hash)
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                throw new JsonException("a profile is a JSON object");
            }
            var profile = new CanaryProfile { Id = Str(root, "id") ?? string.Empty, Name = Str(root, "name") ?? string.Empty, Hash = hash,
                Tuned = root.TryGetProperty("tuned", out var tuned) && tuned.ValueKind == JsonValueKind.True };
            if (root.TryGetProperty("ecus", out var ecus) && ecus.ValueKind == JsonValueKind.Object)
            {
                foreach (var ecu in ecus.EnumerateObject())
                {
                    var name = Str(ecu.Value, "name");
                    if (!string.IsNullOrEmpty(name))
                    {
                        profile.Modules[ecu.Name] = name;
                    }
                }
            }
            if (root.TryGetProperty("signals", out var signals) && signals.ValueKind == JsonValueKind.Array)
            {
                foreach (var s in signals.EnumerateArray())
                {
                    var id = Str(s, "id");
                    if (string.IsNullOrEmpty(id))
                    {
                        continue;
                    }
                    profile.Signals.Add(new CanarySignalDef
                    {
                        Id = id,
                        Name = Str(s, "name") ?? id,
                        Unit = Str(s, "unit") ?? string.Empty,
                        Group = Str(s, "group") ?? string.Empty,
                        Rate = Str(s, "rate") ?? "medium",
                        Dec = Decimals(Num(s, "dec", 1)),
                        Extended = Str(s, "tier") == "extended",
                        Moves = s.TryGetProperty("moves", out var mv) && mv.ValueKind == JsonValueKind.True && !(s.TryGetProperty("log", out var lg) && lg.ValueKind == JsonValueKind.False),
                        ServiceSince = s.TryGetProperty("service", out var svc) && svc.ValueKind == JsonValueKind.Object && Str(svc, "measures") == "since" ? Str(svc, "item") : null,
                        ServiceName = s.TryGetProperty("service", out var svn) && svn.ValueKind == JsonValueKind.Object ? Str(svn, "name") ?? Str(svn, "item") : null
                    });
                }
            }
            if (root.TryGetProperty("monitors", out var monitors) && monitors.ValueKind == JsonValueKind.Array)
            {
                foreach (var m in monitors.EnumerateArray())
                {
                    var id = Str(m, "id");
                    if (string.IsNullOrEmpty(id))
                    {
                        continue;
                    }
                    var check = new CanaryCheck
                    {
                        Id = id,
                        Title = Str(m, "title") ?? id,
                        Category = Str(m, "category") ?? "General",
                        Unit = Str(m, "unit") ?? string.Empty,
                        Stat = Str(m, "stat") ?? "mean",
                        Dec = Decimals(Num(m, "dec", 1)),
                        MinTimeS = Num(m, "min_time_s", 10),
                        SettleS = Num(m, "settle_s", 0),
                        When = Str(m, "when") ?? string.Empty,
                        Value = Str(m, "value") ?? string.Empty,
                        Ok = Str(m, "ok"),
                        Needs = Str(m, "needs"),
                        Watch = m.TryGetProperty("watch", out var watch) && watch.ValueKind == JsonValueKind.True,
                        High = Text(m)
                    };
                    if (m.TryGetProperty("low", out var low) && low.ValueKind == JsonValueKind.Object)
                    {
                        check.Low = Text(low);
                    }
                    if (m.TryGetProperty("levels", out var levels) && levels.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var l in levels.EnumerateArray())
                        {
                            if (l.ValueKind != JsonValueKind.Object)
                            {
                                continue;
                            }
                            var severity = CanaryJson.ParseSeverity(Str(l, "severity"));
                            if (!severity.IsFinding())
                            {
                                continue;
                            }
                            foreach (var op in new[] { "gt", "ge", "lt", "le" })
                            {
                                if (l.TryGetProperty(op, out var threshold) && threshold.ValueKind == JsonValueKind.Number && double.IsFinite(threshold.GetDouble()))
                                {
                                    check.Levels.Add(new CanaryLevel { Severity = severity, Op = op, Value = threshold.GetDouble() });
                                }
                            }
                        }
                    }
                    profile.Checks.Add(check);
                }
            }
            return profile;
        }

        /// <summary>Decimal places as rounding accepts them (the device stores them in a byte).</summary>
        private static int Decimals(double value) => double.IsFinite(value) ? (int)Math.Clamp(value, 0, 6) : 1;

        private static CanaryCheckText Text(JsonElement e)
        {
            var text = new CanaryCheckText { Alert = Str(e, "alert"), Summary = Str(e, "summary"), Detail = Str(e, "detail") };
            if (e.TryGetProperty("causes", out var causes) && causes.ValueKind == JsonValueKind.Array)
            {
                text.Causes.AddRange(causes.EnumerateArray().Select(CanaryJson.Str).OfType<string>());
            }
            return text;
        }
        private static string? Str(JsonElement e, string name) =>
            e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) ? CanaryJson.Str(v) : null;
        private static double Num(JsonElement e, string name, double fallback) =>
            e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number && double.IsFinite(v.GetDouble()) ? v.GetDouble() : fallback;
    }

    /// <summary>
    /// Everything a check has seen, in a form that can be stored and later merged with other drives.
    /// Mirrors the accumulators of the device's monitor engine.
    /// </summary>
    public sealed class CanaryCheckState
    {
        public const int Reservoir = 128;
        /// <summary>Half-second ticks that counted.</summary>
        public long N { get; set; }
        public long NTrue { get; set; }
        public long Edges { get; set; }
        public double Sum { get; set; }
        public double? Min { get; set; }
        public double? Max { get; set; }
        public double First { get; set; }
        public double Last { get; set; }
        public bool Reached { get; set; }
        public double TimeToS { get; set; }
        /// <summary>The check does not apply to this drive.</summary>
        public bool Skip { get; set; }
        public long ResSeen { get; set; }
        public float[] Res { get; set; } = Array.Empty<float>();
    }

    public sealed class CanaryCheckResult
    {
        public string Id { get; set; } = string.Empty;
        public CanarySeverity Status { get; set; } = CanarySeverity.NoData;
        public double? Value { get; set; }
        /// <summary>True when a "less than" level of a two-sided check tripped.</summary>
        public bool Low { get; set; }
        /// <summary>Seconds of the right driving conditions that were seen.</summary>
        public double SeenS { get; set; }
        /// <summary>Why the check is unavailable, when it is.</summary>
        public string? Missing { get; set; }
        /// <summary>
        /// Not judged because a reading it measures (named here) never changed during the drive: a dead sensor
        /// or an identifier that answers a constant. Set only when that held it back for its whole needed time.
        /// </summary>
        public string? Stuck { get; set; }
        public CanaryCheckState? State { get; set; }
    }

    public sealed class CanarySignalStats
    {
        public string Name { get; set; } = string.Empty;
        public string Unit { get; set; } = string.Empty;
        public string Rate { get; set; } = string.Empty;
        public double Min { get; set; }
        public double Max { get; set; }
        public double Avg { get; set; }
        public double First { get; set; }
        public double Last { get; set; }
        /// <summary>Samples in the log.</summary>
        public long N { get; set; }
    }

    public sealed class CanaryCode
    {
        public string Code { get; set; } = string.Empty;
        /// <summary>stored, pending or permanent.</summary>
        public string Kind { get; set; } = "stored";
        public string? Ecu { get; set; }
        public string? Module { get; set; }
        public int Ftb { get; set; }
        public int Status { get; set; }
        /// <summary>The conditions saved with the code (OBD freeze frame), by reading id: "rpm", "coolant_temp"...</summary>
        public Dictionary<string, double>? Frame { get; set; }
    }

    /// <summary>One result of the car's own self-tests (OBD service 06): the value and the limits it must stay between.</summary>
    public sealed class CanarySelfTest
    {
        public int Mid { get; set; }
        public int Tid { get; set; }
        public string Name { get; set; } = string.Empty;
        public double Value { get; set; }
        public double Min { get; set; }
        public double Max { get; set; }
        public string Unit { get; set; } = string.Empty;
        public bool Passed { get; set; } = true;
        /// <summary>The result's unit and scaling id (SAE J1979), sent by firmware 0.5 and later.</summary>
        public int? Uas { get; set; }
        /// <summary>Which limits mean anything: "both", "min", "max" or "none". Sent by firmware 0.5 and later, worked out here for older results.</summary>
        public string? Limits { get; set; }
        /// <summary>Passing near a real limit, as the device judged it (firmware 0.5 and later), or as worked out here for older results.</summary>
        public bool? Near { get; set; }
        /// <summary>
        /// Passing, but near a limit that means something: often the first sign of wear. A limit at the end of
        /// what the result's scaling can hold ("allowed 0 to 65535") limits nothing and is never "near".
        /// </summary>
        public bool Close => Passed && (Near ?? CanarySelfTestLimits.Judge(new List<CanarySelfTest> { this }, 0).Close);
        /// <summary>"both", "min", "max" or "none": which limits are real.</summary>
        public string RealLimits => Limits ?? CanarySelfTestLimits.Judge(new List<CanarySelfTest> { this }, 0).Limits;
    }

    /// <summary>
    /// Which of a self-test's limits are real, and whether a result is near one: the device's rule
    /// (cn_selftest_limits in canary_core/src/extras.c). A limit sitting at the end of what the result's unit and
    /// scaling can hold is no limit; one figure checked against an upper and a lower limit in two results is
    /// judged against the window the two make. Results from firmware before 0.5 carry no scaling id, and their
    /// figures were sent rounded to four decimals: any scaling with the same unit is tried, a little more loosely.
    /// </summary>
    public static class CanarySelfTestLimits
    {
        /// <summary>Unit and scaling ids 0x01 to 0x41: multiplier, offset and unit. 0x81 to 0xC1 are the same, signed.</summary>
        private static readonly (double Mul, double Add, string Unit)?[] Scalings = Build();

        private static (double, double, string)?[] Build()
        {
            var t = new (double, double, string)?[0x42];
            void S(int id, double mul, double add, string unit) => t[id] = (mul, add, unit);
            S(0x01, 1, 0, ""); S(0x02, 0.1, 0, ""); S(0x03, 0.01, 0, ""); S(0x04, 0.001, 0, ""); S(0x05, 0.0000305, 0, ""); S(0x06, 0.000305, 0, "");
            S(0x07, 0.25, 0, "rpm"); S(0x08, 0.01, 0, "km/h"); S(0x09, 1, 0, "km/h"); S(0x0A, 0.000122, 0, "V"); S(0x0B, 0.001, 0, "V"); S(0x0C, 0.01, 0, "V");
            S(0x0D, 0.00390625, 0, "mA"); S(0x0E, 0.001, 0, "A"); S(0x0F, 0.01, 0, "A"); S(0x10, 1, 0, "ms"); S(0x11, 100, 0, "ms"); S(0x12, 1, 0, "s");
            S(0x13, 0.001, 0, "Ω"); S(0x14, 1, 0, "Ω"); S(0x15, 1000, 0, "Ω"); S(0x16, 0.1, -40, "°C"); S(0x17, 0.01, 0, "kPa"); S(0x18, 0.0117, 0, "kPa");
            S(0x19, 0.079, 0, "kPa"); S(0x1A, 1, 0, "kPa"); S(0x1B, 10, 0, "kPa"); S(0x1C, 0.01, 0, "°"); S(0x1D, 0.5, 0, "°"); S(0x1E, 0.0000305, 0, "");
            S(0x1F, 0.05, 0, ""); S(0x20, 0.00390625, 0, ""); S(0x21, 0.001, 0, "Hz"); S(0x22, 1, 0, "Hz"); S(0x23, 1000, 0, "Hz"); S(0x24, 1, 0, "");
            S(0x25, 1, 0, "km"); S(0x26, 0.1, 0, "mV/ms"); S(0x27, 0.01, 0, "g/s"); S(0x28, 1, 0, "g/s"); S(0x29, 0.25, 0, "Pa/s"); S(0x2A, 0.001, 0, "kg/h");
            S(0x2B, 1, 0, ""); S(0x2C, 0.01, 0, "g/cyl"); S(0x2D, 0.01, 0, "mg"); S(0x2E, 1, 0, ""); S(0x2F, 0.01, 0, "%"); S(0x30, 0.001526, 0, "%");
            S(0x31, 0.001, 0, "L"); S(0x32, 0.0000305, 0, "in"); S(0x33, 0.00024414, 0, ""); S(0x34, 1, 0, "min"); S(0x35, 10, 0, "ms"); S(0x36, 0.01, 0, "g");
            S(0x37, 0.1, 0, "g"); S(0x38, 1, 0, "g"); S(0x39, 0.01, -327.68, "%"); S(0x3A, 0.001, 0, "g"); S(0x3B, 0.0001, 0, "g"); S(0x3C, 0.1, 0, "µs");
            S(0x3D, 0.01, 0, "mA"); S(0x3E, 0.00006103516, 0, "mm²"); S(0x3F, 0.01, 0, "L"); S(0x40, 1, 0, "ppm"); S(0x41, 0.01, 0, "µA");
            return t;
        }

        private static bool AtEnd(double limit, double mul, double end) => Math.Abs(limit - end) <= Math.Max(Math.Abs(mul) / 2, 0.00005);

        /// <summary>Works out Limits and Near for results that did not come with them (firmware before 0.5).</summary>
        public static void Fill(List<CanarySelfTest> tests)
        {
            for (int i = 0; i < tests.Count; i++)
            {
                if (tests[i].Limits != null && tests[i].Near != null)
                {
                    continue;
                }
                var (limits, close) = Judge(tests, i);
                tests[i].Limits ??= limits;
                tests[i].Near ??= close;
            }
        }

        private static (bool Min, bool Max) Real(CanarySelfTest t)
        {
            bool minReal = true, maxReal = true;
            void Try(int id)
            {
                bool signed = id >= 0x81;
                int b = signed ? id - 0x80 : id;
                if (b < 1 || b >= Scalings.Length || Scalings[b] is not { } s)
                {
                    return;
                }
                double lo = (signed ? -32768.0 : 0.0) * s.Mul + s.Add, hi = (signed ? 32767.0 : 65535.0) * s.Mul + s.Add;
                if (AtEnd(t.Min, s.Mul, lo)) minReal = false;
                if (AtEnd(t.Max, s.Mul, hi)) maxReal = false;
            }
            if (t.Uas is int uas)
            {
                Try(uas);
            }
            else
            {
                for (int id = 1; id < Scalings.Length; id++)
                {
                    if (Scalings[id] is { } s && s.Unit == t.Unit)
                    {
                        Try(id);
                        Try(id + 0x80);
                    }
                }
            }
            return (minReal, maxReal);
        }

        /// <summary>Result <paramref name="i"/> of <paramref name="all"/>: which limits are real, and whether it passes near one.</summary>
        public static (string Limits, bool Close) Judge(IReadOnlyList<CanarySelfTest> all, int i)
        {
            var t = all[i];
            var (minReal, maxReal) = Real(t);
            double lo = t.Min, hi = t.Max;
            bool window = minReal && maxReal;
            if (minReal != maxReal)
            {
                /* the same figure, same monitor and unit, checked against the other side: one window in two results */
                for (int j = 0; j < all.Count; j++)
                {
                    var o = all[j];
                    if (j == i || o.Mid != t.Mid || o.Unit != t.Unit || o.Value != t.Value)
                    {
                        continue;
                    }
                    var (oMin, oMax) = Real(o);
                    if (oMin == minReal || oMax == maxReal || oMin == oMax)
                    {
                        continue;
                    }
                    if (minReal) hi = o.Max; else lo = o.Min;
                    if (lo < hi) window = true; else { lo = t.Min; hi = t.Max; }
                    break;
                }
            }
            bool close = false;
            if (t.Value >= t.Min && t.Value <= t.Max)
            {
                if (window)
                {
                    double span = hi - lo;
                    close = span > 0 && ((minReal && t.Value - lo < span * 0.1) || (maxReal && hi - t.Value < span * 0.1));
                }
                else if (minReal)
                {
                    close = t.Value - t.Min < Math.Abs(t.Min) * 0.1;
                }
                else if (maxReal)
                {
                    close = t.Max - t.Value < Math.Abs(t.Max) * 0.1;
                }
            }
            return (minReal && maxReal ? "both" : minReal ? "min" : maxReal ? "max" : "none", close);
        }
    }

    /// <summary>A service counter the car keeps itself (BMW's oil and spark plug countdowns).</summary>
    public sealed class CanaryServiceCounter
    {
        public string Item { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public double? Km { get; set; }
        public double? Days { get; set; }
    }

    /// <summary>One drive, as analysed by the server from its raw log.</summary>
    public sealed class CanaryTrip
    {
        /// <summary>2: readings marked "moves", filler codes and impossible start times (CANary 0.5). 3: watched figures and service counters (0.6).</summary>
        public const int CurrentVersion = 3;
        /// <summary>Version of the analysis that produced this summary; older ones are redone.</summary>
        public int V { get; set; } = CurrentVersion;
        public string Id { get; set; } = string.Empty;
        public string Device { get; set; } = string.Empty;
        public string Fw { get; set; } = string.Empty;
        public string Vin { get; set; } = string.Empty;
        /// <summary>The device had been unplugged, and this car said no VIN although the one before did (CANary 0.10).</summary>
        public bool Unsure { get; set; }
        /// <summary>The phone that had CANary for the longest part of the drive, by the name it gives itself: whose it is says who was along.</summary>
        public string Phone { get; set; } = string.Empty;
        public string Profile { get; set; } = string.Empty;
        public string ProfileHash { get; set; } = string.Empty;
        /// <summary>Unix time the engine started. Zero when the device never learned the time.</summary>
        public long Start { get; set; }
        public double DurationS { get; set; }
        public double DistanceKm { get; set; }
        public double MaxSpeed { get; set; }
        public double FuelL { get; set; }
        public double IdleS { get; set; }
        public double? OdoStartKm { get; set; }
        public double? OdoEndKm { get; set; }
        public long Samples { get; set; }
        /// <summary>Size of the raw log in bytes as the device sent it (before compression here).</summary>
        public long RawSize { get; set; }
        /// <summary>Hash of the profile the checks were evaluated with; differs from ProfileHash when a stand-in was used.</summary>
        public string ProfileUsed { get; set; } = string.Empty;
        /// <summary>Characters of log text that were read.</summary>
        public long Bytes { get; set; }
        public long ReceivedAt { get; set; }
        public string? EndReason { get; set; }
        /// <summary>The car's own self-test results, when they were read on this drive.</summary>
        public List<CanarySelfTest> SelfTests { get; set; } = new();
        /// <summary>"Mark this moment" taps during the drive.</summary>
        public List<CanaryMark> Marks { get; set; } = new();
        /// <summary>The tank was filled before this drive (CANary saw the fuel level jump).</summary>
        public CanaryFillUp? FillUp { get; set; }
        /// <summary>The car's own counters since a service, as this drive saw them: a reset shows as a drop to near 0.</summary>
        public List<CanaryServiceCount> ServiceCounts { get; set; } = new();
        /// <summary>Trouble codes cleared from the phone app during this drive.</summary>
        public List<string> CodesCleared { get; set; } = new();
        /// <summary>The drive was judged with a tuned engine's limits (the device's "The engine has a tune").</summary>
        public bool Tuned { get; set; }
        public bool RawDeleted { get; set; }
        public CanarySeverity Worst { get; set; } = CanarySeverity.NoData;
        public Dictionary<string, CanarySignalStats> Signals { get; set; } = new();

        /// <summary>True for a copy kept in memory without the checks' accumulated data (see <see cref="Trimmed"/>).</summary>
        [JsonIgnore]
        public bool IsTrimmed { get; private set; }

        /// <summary>
        /// The copy kept in memory. It leaves out the per-signal figures, which are most of a drive's size and
        /// are only shown on the drive's own page; for older drives also the checks' accumulated data, which
        /// only a report on those weeks needs (and reads back from disk). Years of drives stay small this way.
        /// </summary>
        public CanaryTrip Trimmed(bool dropCheckData)
        {
            var copy = (CanaryTrip)MemberwiseClone();
            copy.Signals = new();
            if (dropCheckData)
            {
                copy.Checks = Checks.Select(c => new CanaryCheckResult { Id = c.Id, Status = c.Status, Value = c.Value, Low = c.Low, SeenS = c.SeenS, Missing = c.Missing }).ToList();
                copy.IsTrimmed = true;
            }
            return copy;
        }
        public List<CanaryCheckResult> Checks { get; set; } = new();
        public List<CanaryCode> Codes { get; set; } = new();
    }

    /// <summary>A moment the driver marked: seconds into the drive, and an optional note.</summary>
    public sealed class CanaryMark
    {
        public double T { get; set; }
        public string Note { get; set; } = string.Empty;
    }

    /// <summary>A fill-up CANary noticed: fuel level before and after (percent), and the odometer.</summary>
    /// <summary>One of the car's counters since a service, over one drive.</summary>
    public sealed class CanaryServiceCount
    {
        public string Item { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public double First { get; set; }
        public double Min { get; set; }
        public double Last { get; set; }
    }

    public sealed class CanaryFillUp
    {
        public double From { get; set; }
        public double To { get; set; }
        public double? OdoKm { get; set; }
    }

    /// <summary>What the device said the last time it checked in.</summary>
    public sealed class CanaryDevice
    {
        public string Device { get; set; } = string.Empty;
        /// <summary>CANary's engine in a phone app, reading the car through an OBD dongle, rather than a device in the car (0.13).</summary>
        public bool OnPhone => IsPhone(Device);
        public static bool IsPhone(string? device) => device != null && (device.StartsWith("phone-", StringComparison.Ordinal) || device.StartsWith("iphone-", StringComparison.Ordinal));
        /// <summary>What the dongle says it is ("ELM327 v1.5"), and what one request takes through it, in milliseconds.</summary>
        public string DongleId { get; set; } = string.Empty;
        public int? DongleMs { get; set; }
        public string Name { get; set; } = string.Empty;
        public string Fw { get; set; } = string.Empty;
        public string Board { get; set; } = string.Empty;
        public string Vin { get; set; } = string.Empty;
        public string ProfileId { get; set; } = string.Empty;
        public string ProfileName { get; set; } = string.Empty;
        public string ProfileHash { get; set; } = string.Empty;
        public double? OdometerKm { get; set; }
        public long OdometerTime { get; set; }
        public double? BatteryV { get; set; }
        public string State { get; set; } = string.Empty;
        public int TzOffsetMin { get; set; }
        public int PendingTrips { get; set; }
        public long StorageTotal { get; set; }
        public long StorageFree { get; set; }
        public string Worst { get; set; } = "nodata";
        public bool Mil { get; set; }
        public List<CanaryDeviceFinding> Findings { get; set; } = new();
        public List<CanaryCode> Codes { get; set; } = new();
        public List<CanarySelfTest> SelfTests { get; set; } = new();
        public long SelfTestsTime { get; set; }
        /// <summary>Battery before the last start, after standing four hours or more.</summary>
        public double? BatteryRestV { get; set; }
        /// <summary>Lowest voltage while the starter turned at the last start.</summary>
        public double? BatteryCrankV { get; set; }
        public double? BatteryOffH { get; set; }
        public List<CanaryServiceCounter> Service { get; set; } = new();
        /// <summary>The device's code for pairing the phone app over Bluetooth (CANary 0.3.0 and later).</summary>
        public string? LinkCode { get; set; }
        /// <summary>When the check-in was made, by the server's clock: now, or the moment a phone took it from the device.</summary>
        public long SeenAt { get; set; }
        /// <summary>The phone that brought the check-in ("Pixel 9"); empty when the device sent it itself over Wi-Fi.</summary>
        public string SeenThrough { get; set; } = string.Empty;
        public long FirstSeenAt { get; set; }
        /// <summary>Until 0.13, the VIN of the car this device belonged to. Now vehicles have a VIN of their own (<see cref="CarCareTracker.Models.Vehicle.Vin"/>); this is where the first ones came from.</summary>
        public string HomeVin { get; set; } = string.Empty;
        /// <summary>The device went to another car (0.14): when, and which. What it said last stays here for the report.</summary>
        public long LeftAt { get; set; }
        public string LeftTo { get; set; } = string.Empty;
        /// <summary>It is in this car now, as far as Glovebox knows.</summary>
        public bool Here => LeftAt == 0;
        /// <summary>It was unplugged and hasn't read a VIN since: it may be in another car (CANary 0.10).</summary>
        public bool Unsure { get; set; }
        public int Checkins { get; set; }
        /// <summary>Odometer value last written to the vehicle's records, in the vehicle's unit.</summary>
        public int LastOdometerRecorded { get; set; }
        public long LastOdometerRecordedAt { get; set; }
        /// <summary>When the device read that recorded value, by the device's clock.</summary>
        public long LastOdometerReadAt { get; set; }
    }

    /// <summary>A check result as the device itself evaluated it on the latest drive.</summary>
    public sealed class CanaryDeviceFinding
    {
        public string Id { get; set; } = string.Empty;
        public string Title { get; set; } = string.Empty;
        public string? Headline { get; set; }
        public string Category { get; set; } = string.Empty;
        public string Status { get; set; } = "nodata";
        public double? Value { get; set; }
        public string Unit { get; set; } = string.Empty;
        public int Dec { get; set; } = 1;
        public string Text { get; set; } = string.Empty;
        public string? Tpl { get; set; }
    }

    /// <summary>data/canary/server.json: the server-wide switch.</summary>
    public sealed class CanaryServerSwitch
    {
        public bool Enabled { get; set; }
    }

    /// <summary>Per-vehicle choices for CANary.</summary>
    public sealed class CanarySettings
    {
        /// <summary>Write an odometer record whenever the device reports a higher reading.</summary>
        public bool RecordOdometer { get; set; } = true;
        /// <summary>"mi" or "km": the unit this vehicle's odometer records are kept in.</summary>
        public string OdometerUnit { get; set; } = string.Empty;
        /// <summary>Added to every reading before it is recorded, in the vehicle's unit: for a replaced instrument cluster.</summary>
        public int OdometerOffset { get; set; }
        /// <summary>Weeks run Sunday to Saturday instead of Monday to Sunday.</summary>
        public bool WeekStartsSunday { get; set; }
        /// <summary>Delete raw logs older than this many months; 0 keeps them for good.</summary>
        public int RawRetentionMonths { get; set; }
        /// <summary>Send an ntfy message when a new warning or critical finding appears.</summary>
        public bool Notify { get; set; } = true;
        /// <summary>Also send a short summary once the week has ended.</summary>
        public bool WeeklyDigest { get; set; } = true;
        /// <summary>Check ids the owner chose to stop hearing about.</summary>
        public List<string> Muted { get; set; } = new();
        /// <summary>Keep a reminder in step with each service counter the car keeps itself (oil, spark plugs). Off until switched on.</summary>
        public bool ServiceReminders { get; set; }
        /// <summary>The reminder kept for each counter, by item. -1: the owner deleted it, so it is not made again.</summary>
        public Dictionary<string, int> ServiceReminderIds { get; set; } = new();
    }
}
