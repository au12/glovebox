using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace CarCareTracker.Canary
{
    /// <summary>One safety recall from NHTSA.</summary>
    public sealed class CanaryRecall
    {
        public string Campaign { get; set; } = string.Empty;
        public string Component { get; set; } = string.Empty;
        public string Summary { get; set; } = string.Empty;
        public string Consequence { get; set; } = string.Empty;
        public string Remedy { get; set; } = string.Empty;
        public string Date { get; set; } = string.Empty;
        public bool ParkIt { get; set; }
    }

    /// <summary>The last recall check of a car, kept in data/canary/recalls.</summary>
    public sealed class CanaryRecallCheck
    {
        public long CheckedAt { get; set; }
        public string Make { get; set; } = string.Empty;
        public string Model { get; set; } = string.Empty;
        public int Year { get; set; }
        /// <summary>"vin" when the model came from decoding the VIN CANary read, "vehicle" from the vehicle's own fields.</summary>
        public string Source { get; set; } = string.Empty;
        public string? Error { get; set; }
        public List<CanaryRecall> Recalls { get; set; } = new();
        /// <summary>Campaigns the owner has already been told about, so only new ones are announced.</summary>
        public List<string> Announced { get; set; } = new();
    }

    /// <summary>
    /// Recall lookup with NHTSA's public API (United States). Only the first 11 characters of the VIN are
    /// sent (maker, model, year and plant; not the car's serial number), or the year, make and model.
    /// Runs when asked, and once a month for cars with CANary. Part of CANary, so nothing is looked up or
    /// written while CANary is off.
    /// </summary>
    public sealed class CanaryRecalls
    {
        private readonly string _dir;
        private readonly IHttpClientFactory _http;
        private static readonly JsonSerializerOptions Json = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

        public CanaryRecalls(string canaryDir, IHttpClientFactory http)
        {
            _dir = Path.Combine(canaryDir, "recalls");
            _http = http;
        }

        private string FileFor(int vehicleId) => Path.Combine(_dir, $"{vehicleId}.json");

        public CanaryRecallCheck? Get(int vehicleId)
        {
            try
            {
                var path = FileFor(vehicleId);
                return File.Exists(path) ? JsonSerializer.Deserialize<CanaryRecallCheck>(File.ReadAllText(path), Json) : null;
            }
            catch (Exception)
            {
                return null;
            }
        }

        private void Save(int vehicleId, CanaryRecallCheck check)
        {
            Directory.CreateDirectory(_dir);
            var tmp = FileFor(vehicleId) + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(check, Json));
            File.Move(tmp, FileFor(vehicleId), true);
        }

        public void Delete(int vehicleId)
        {
            try { File.Delete(FileFor(vehicleId)); } catch (IOException) { }
        }

        /// <summary>Is the last check older than a month (or missing)?</summary>
        public bool Due(int vehicleId)
        {
            var last = Get(vehicleId);
            return last == null || DateTimeOffset.UtcNow.ToUnixTimeSeconds() - last.CheckedAt > 30L * 86400;
        }

        /// <summary>Looks the car up now. Returns the saved result, with Error set if NHTSA couldn't be reached.</summary>
        public async Task<CanaryRecallCheck> CheckAsync(int vehicleId, int year, string make, string model, string? vin)
        {
            var previous = Get(vehicleId);
            var check = new CanaryRecallCheck { CheckedAt = DateTimeOffset.UtcNow.ToUnixTimeSeconds(), Year = year, Make = make, Model = model, Source = "vehicle", Announced = previous?.Announced ?? new() };
            var client = _http.CreateClient();
            client.Timeout = TimeSpan.FromSeconds(20);
            try
            {
                if (!string.IsNullOrWhiteSpace(vin) && vin.Length == 17)
                {
                    /* the first 11 characters: enough for the model and year, without the serial number */
                    using var decoded = JsonDocument.Parse(await client.GetStringAsync($"https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/{Uri.EscapeDataString(vin[..11])}?format=json"));
                    if (decoded.RootElement.TryGetProperty("Results", out var results) && results.GetArrayLength() > 0)
                    {
                        var r = results[0];
                        string S(string name) => r.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() ?? string.Empty : string.Empty;
                        if (S("Make").Length > 0 && S("Model").Length > 0 && int.TryParse(S("ModelYear"), out int y))
                        {
                            check.Make = S("Make");
                            check.Model = S("Model");
                            check.Year = y;
                            check.Source = "vin";
                        }
                    }
                }
                if (check.Year <= 0 || string.IsNullOrWhiteSpace(check.Make) || string.IsNullOrWhiteSpace(check.Model))
                {
                    check.Error = "The car's year, make and model are needed to look up recalls.";
                }
                else
                {
                    var url = $"https://api.nhtsa.gov/recalls/recallsByVehicle?make={Uri.EscapeDataString(check.Make)}&model={Uri.EscapeDataString(check.Model)}&modelYear={check.Year}";
                    using var doc = JsonDocument.Parse(await client.GetStringAsync(url));
                    if (doc.RootElement.TryGetProperty("results", out var list) && list.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var r in list.EnumerateArray())
                        {
                            string S(string name) => r.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() ?? string.Empty : string.Empty;
                            check.Recalls.Add(new CanaryRecall
                            {
                                Campaign = S("NHTSACampaignNumber"),
                                Component = S("Component"),
                                Summary = S("Summary"),
                                Consequence = S("Consequence"),
                                Remedy = S("Remedy"),
                                Date = DateTime.TryParseExact(S("ReportReceivedDate"), "dd/MM/yyyy", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d.ToString("yyyy-MM-dd") : S("ReportReceivedDate"),
                                ParkIt = r.TryGetProperty("parkIt", out var park) && park.ValueKind == JsonValueKind.True
                            });
                        }
                    }
                    check.Recalls = check.Recalls.OrderByDescending(x => x.Date).ToList();
                }
            }
            catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or JsonException)
            {
                check.Error = "NHTSA's recall service couldn't be reached. Try again later.";
                if (previous != null)
                {
                    check.Recalls = previous.Recalls; /* keep what we knew */
                }
            }
            Save(vehicleId, check);
            return check;
        }

        /// <summary>Recalls not announced yet; marks them announced.</summary>
        public List<CanaryRecall> TakeNew(int vehicleId)
        {
            var check = Get(vehicleId);
            if (check == null || check.Error != null)
            {
                return new();
            }
            var fresh = check.Recalls.Where(r => r.Campaign.Length > 0 && !check.Announced.Contains(r.Campaign)).ToList();
            if (fresh.Count > 0)
            {
                check.Announced.AddRange(fresh.Select(r => r.Campaign));
                Save(vehicleId, check);
            }
            return fresh;
        }
    }
}
