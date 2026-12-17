using System.Text.Json;
using System.Text.RegularExpressions;

namespace CarCareTracker.Canary
{
    /// <summary>
    /// "What does this mean?": plain-language explanations of readings, checks and trouble codes, from
    /// CANary's guide (knowledge/guide.json in the CANary repository, copied here as
    /// wwwroot/defaults/canary_guide.json). This is a port of the guide's own knowledge/guide.js and
    /// follows the same rules, so the device's page and Glovebox say the same thing:
    ///
    ///   - a reading's drive figure (highest, lowest, average or largest, as the entry says) is
    ///     compared with the usual range; only a side the guide has guidance for is called out
    ///   - a range marked "gate": "warm" is not judged when the engine was not warm
    ///   - figures written {113|°C} inside sentences are shown in the reader's units
    ///
    /// It never reaches out to anything: the same figures always give the same explanation.
    /// </summary>
    public sealed class CanaryGuide
    {
        private static readonly Regex Figure = new(@"\{(-?[0-9.]+)\|([^}]*)\}", RegexOptions.Compiled);
        private readonly JsonElement _root;
        private readonly bool _loaded;

        public CanaryGuide(string path)
        {
            try
            {
                if (File.Exists(path))
                {
                    using var doc = JsonDocument.Parse(File.ReadAllText(path), new JsonDocumentOptions { MaxDepth = 24 });
                    _root = doc.RootElement.Clone();
                    _loaded = _root.ValueKind == JsonValueKind.Object;
                }
            }
            catch (Exception ex) when (ex is JsonException or IOException)
            {
                _loaded = false;
            }
        }

        public bool Loaded => _loaded;

        public sealed class Reading
        {
            public string Title { get; set; } = string.Empty;
            public string What { get; set; } = string.Empty;
            public string NormalText { get; set; } = string.Empty;
            public string Note { get; set; } = string.Empty;
            /// <summary>none, normal, high or low</summary>
            public string Verdict { get; set; } = "none";
            public string VerdictText { get; set; } = string.Empty;
            public string Means { get; set; } = string.Empty;
            public List<string> Causes { get; set; } = new();
            public List<string> Check { get; set; } = new();
            public string Urgency { get; set; } = string.Empty;
            /// <summary>When the figure is fine: what a problem on either side would look like.</summary>
            public List<string> Watch { get; set; } = new();
            public string Extra { get; set; } = string.Empty;
        }

        public sealed class Steps
        {
            public List<string> First { get; set; } = new();
            public List<string> Causes { get; set; } = new();
            /// <summary>now, soon, watch or empty</summary>
            public string Urgency { get; set; } = string.Empty;
            public string UrgencyText { get; set; } = string.Empty;
            public string Fallback { get; set; } = string.Empty;
            public bool Any => First.Count > 0 || Causes.Count > 0;
        }

        private static string Str(JsonElement e, string name) =>
            e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? string.Empty : string.Empty;

        private static List<string> List(JsonElement e, string name)
        {
            var list = new List<string>();
            if (e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Array)
            {
                foreach (var x in v.EnumerateArray())
                {
                    if (x.ValueKind == JsonValueKind.String && x.GetString() is string s)
                    {
                        list.Add(s);
                    }
                }
            }
            return list;
        }

        private static double? Num(JsonElement e, string name) =>
            e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : null;

        private string Figures(string text, CanaryFormat format) =>
            Figure.Replace(text ?? string.Empty, m => double.TryParse(m.Groups[1].Value, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double v)
                ? format.Value(v, m.Groups[2].Value, Decimals(v)) : m.Value);

        private static int Decimals(double v) => Math.Abs(v - Math.Round(v)) < 1e-9 ? 0 : 1;

        private string UrgencyText(string key)
        {
            if (!_loaded || string.IsNullOrEmpty(key) || !_root.TryGetProperty("urgency", out var u))
            {
                return string.Empty;
            }
            return Str(u, key);
        }

        private JsonElement? Entry(string id)
        {
            if (!_loaded || !_root.TryGetProperty("signals", out var signals) || signals.ValueKind != JsonValueKind.Object)
            {
                return null;
            }
            if (!signals.TryGetProperty(id, out var e))
            {
                return null;
            }
            for (int depth = 0; depth < 4 && Str(e, "ref") is { Length: > 0 } r; depth++)
            {
                if (!signals.TryGetProperty(r, out e))
                {
                    return null;
                }
            }
            return e;
        }

