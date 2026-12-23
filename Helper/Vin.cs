using CarCareTracker.Models;

namespace CarCareTracker.Helper
{
    /// <summary>
    /// The vehicle identification number: tidying what someone typed, scanned or a car reported, and what it says by
    /// itself. Seventeen characters since 1981 (ISO 3779, 49 CFR 565); older cars have shorter chassis numbers, which are
    /// kept as they are and never matched automatically. The maker and year table is the apps' `VinGuess` too
    /// (Kotlin and Swift); change all three together.
    /// </summary>
    public static class Vin
    {
        /// <summary>The longest chassis number kept. Real ones have 17 characters or fewer.</summary>
        public const int MaxLength = 20;

        private static readonly (string Key, string Name, string[] Codes)[] Makers =
        {
            ("bmw", "BMW", new[] { "WBA", "WBS", "WBY", "WBX", "WB1", "WB3", "WB4", "WB5", "4US", "5UX", "5YM", "5UJ", "3MW", "3MF", "X4X" }),
            ("mini", "MINI", new[] { "WMW", "WMZ" }),
            ("volkswagen", "Volkswagen", new[] { "WVW", "WVG", "WV1", "WV2", "WV3", "1VW", "1V2", "2V4", "2V8", "3VW", "3VV", "9BW", "LFV", "LSV" }),
            ("audi", "Audi", new[] { "WAU", "WUA", "WA1", "TRU", "93U" }),
            ("skoda", "Škoda", new[] { "TMB" }), ("seat", "SEAT", new[] { "VSS" }), ("porsche", "Porsche", new[] { "WP0", "WP1" }),
            ("mercedes", "Mercedes-Benz", new[] { "WDB", "WDC", "WDD", "WDF", "W1K", "W1N", "W1V", "W1W", "W1Y", "4JG", "55S", "8BM" }),
            ("toyota", "Toyota", new[] { "JTD", "JTE", "JTK", "JTL", "JTM", "JTN", "JT2", "JT3", "JT4", "JT5", "JT6", "JT7", "JT8", "4T1", "4T3", "4T4", "5TB", "5TD", "5TE", "5TF", "5TY", "5YF", "2T1", "2T3", "3TM", "3TY", "7MU", "SB1", "VNK" }),
            ("lexus", "Lexus", new[] { "JTH", "JTJ", "2T2", "58A" }),
            ("honda", "Honda", new[] { "JHM", "JHL", "1HG", "19X", "2HG", "2HK", "2HJ", "3CZ", "5FN", "5FP", "5J6", "7FA", "SHH", "SHS" }),
            ("acura", "Acura", new[] { "JH4", "19U", "5J8" }),
            ("ford", "Ford", new[] { "1FA", "1FB", "1FC", "1FD", "1FM", "1FT", "2FA", "2FM", "2FT", "3FA", "3FM", "3FT", "WF0", "NM0", "MAJ" }),
            ("lincoln", "Lincoln", new[] { "1LN", "2LM", "3LN", "5LM" }),
            ("chevrolet", "Chevrolet", new[] { "1G1", "1GC", "1GN", "1GB", "2G1", "2GN", "3G1", "3GC", "3GN", "KL1", "KL7", "KL8" }),
            ("gmc", "GMC", new[] { "1GK", "1GT", "2GK", "2GT", "3GK", "3GT" }), ("cadillac", "Cadillac", new[] { "1G6", "1GY", "3GY" }), ("buick", "Buick", new[] { "1G4", "2G4", "5GA", "KL4", "LRB" }),
            ("nissan", "Nissan", new[] { "JN1", "JN8", "1N4", "1N6", "3N1", "3N6", "3N8", "5N1", "KNM" }), ("infiniti", "Infiniti", new[] { "JNK", "JNR", "3PC", "5N3" }),
            ("hyundai", "Hyundai", new[] { "KMH", "KM8", "5NM", "5NP", "5NT", "3KP" }), ("kia", "Kia", new[] { "KNA", "KND", "5XX", "5XY", "3KM" }), ("genesis", "Genesis", new[] { "KMT", "KMU" }),
            ("mazda", "Mazda", new[] { "JM1", "JM3", "JM7", "1YV", "3MZ", "3MV", "3MY", "4F2", "4F4", "7MM" }),
            ("subaru", "Subaru", new[] { "JF1", "JF2", "4S3", "4S4", "4S6" }), ("volvo", "Volvo", new[] { "YV1", "YV4", "7JR", "7JD", "LYV", "LVY" }),
            ("jeep", "Jeep", new[] { "1C4", "1J4", "1J8", "3C4", "ZAC" }), ("ram", "Ram", new[] { "1C6", "3C6", "3C7" }), ("dodge", "Dodge", new[] { "1B3", "1C3", "1D7", "2B3", "2C3", "2D3", "3D7" }), ("chrysler", "Chrysler", new[] { "2C4", "2C8" }),
            ("tesla", "Tesla", new[] { "5YJ", "7SA", "LRW", "XP7" }), ("mitsubishi", "Mitsubishi", new[] { "JA3", "JA4", "4A3", "4A4", "ML3" }), ("land rover", "Land Rover", new[] { "SAL" }), ("jaguar", "Jaguar", new[] { "SAJ", "SAD" }),
            ("fiat", "Fiat", new[] { "ZFA", "3C3" }), ("alfa", "Alfa Romeo", new[] { "ZAR", "ZAS" }), ("renault", "Renault", new[] { "VF1" }), ("peugeot", "Peugeot", new[] { "VF3" }), ("citroen", "Citroën", new[] { "VF7" }), ("opel", "Opel", new[] { "W0L", "W0V" }),
        };
        private const string YearCodes = "ABCDEFGHJKLMNPRSTVWXY123456789";

