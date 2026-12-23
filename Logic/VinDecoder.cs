using System.Collections.Concurrent;
using System.Globalization;
using System.Text.Json;
using CarCareTracker.Helper;

namespace CarCareTracker.Logic
{
    /// <summary>What a VIN says about a car.</summary>
    public sealed class VinDetails
    {
        public string Vin { get; set; } = string.Empty;
        /// <summary>A whole VIN of 17 characters, rather than an older chassis number or something half typed.</summary>
        public bool Whole { get; set; }
        /// <summary>False: the ninth character is wrong for a North American car, so something was mistyped. Null: it says nothing.</summary>
        public bool? CheckDigit { get; set; }
        public int Year { get; set; }
        public string Make { get; set; } = string.Empty;
        public string Model { get; set; } = string.Empty;
        public string Trim { get; set; } = string.Empty;
        public string Body { get; set; } = string.Empty;
        public string Engine { get; set; } = string.Empty;
        public string Drive { get; set; } = string.Empty;
        /// <summary>"Gasoline", "Diesel", "Electric", or empty.</summary>
        public string Fuel { get; set; } = string.Empty;
        /// <summary>"nhtsa" when it was looked up, "vin" for what the VIN says by itself.</summary>
        public string Source { get; set; } = "vin";

        /// <summary>The finer points in one line, for someone who has to recognise the car.</summary>
        public string Summary => string.Join(", ", new[] { Trim, Body, Engine, Drive }.Where(x => x.Length > 0));
    }

    /// <summary>
    /// Looks a VIN up: year, make, model and what else is known of it, from NHTSA's public vPIC service (United States;
    /// it knows many cars sold elsewhere too). Only the first 11 characters are sent, which are the same for every car of
    /// that model from that plant; the serial number never leaves the server. Without an answer, the maker and model year
    /// the VIN itself gives.
    /// </summary>
    public sealed class VinDecoder
    {
        private readonly IHttpClientFactory _http;
        private readonly ILogger<VinDecoder> _logger;
        private readonly ConcurrentDictionary<string, VinDetails> _known = new();

        public VinDecoder(IHttpClientFactory http, ILogger<VinDecoder> logger)
        {
            _http = http;
            _logger = logger;
        }

        /// <summary>What the VIN says by itself, at once and offline.</summary>
        public static VinDetails Offline(string vin) => new()
        {
            Vin = vin,
            Whole = Vin.IsFull(vin),
            CheckDigit = Vin.CheckDigit(vin),
            Year = Vin.Year(vin) ?? 0,
            Make = Vin.Maker(vin) ?? string.Empty
        };

        public async Task<VinDetails> LookUpAsync(string text, CancellationToken stop = default)
        {
            string vin = Vin.Clean(text);
            var details = Offline(vin);
            if (!details.Whole)
            {
                return details;
            }
            string model = vin[..11];
            if (!_known.TryGetValue(model, out var found))
            {
                found = await AskAsync(model, stop);
                if (found == null)
                {
                    return details;
                }
                if (_known.Count > 2000) _known.Clear();
                _known[model] = found;
            }
            details.Year = found.Year > 0 ? found.Year : details.Year;
            details.Make = found.Make.Length > 0 ? found.Make : details.Make;
            details.Model = found.Model;
            details.Trim = found.Trim;
            details.Body = found.Body;
            details.Engine = found.Engine;
            details.Drive = found.Drive;
            details.Fuel = found.Fuel;
            details.Source = found.Model.Length > 0 || found.Make.Length > 0 ? "nhtsa" : "vin";
            return details;
        }

        private async Task<VinDetails?> AskAsync(string model, CancellationToken stop)
        {
            try
            {
                var client = _http.CreateClient();
                client.Timeout = TimeSpan.FromSeconds(8);
                string answer = await client.GetStringAsync($"https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/{Uri.EscapeDataString(model)}?format=json", stop);
                return Read(answer);
            }
            catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or JsonException)
            {
                _logger.LogInformation($"The VIN service gave no answer: {ex.GetType().Name}");
                return null;
            }
        }