        /// <summary>
        /// One reading explained against one drive's figures (metric, as the device recorded them).
        /// <paramref name="warm"/> says whether the engine got warm on that drive, when known.
        /// </summary>
        public Reading Explain(string id, string name, string? unit, int dec, CanarySignalStats? stats, bool? warm, CanaryFormat format)
        {
            var x = new Reading { Title = string.IsNullOrEmpty(name) ? id : name };
            var found = Entry(id);
            if (found is not JsonElement e)
            {
                x.What = _loaded && _root.TryGetProperty("fallback", out var fb) ? Str(fb, "signal") : string.Empty;
                return x;
            }
            x.What = Figures(Str(e, "what"), format);
            x.Extra = Figures(Str(e, "extra"), format);
            string F(double v) => format.Value(v, unit, dec);
            if (e.TryGetProperty("normal", out var n) && n.ValueKind == JsonValueKind.Object && Num(n, "lo") is double lo && Num(n, "hi") is double hi)
            {
                string when = Str(n, "when");
                x.NormalText = $"Usually {F(lo)} to {F(hi)}{(when.Length > 0 ? " " + when : string.Empty)}.";
                x.Note = Figures(Str(n, "note"), format);
                string basis = Str(n, "basis") is { Length: > 0 } b ? b : "avg";
                double? v = stats == null || stats.N < 1 ? null : basis switch
                {
                    "max" => stats.Max,
                    "min" => stats.Min,
                    "absmax" => Math.Max(Math.Abs(stats.Min), Math.Abs(stats.Max)),
                    _ => stats.Avg,
                };
                if (v != null && Str(n, "gate") == "warm" && warm == false)
                {
                    x.VerdictText = "The usual range applies once the engine is warm, and it did not get warm on this drive.";
                    v = null;
                }
                if (v is double figure && double.IsFinite(figure))
                {
                    string word = basis switch { "max" => "highest", "min" => "lowest", "absmax" => "largest", _ => "average" };
                    string side = figure > hi ? "high" : figure < lo ? "low" : "normal";
                    if (side != "normal" && !(e.TryGetProperty(side, out var has) && has.ValueKind == JsonValueKind.Object))
                    {
                        side = "normal";
                    }
                    x.Verdict = side;
                    x.VerdictText = $"On this drive the {word} figure was {F(figure)}." + side switch
                    {
                        "high" => " That is above the usual range.",
                        "low" => " That is below the usual range.",
                        _ => " That is within the usual range.",
                    };
                    if (side != "normal")
                    {
                        var s = e.GetProperty(side);
                        x.Means = Figures(Str(s, "means"), format);
                        x.Causes = List(s, "causes").Select(t => Figures(t, format)).ToList();
                        x.Check = List(s, "check").Select(t => Figures(t, format)).ToList();
                        x.Urgency = Figures(Str(s, "urgency"), format);
                    }
                }
            }
            if (x.Verdict is "none" or "normal")
            {
                foreach (var side in new[] { "high", "low" })
                {
                    if (e.TryGetProperty(side, out var s) && Str(s, "means") is { Length: > 0 } means)
                    {
                        x.Watch.Add(Figures(means, format));
                    }
                }
            }
            return x;
        }

        /// <summary>What to check first for a check, and how soon.</summary>
        public Steps Check(string checkId, CanaryFormat format)
        {
            var steps = new Steps();
            if (_loaded && _root.TryGetProperty("checks", out var checks) && checks.ValueKind == JsonValueKind.Object && checks.TryGetProperty(checkId, out var c))
            {
                steps.First = List(c, "first").Select(t => Figures(t, format)).ToList();
                steps.Urgency = Str(c, "urgency");
                steps.UrgencyText = UrgencyText(steps.Urgency);
            }
            return steps;
        }

        /// <summary>Likely causes and first steps for a trouble code.</summary>
        public Steps Code(string code, CanaryFormat format)
        {
            var steps = new Steps();
            if (_loaded && _root.TryGetProperty("codes", out var codes) && codes.ValueKind == JsonValueKind.Object && codes.TryGetProperty((code ?? string.Empty).ToUpperInvariant(), out var d))
            {
                steps.Causes = List(d, "causes").Select(t => Figures(t, format)).ToList();
                steps.First = List(d, "check").Select(t => Figures(t, format)).ToList();
                steps.Urgency = Str(d, "urgency");
                steps.UrgencyText = UrgencyText(steps.Urgency);
            }
            else if (_loaded && _root.TryGetProperty("fallback", out var fb))
            {
                steps.Fallback = Str(fb, "code");
            }
            return steps;
        }
    }
}