        /// <summary>
        /// What someone typed, pasted or scanned, as it is kept: capitals and digits only. A barcode on an imported car's
        /// label begins with an extra I, which no VIN contains.
        /// </summary>
        public static string Clean(string? text)
        {
            if (string.IsNullOrWhiteSpace(text))
            {
                return string.Empty;
            }
            var kept = new string(text.ToUpperInvariant().Where(c => c is (>= 'A' and <= 'Z') or (>= '0' and <= '9')).ToArray());
            if (kept.Length == 18 && kept[0] == 'I')
            {
                kept = kept[1..];
            }
            return kept.Length > MaxLength ? kept[..MaxLength] : kept;
        }

        private static bool Allowed(char c) => c is (>= '0' and <= '9') or (>= 'A' and <= 'Z') and not ('I' or 'O' or 'Q');

        /// <summary>A whole VIN: 17 characters without I, O or Q, and no filler such as all ones.</summary>
        public static bool IsFull(string? vin) => vin is { Length: 17 } && vin.All(Allowed) && vin.Distinct().Count() >= 5;

        public static bool Same(string? a, string? b) => IsFull(a) && string.Equals(a, b, StringComparison.Ordinal);

        /// <summary>
        /// Whether the ninth character is right. North America (first character 1 to 5) and China (L) require it; elsewhere
        /// it is often a filler, so there the answer is null: it says nothing.
        /// </summary>
        public static bool? CheckDigit(string? vin)
        {
            if (!IsFull(vin) || !(vin![0] is >= '1' and <= '5' || vin[0] == 'L'))
            {
                return null;
            }
            return vin[8] == ExpectedCheckDigit(vin);
        }

        public static char ExpectedCheckDigit(string vin)
        {
            const string letters = "ABCDEFGHJKLMNPRSTUVWXYZ", values = "12345678123457923456789";
            int[] weights = { 8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2 };
            int sum = 0;
            for (int i = 0; i < 17; i++)
            {
                char c = vin[i];
                sum += (char.IsDigit(c) ? c - '0' : values[letters.IndexOf(c)] - '0') * weights[i];
            }
            int rest = sum % 11;
            return rest == 10 ? 'X' : (char)('0' + rest);
        }

        private static (string Key, string Name)? MakerOf(string? vin)
        {
            if (!IsFull(vin))
            {
                return null;
            }
            string code = vin![..3];
            foreach (var (key, name, codes) in Makers)
            {
                if (codes.Contains(code))
                {
                    return (key, name);
                }
            }
            return null;
        }

        /// <summary>Who made the car ("Volkswagen"), when the first three characters say so.</summary>
        public static string? Maker(string? vin) => MakerOf(vin)?.Name;

        /// <summary>The model years the tenth character can stand for (it repeats every 30 years), newest first; empty when it says nothing.</summary>
        public static int[] Years(string? vin)
        {
            int i = IsFull(vin) ? YearCodes.IndexOf(vin![9]) : -1;
            return i < 0 ? Array.Empty<int>() : new[] { 2010 + i, 1980 + i };
        }

        /// <summary>
        /// The model year, when it can only be one: cars sold in North America say with their seventh character which of the
        /// two it is, and no car is from more than a year ahead.
        /// </summary>
        public static int? Year(string? vin, DateTime? today = null)
        {
            var years = Years(vin);
            if (years.Length == 0)
            {
                return null;
            }
            int limit = (today ?? DateTime.Today).Year + 1;
            if (years[0] > limit)
            {
                return years[1];
            }
            if (vin![0] is >= '1' and <= '5')
            {
                return char.IsLetter(vin[6]) ? years[0] : years[1];
            }
            return years[0];
        }

        /// <summary>
        /// Whether this VIN can be of a car entered with that year and make: false only when the VIN's maker or year says
        /// otherwise. What the VIN doesn't say, or nobody entered, contradicts nothing.
        /// </summary>
        public static bool Fits(string? vin, int year, string? make)
        {
            if (MakerOf(vin) is { } maker && !string.IsNullOrWhiteSpace(make) && !SameMake(maker.Key, make))
            {
                return false;
            }
            var years = Years(vin);
            /* a model year and the year someone remembers often differ by one */
            return years.Length == 0 || year <= 0 || !SaysYear(vin!) || years.Any(y => Math.Abs(y - year) <= 1);
        }

        /// <summary>The tenth character is the model year only where the law asks for it; European makers use it elsewhere too, but not all of them.</summary>
        private static bool SaysYear(string vin) => vin[0] is >= '1' and <= '5' or 'L' or 'J' or 'K' || MakerOf(vin)?.Key is "bmw" or "mini" or "volkswagen" or "audi" or "porsche" or "volvo";