        /// <summary>vPIC's answer, tidied: it shouts its makes and spells out everything else.</summary>
        public static VinDetails? Read(string json)
        {
            using var doc = JsonDocument.Parse(json);
            if (!doc.RootElement.TryGetProperty("Results", out var results) || results.ValueKind != JsonValueKind.Array || results.GetArrayLength() == 0)
            {
                return null;
            }
            var r = results[0];
            string S(string name) => r.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.String && p.GetString() is { } s && s is not "Not Applicable" ? s.Trim() : string.Empty;
            var d = new VinDetails
            {
                Year = int.TryParse(S("ModelYear"), NumberStyles.None, CultureInfo.InvariantCulture, out int y) && y is > 1900 and < 2100 ? y : 0,
                Make = MakeName(S("Make")),
                Model = S("Model"),
                Trim = One(S("Trim")).Length > 0 ? One(S("Trim")) : One(S("Series")),
                Body = Body(S("BodyClass")),
                Drive = Drive(S("DriveType")),
                Fuel = Fuel(S("FuelTypePrimary"), S("ElectrificationLevel"))
            };
            var engine = new List<string>();
            if (double.TryParse(S("DisplacementL"), NumberStyles.Float, CultureInfo.InvariantCulture, out double litres) && litres is > 0.2 and < 20)
            {
                engine.Add($"{litres.ToString("0.0", CultureInfo.InvariantCulture)} L");
            }
            if (int.TryParse(S("EngineCylinders"), NumberStyles.None, CultureInfo.InvariantCulture, out int cylinders) && cylinders is > 0 and <= 16)
            {
                engine.Add($"{cylinders} cylinders");
            }
            if (S("Turbo").StartsWith("Yes", StringComparison.OrdinalIgnoreCase))
            {
                engine.Add("turbo");
            }
            d.Engine = string.Join(", ", engine);
            if (d.Trim.Equals(d.Model, StringComparison.OrdinalIgnoreCase)) d.Trim = string.Empty;
            return d;
        }

        /// <summary>A trim level only when it is one: "Two Eco/Three/Four" is a list of what it could be, and "4-series" is no trim.</summary>
        private static string One(string trim) => trim.IndexOfAny(new[] { '/', ',' }) >= 0 || trim.EndsWith("series", StringComparison.OrdinalIgnoreCase) ? string.Empty : trim;

        private static string MakeName(string make)
        {
            if (make.Length == 0)
            {
                return string.Empty;
            }
            string upper = make.ToUpperInvariant();
            return upper switch
            {
                "BMW" or "GMC" or "MINI" or "BYD" or "MG" or "KTM" or "SRT" or "DS" => upper,
                "MCLAREN" => "McLaren",
                "SKODA" => "Škoda",
                "SEAT" => "SEAT",
                _ => string.Join("-", make.Split('-').Select(p => string.Join(" ", p.Split(' ').Select(w => w.Length == 0 ? w : char.ToUpperInvariant(w[0]) + w[1..].ToLowerInvariant()))))
            };
        }

        /// <summary>"Sport Utility Vehicle [SUV]/Multipurpose Vehicle [MPV]" is an SUV to everyone else.</summary>
        private static string Body(string body)
        {
            if (body.Contains("SUV", StringComparison.OrdinalIgnoreCase)) return "SUV";
            if (body.StartsWith("Sedan", StringComparison.OrdinalIgnoreCase)) return "Sedan";
            if (body.StartsWith("Hatchback", StringComparison.OrdinalIgnoreCase)) return "Hatchback";
            if (body.StartsWith("Convertible", StringComparison.OrdinalIgnoreCase)) return "Convertible";
            int slash = body.IndexOf('/');
            return slash > 0 ? body[..slash].Trim() : body;
        }

        private static string Drive(string drive)
        {
            string d = drive.ToUpperInvariant();
            return d.StartsWith("AWD") ? "all-wheel drive" : d.StartsWith("4WD") || d.StartsWith("4X4") ? "four-wheel drive"
                : d.StartsWith("FWD") ? "front-wheel drive" : d.StartsWith("RWD") ? "rear-wheel drive" : string.Empty;
        }

        private static string Fuel(string fuel, string electric)
        {
            if (fuel.StartsWith("Electric", StringComparison.OrdinalIgnoreCase) || electric.StartsWith("BEV", StringComparison.OrdinalIgnoreCase)) return "Electric";
            if (fuel.StartsWith("Diesel", StringComparison.OrdinalIgnoreCase)) return "Diesel";
            return fuel.StartsWith("Gasoline", StringComparison.OrdinalIgnoreCase) || fuel.StartsWith("Ethanol", StringComparison.OrdinalIgnoreCase) || fuel.StartsWith("Flexible", StringComparison.OrdinalIgnoreCase) ? "Gasoline" : string.Empty;
        }
    }
}