        private static bool SameMake(string key, string make)
        {
            string m = make.Trim().ToLowerInvariant();
            return m.Contains(key) || key.Contains(m) || (key == "volkswagen" && m == "vw") || (key == "mercedes" && m.StartsWith("merc")) || (key == "chevrolet" && m.StartsWith("chev"))
                || (key == "skoda" && m.StartsWith("škoda")) || (key == "citroen" && m.StartsWith("citro")) || (key == "land rover" && m.Contains("rover"));
        }

        /// <summary>
        /// The one car of these it can be, by maker and model year alone; null when it can be several, or none.
        /// Stricter than <see cref="Fits"/>: it takes a match, not just the absence of a contradiction.
        /// </summary>
        public static T? Guess<T>(string? vin, IEnumerable<T> cars, Func<T, (int Year, string Make)> of) where T : class
        {
            if (MakerOf(vin) is not { } maker)
            {
                return null;
            }
            var same = cars.Where(c => !string.IsNullOrWhiteSpace(of(c).Make) && SameMake(maker.Key, of(c).Make)).ToList();
            var years = Years(vin);
            var right = same.Where(c => years.Contains(of(c).Year)).ToList();
            return right.Count == 1 ? right[0] : years.Length == 0 && same.Count == 1 ? same[0] : null;
        }

        /// <summary>How many characters two whole VINs differ in; 17 when one of them isn't whole.</summary>
        public static int Distance(string? a, string? b)
        {
            if (!IsFull(a) || !IsFull(b))
            {
                return 17;
            }
            int n = 0;
            for (int i = 0; i < 17; i++)
            {
                if (a![i] != b![i]) n++;
            }
            return n;
        }

        /* ───── the VIN of a vehicle ───── */

        private static bool IsVinField(ExtraField f) => f.Name != null && new string(f.Name.Where(char.IsLetter).ToArray()).ToUpperInvariant() is "VIN" or "VINNUMBER" or "VEHICLEIDENTIFICATIONNUMBER" or "FIN" or "FAHRGESTELLNUMMER";

        /// <summary>Where a licence plate would stand, for a vehicle without one.</summary>
        public static string Short(string? vin) => vin is { Length: >= 8 } ? $"VIN …{vin[^6..]}" : vin is { Length: > 0 } ? $"VIN {vin}" : string.Empty;

        /// <summary>A vehicle's VIN: Glovebox's own field, or an extra field called VIN from before there was one. Empty when it has none.</summary>
        public static string Of(Vehicle? v)
        {
            if (v == null)
            {
                return string.Empty;
            }
            /* an extra field is what people edit, here and in LubeLogger: it counts when there is one with something in it */
            var field = Clean((v.ExtraFields ?? new()).FirstOrDefault(IsVinField)?.Value);
            return field.Length > 0 ? field : Clean(v.Vin);
        }

        /// <summary>Whether this vehicle's VIN is kept in an extra field, LubeLogger's way.</summary>
        public static bool InExtraField(Vehicle v) => (v.ExtraFields ?? new()).Any(IsVinField);

        /// <summary>Sets a vehicle's VIN. A VIN kept in an extra field (LubeLogger's way) is kept in step with it.</summary>
        public static void Set(Vehicle v, string? vin)
        {
            v.Vin = Clean(vin);
            if ((v.ExtraFields ?? new()).FirstOrDefault(IsVinField) is { } field)
            {
                field.Value = v.Vin;
            }
        }

        /* ───── the label ───── */

        /// <summary>
        /// The bars of a Code 39 barcode with its start and stop marks, as on the label in a car's door frame: where each
        /// begins and how wide it is, in units of a narrow bar. Total: the barcode's width.
        /// </summary>
        public static List<(double X, double Width)> Barcode(string text, out double total)
        {
            const string characters = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. *";
            /* nine elements each, bar and gap in turn; 1 = wide */
            string[] patterns =
            {
                "000110100", "100100001", "001100001", "101100000", "000110001", "100110000", "001110000", "000100101", "100100100", "001100100",
                "100001001", "001001001", "101001000", "000011001", "100011000", "001011000", "000001101", "100001100", "001001100", "000011100",
                "100000011", "001000011", "101000010", "000010011", "100010010", "001010010", "000000111", "100000110", "001000110", "000010110",
                "110000001", "011000001", "111000000", "010010001", "110010000", "011010000", "010000101", "110000100", "011000100", "010010100"
            };
            const double wide = 2.5, gap = 1;
            var bars = new List<(double, double)>();
            double x = 0;
            foreach (char c in "*" + text + "*")
            {
                int at = characters.IndexOf(c);
                if (at < 0)
                {
                    continue;
                }
                for (int i = 0; i < 9; i++)
                {
                    double w = patterns[at][i] == '1' ? wide : 1;
                    if (i % 2 == 0)
                    {
                        bars.Add((x, w));
                    }
                    x += w;
                }
                x += gap;
            }
            total = x - gap;
            return bars;
        }
    }
}
