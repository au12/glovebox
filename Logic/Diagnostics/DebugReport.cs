using System.Diagnostics;
using System.Globalization;
using System.IO.Compression;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Middleware;

namespace CarCareTracker.Diagnostics
{
    /// <summary>A phone's debug report, sent to this server from the app ("Send to my Glovebox").</summary>
    public sealed record PhoneReport(string Id, string From, DateTimeOffset At, long Bytes);

    /// <summary>
    /// The one file to send when something is wrong: a summary that already says what stands out, the state of the
    /// server and of every CANary as this server sees it, what debug mode recorded, and the reports phones sent here.
    /// People, addresses, keys and the serial part of VINs are left out; people are numbers.
    /// </summary>
    public sealed class DebugReport
    {
        public const long MaxPhoneReport = 48L * 1024 * 1024;
        private const int KeepPhoneReports = 20;
        private static readonly Regex ReportId = new("^[0-9A-Za-z][0-9A-Za-z._-]{5,90}\\.zip$", RegexOptions.Compiled);
        private static readonly JsonSerializerOptions Pretty = new() { WriteIndented = true, PropertyNamingPolicy = JsonNamingPolicy.CamelCase };
        private static readonly DateTime Started = Process.GetCurrentProcess().StartTime.ToUniversalTime();

        private readonly DebugMode _debug;
        private readonly CanaryStore _canary;
        private readonly CanaryKeys _canaryKeys;
        private readonly KeyActivity _activity;
        private readonly IVehicleDataAccess _vehicles;
        private readonly ILoginLogic _login;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly IConfigHelper _config;
        private readonly string _data;

        public DebugReport(DebugMode debug, CanaryStore canary, CanaryKeys canaryKeys, KeyActivity activity, IVehicleDataAccess vehicles,
            ILoginLogic login, IApiKeyRecordDataAccess keys, IConfigHelper config, IWebHostEnvironment env)
        {
            _debug = debug;
            _canary = canary;
            _canaryKeys = canaryKeys;
            _activity = activity;
            _vehicles = vehicles;
            _login = login;
            _keys = keys;
            _config = config;
            _data = Path.Combine(env.ContentRootPath, "data");
        }

        private static string Ago(long unix)
        {
            if (unix <= 0) return "never";
            long s = DateTimeOffset.UtcNow.ToUnixTimeSeconds() - unix;
            return s < 90 ? "just now" : s < 7200 ? $"{s / 60} min ago" : s < 172800 ? $"{s / 3600} h ago" : $"{s / 86400} days ago";
        }
        private static string Utc(long unix) => unix <= 0 ? "-" : DateTimeOffset.FromUnixTimeSeconds(unix).UtcDateTime.ToString("yyyy-MM-dd HH:mm:ss", CultureInfo.InvariantCulture) + "Z";
        private static string Size(long b) => b < 1024 ? $"{b} B" : b < 1024 * 1024 ? $"{b / 1024.0:0.#} KB" : b < 1024L * 1024 * 1024 ? $"{b / 1048576.0:0.#} MB" : $"{b / 1073741824.0:0.#} GB";

        /* ───────── the state, as data ───────── */

        private (long Free, long Total) Disk()
        {
            try
            {
                var d = new DriveInfo(Path.GetFullPath(_data));
                return (d.AvailableFreeSpace, d.TotalSize);
            }
            catch (Exception ex) when (ex is IOException or ArgumentException or UnauthorizedAccessException)
            {
                return (0, 0);
            }
        }

        private string? NotWritable()
        {
            try
            {
                Directory.CreateDirectory(Path.Combine(_data, "glovebox"));
                string probe = Path.Combine(_data, "glovebox", ".probe");
                File.WriteAllText(probe, "ok");
                File.Delete(probe);
                return null;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                return ex.Message;
            }
        }

        private object ServerState()
        {
            var (free, total) = Disk();
            var p = Process.GetCurrentProcess();
            return new
            {
                glovebox = StaticHelper.GloveboxVersion,
                basedOnLubeLogger = StaticHelper.VersionNumber,
                utc = DateTime.UtcNow.ToString("s") + "Z",
                timeZone = TimeZoneInfo.Local.Id,
                culture = CultureInfo.CurrentCulture.Name,
                os = RuntimeInformation.OSDescription,
                architecture = RuntimeInformation.ProcessArchitecture.ToString(),
                dotnet = Environment.Version.ToString(),
                container = File.Exists("/.dockerenv"),
                processors = Environment.ProcessorCount,
                upSeconds = (long)(DateTime.UtcNow - Started).TotalSeconds,
                memoryBytes = p.WorkingSet64,
                managedBytes = GC.GetTotalMemory(false),
                threads = p.Threads.Count,
                disk = new { free, total },
                database = string.IsNullOrWhiteSpace(_config.GetServerPostgresConnection()) ? "LiteDB" : "PostgreSQL",
                databaseBytes = File.Exists(Path.Combine(_data, "cartracker.db")) ? new FileInfo(Path.Combine(_data, "cartracker.db")).Length : 0,
                signIn = _config.GetServerAuthEnabled(),
                singleSignOn = !string.IsNullOrWhiteSpace(_config.GetOpenIDConfig()?.ClientId),
                serverAddressSet = !string.IsNullOrWhiteSpace(_config.GetServerDomain()),
                invariantApi = _config.GetInvariantApi(),
                webSocket = _config.GetWebSocketEnabled(),
                vehicles = _vehicles.GetVehicles().Count,
                debug = new { on = _debug.On, since = _debug.Since, until = _debug.Until, recordedBytes = _debug.Bytes(), droppedLines = _debug.Dropped }
            };
        }

        private sealed record Part(string Drive, bool Packed, long Bytes, DateTime Written);

        private List<Part> Unfinished(int vehicleId)
        {
            string dir = Path.Combine(_data, "canary", $"v{vehicleId}", "trips");
            return !Directory.Exists(dir) ? new() : new DirectoryInfo(dir).EnumerateFiles("*.part")
                .Select(f => new Part(f.Name.Split('.')[0], f.Name.EndsWith(".cnz.part", StringComparison.Ordinal), f.Length, f.LastWriteTimeUtc))
                .OrderByDescending(x => x.Written).ToList();
        }

        private object CanaryState()
        {
            return new
            {
                enabled = _canary.Enabled,
                lastAnalysisError = _canary.LastAnalysisError == null ? null : DebugMode.Clean(_canary.LastAnalysisError),
                /* which car each device is in, and how that was known */
                homes = !_canary.Enabled ? null : _canary.Cars.Homes().Select(h => new
                {
                    device = h.Key,
                    vehicle = h.Value.VehicleId,
                    vin = DebugMode.Clean(h.Value.Vin),
                    seenAt = h.Value.SeenAt,
                    unsure = h.Value.Unsure,
                    stays = h.Value.Stays.Take(10).Select(x => new { vehicle = x.VehicleId, vin = DebugMode.Clean(x.Vin), from = x.From, to = x.To, how = x.How })
                }).ToList(),
                newCars = !_canary.Enabled ? null : _canary.Cars.NewCars().Select(c => new { id = c.Id, vin = DebugMode.Clean(c.Vin), car = c.Name, device = c.Device, since = c.Since, seenAt = c.SeenAt, drives = _canary.TripsSnapshot(c.Id).Count }).ToList(),
                devices = !_canary.Enabled ? null : _canary.Vehicles().Select(id =>
                {
                    var d = _canary.GetDevice(id);
                    var trips = _canary.TripsSnapshot(id);
                    var state = _canaryKeys.State(id);
                    return new
                    {
                        vehicle = id,
                        device = d?.Device,
                        firmware = d?.Fw,
                        board = d?.Board,
                        vin = DebugMode.Clean(d?.Vin),
                        leftAt = d?.LeftAt,
                        unsure = d?.Unsure,
                        state = d?.State,
                        profile = d?.ProfileId,
                        profileHash = d?.ProfileHash,
                        profileHere = d != null && _canary.HasProfile(d.ProfileHash),
                        seenAt = d?.SeenAt,
                        seenThrough = d?.SeenThrough,
                        checkins = d?.Checkins,
                        pendingOnDevice = d?.PendingTrips,
                        storage = d == null ? null : new { free = d.StorageFree, total = d.StorageTotal },
                        batteryV = d?.BatteryV,
                        odometer = new { recorded = d?.LastOdometerRecorded, at = d?.LastOdometerRecordedAt },
                        keyInUse = state.InUse,
                        keyless = state.Keyless,
                        unfinishedUploads = Unfinished(id).Select(x => new { drive = x.Drive, packed = x.Packed, bytes = x.Bytes, lastGrew = x.Written.ToString("s") + "Z" }),
                        drives = trips.OrderByDescending(t => t.ReceivedAt).Take(60).Select(t => new
                        {
                            id = t.Id,
                            start = t.Start,
                            seconds = Math.Round(t.DurationS),
                            km = Math.Round(t.DistanceKm, 1),
                            receivedAt = t.ReceivedAt,
                            rawBytes = t.RawSize,
                            firmware = t.Fw,
                            analysis = t.V,
                            checks = t.Checks.Count,
                            worst = t.Worst.ToString(),
                            vin = t.Vin.Length == 0 ? "none" : DebugMode.Clean(t.Vin),
                            end = t.EndReason
                        })
                    };
                }).ToList()
            };
        }

        private object KeyState()
        {
            var users = _login.GetAllUsers();
            return AppTokens.All(_keys, users.Select(u => u.Id)).Select(k => new
            {
                id = k.Id,
                user = k.UserId,
                kind = AppTokens.KindOf(k.Name).ToString(),
                name = DebugMode.Clean(AppTokens.DisplayName(k.Name)),
                access = AppTokens.Access(k.Permissions),
                lastUsed = _activity.LastSeen(k.Id),
                madeAt = _activity.MadeAt(k.Id)
            }).ToList();
        }

        /* ───────── what the record says about the requests ───────── */

        private static readonly Regex HttpLine = new(@"^(\S+) http id=\S+ (\S+) (\S+) (\d+) ms=(\d+) ", RegexOptions.Compiled);
        private static readonly Regex Variable = new(@"/(\d+|[0-9]{8}T[0-9]{6}Z-[0-9a-f]+|nt-[0-9a-f]+|[0-9a-f]{8}-[0-9a-f-]{27})(?=/|$)", RegexOptions.Compiled);

        private sealed class Route
        {
            public int Count;
            public readonly List<int> Ms = new();
            public readonly SortedDictionary<int, int> Failed = new();
            public string LastFailure = string.Empty;
        }

        private static SortedDictionary<string, Route> Routes(string recorded)
        {
            var routes = new SortedDictionary<string, Route>(StringComparer.Ordinal);
            foreach (var line in recorded.Split('\n'))
            {
                var m = HttpLine.Match(line);
                if (!m.Success)
                {
                    continue;
                }
                string path = m.Groups[3].Value.Split('?')[0];
                string name = m.Groups[2].Value + " " + Variable.Replace(path, "/{id}");
                if (!routes.TryGetValue(name, out var r))
                {
                    routes[name] = r = new Route();
                }
                r.Count++;
                r.Ms.Add(int.Parse(m.Groups[5].Value, CultureInfo.InvariantCulture));
                int status = int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture);
                if (status >= 400)
                {
                    r.Failed[status] = r.Failed.GetValueOrDefault(status) + 1;
                    r.LastFailure = line.Length > 400 ? line[..400] : line;
                }
            }
            return routes;
        }

        /* ───────── the summary ───────── */

        /// <summary>
        /// The one thing that looks fine from every side and isn't: the device checks in, says drives wait, and none of
        /// them comes. Null while that isn't so (just heard from, or one arrived since).
        /// </summary>
        public static string? DrivesNotArriving(CanaryDevice d, long lastArrived)
        {
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (d.PendingTrips <= 0 || lastArrived >= d.SeenAt || now - d.SeenAt < 1800 || d.Checkins < 2)
            {
                return null;
            }
            return $"CANary checks in, but {d.PendingTrips} drive{(d.PendingTrips == 1 ? "" : "s")} it holds {(d.PendingTrips == 1 ? "hasn't" : "haven't")} arrived"
                + (lastArrived > 0 ? $" (the last one came {Ago(lastArrived)})." : " (none ever has).")
                + " Open the Glovebox app in the car: Settings, CANary shows what it's waiting for.";
        }

        /// <summary>What stands out, worst first: each with what it means, in the words someone would use to explain it.</summary>
        public List<(string Level, string Text)> Findings()
        {
            var found = new List<(string, string)>();
            var (free, total) = Disk();
            if (NotWritable() is { } why)
            {
                found.Add(("bad", $"The data folder can't be written ({DebugMode.Clean(why)}). Nothing can be saved."));
            }
            if (total > 0 && free < 300L * 1024 * 1024)
            {
                found.Add(("bad", $"Only {Size(free)} is free where the data is kept."));
            }
            if (!_canary.Enabled)
            {
                found.Add(("info", "CANary is switched off on this server, so it takes no check-ins or drives."));
                return found;
            }
            bool auth = _config.GetServerAuthEnabled();
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            var vehicles = _vehicles.GetVehicles();
            foreach (int id in _canary.Vehicles())
            {
                var d = _canary.GetDevice(id);
                var v = vehicles.FirstOrDefault(x => x.Id == id);
                string car = v == null ? $"vehicle {id}" : CanaryKeys.VehicleName(v);
                if (d == null)
                {
                    continue;
                }
                if (d.LeftAt > 0)
                {
                    found.Add(("info", $"{car}: CANary left this car at {Utc(d.LeftAt)}{(d.LeftTo.Length > 0 ? $" and is in the {d.LeftTo} now" : "")}. What it records there goes to that car."));
                    continue;
                }
                var trips = _canary.TripsSnapshot(id);
                long lastDrive = trips.Select(t => t.ReceivedAt).DefaultIfEmpty(0).Max();
                if (DrivesNotArriving(d, lastDrive) is { } stuck)
                {
                    found.Add(("bad", $"{car}: {stuck}"));
                }
                foreach (var part in Unfinished(id).Where(p => DateTime.UtcNow - p.Written > TimeSpan.FromMinutes(20)).Take(3))
                {
                    found.Add(("warn", $"{car}: drive {part.Drive} stopped arriving at {Size(part.Bytes)}{(part.Packed ? " (packed)" : "")}, {Ago(new DateTimeOffset(part.Written).ToUnixTimeSeconds())}. It goes on from there when CANary or a phone sends more."));
                }
                if (Version.TryParse(d.Fw, out var fw) && fw < new Version(0, 8, 0))
                {
                    found.Add(("warn", $"{car}: CANary runs {d.Fw}. From 0.8.0 the phone collects the drives and delivers them by itself, which is far more dependable. Update it from its page in the app (Settings > Update CANary)."));
                }
                if (auth && _canaryKeys.State(id).Keyless)
                {
                    found.Add(("bad", $"{car}: CANary checks in without a key while sign-in is on, so its own uploads are turned away. Set it up again from the app."));
                }
                if (d.Unsure)
                {
                    found.Add(("warn", $"{car}: CANary was unplugged and hasn't read a VIN since, so it may be in another car. Turning the ignition on settles it, unless the car gives no VIN."));
                }
                if (d.SeenAt > 0 && now - d.SeenAt > 14 * 86400)
                {
                    found.Add(("warn", $"{car}: Glovebox hasn't heard from CANary in {(now - d.SeenAt) / 86400} days."));
                }
            }
            foreach (var c in _canary.Cars.NewCars())
            {
                int waiting = _canary.TripsSnapshot(c.Id).Count;
                found.Add(("warn", $"CANary {c.Device} is in a car that isn't in the garage ({(c.Name.Length > 0 ? c.Name : c.Vin.Length > 0 ? "its maker isn't known" : "it gives no VIN")}). {waiting} drive{(waiting == 1 ? " is" : "s are")} kept for it until someone adds the car."));
            }
            if (_canary.LastAnalysisError is { } bad)
            {
                found.Add(("warn", $"A drive could not be analysed and is kept without its checks: {DebugMode.Clean(bad)}"));
            }
            if (_debug.Dropped > 0)
            {
                found.Add(("info", $"{_debug.Dropped} lines did not fit the record (the server was very busy); it has gaps."));
            }
            return found;
        }

        /// <summary>The summary as text: enough to start with, small enough to paste into a message.</summary>
        public string Summary()
        {
            var sb = new StringBuilder();
            void L(string s = "") => sb.Append(s).Append('\n');
            var (free, total) = Disk();
            var problems = _debug.Problems();
            string recorded = _debug.Recorded(6 * 1024 * 1024);
            L($"# Glovebox server report, {DateTime.UtcNow:yyyy-MM-dd HH:mm}Z");
            L();
            L($"Glovebox {StaticHelper.GloveboxVersion}, {(string.IsNullOrWhiteSpace(_config.GetServerPostgresConnection()) ? "LiteDB" : "PostgreSQL")}, sign-in {(_config.GetServerAuthEnabled() ? "on" : "off")}, "
                + $"{RuntimeInformation.ProcessArchitecture}, up {(long)(DateTime.UtcNow - Started).TotalHours} h, {Size(Process.GetCurrentProcess().WorkingSet64)} memory, {(total > 0 ? Size(free) + " free" : "free space unknown")}, time zone {TimeZoneInfo.Local.Id}.");
            L(_debug.On ? $"Debug mode is on since {Utc(_debug.Since)} (switched on by {_debug.By}), {Size(_debug.Bytes())} recorded."
                : $"Debug mode is off{(_debug.Bytes() > 0 ? $"; {Size(_debug.Bytes())} from before is included" : ", so there is no detailed record")}.");
            L();
            L("## What stands out");
            L();
            var found = Findings();
            foreach (var (level, text) in found)
            {
                L($"- **{(level == "bad" ? "Problem" : level == "warn" ? "Worth a look" : "Note")}:** {text}");
            }
            if (found.Count == 0)
            {
                L("- Nothing. The server sees no problem of its own.");
            }
            if (_canary.Enabled)
            {
                L();
                L("## CANary devices");
                L();
                L("| Car | Firmware | Last heard | Through | Check-ins | Waiting on it | Drives here | Last drive arrived |");
                L("|---|---|---|---|---|---|---|---|");
                var vehicles = _vehicles.GetVehicles();
                foreach (int id in _canary.Vehicles())
                {
                    if (_canary.GetDevice(id) is not { } d)
                    {
                        continue;
                    }
                    var trips = _canary.TripsSnapshot(id);
                    var v = vehicles.FirstOrDefault(x => x.Id == id);
                    L($"| {(v == null ? $"vehicle {id}" : CanaryKeys.VehicleName(v))} | {d.Fw} | {Ago(d.SeenAt)} | {(d.SeenThrough.Length > 0 ? d.SeenThrough : "itself")} | {d.Checkins} | {d.PendingTrips} | {trips.Count} | {Ago(trips.Select(t => t.ReceivedAt).DefaultIfEmpty(0).Max())} |");
                }
            }
            var routes = Routes(recorded);
            if (routes.Count > 0)
            {
                L();
                L("## Requests in the record");
                L();
                L("| Request | Times | Failed | Middle time | Longest |");
                L("|---|---|---|---|---|");
                foreach (var (name, r) in routes.OrderByDescending(x => x.Value.Failed.Values.Sum()).ThenByDescending(x => x.Value.Count).Take(40))
                {
                    r.Ms.Sort();
                    L($"| {name} | {r.Count} | {(r.Failed.Count == 0 ? "" : string.Join(", ", r.Failed.Select(f => $"{f.Value}x {f.Key}")))} | {r.Ms[r.Ms.Count / 2]} ms | {r.Ms[^1]} ms |");
                }
                var failures = routes.Values.Where(r => r.LastFailure.Length > 0).Take(8).ToList();
                if (failures.Count > 0)
                {
                    L();
                    L("The last failure of each:");
                    L();
                    foreach (var r in failures)
                    {
                        L($"    {r.LastFailure}");
                    }
                }
            }
            if (problems.Count > 0)
            {
                L();
                L($"## Newest warnings and errors ({problems.Count} kept since the server started)");
                L();
                foreach (var p in problems.TakeLast(12))
                {
                    L($"    {(p.Length > 300 ? p[..300] + "…" : p)}");
                }
            }
            var reports = PhoneReports();
            if (reports.Count > 0)
            {
                L();
                L("## Reports from phones");
                L();
                foreach (var r in reports.Take(10))
                {
                    L($"- {r.From}, {r.At.UtcDateTime:yyyy-MM-dd HH:mm}Z, {Size(r.Bytes)}: `phones/{r.Id}`");
                }
            }
            return sb.ToString();
        }

        private const string ReadMe = """
            Glovebox debug report. Start with summary.md.

            summary.md        what stands out, the CANary devices, the requests and the newest warnings
            server.json       versions, memory, disk, which settings are set (never their values)
            canary.json       each CANary as this server sees it: check-ins, drives, uploads that stopped half way
            keys.json         phones and keys: names and when each was last used, never the keys
            problems.txt      the newest warnings and errors of the application's log
            server.log        what debug mode recorded: one line an event, UTC, then a category:
                                http    a request: number, address, status, time, sizes, who
                                canary  what a device or a phone delivered and what became of it
                                web     errors and slow pages in a browser
                                log, warn, error   the application's own log
            phones/           reports phones sent to this server; each has a summary.md of its own

            The number of a request (id=) is the same in the phone's record. Passwords, keys, addresses, email
            addresses, people's names and the last six characters of a VIN are left out.
            """;

        /* Names of phones and keys hold people's names ("Sarah's iPhone"), and an account's name may turn up in any
         * line. Words that could be an account's name but say nothing about anyone stay readable. */
        private static readonly Regex Possessive = new(@"\b\p{L}[\p{L}\p{M}-]*(['’]|\\u0027|\\u2019)s\b", RegexOptions.Compiled);
        private static readonly HashSet<string> NotAName = new(StringComparer.OrdinalIgnoreCase)
        {
            "admin", "administrator", "root", "user", "owner", "api", "app", "canary", "glovebox", "phone", "server", "http", "https", "web", "test", "home", "debug", "car",
            "vehicle", "guest", "demo", "log", "error", "warn", "get", "post", "put", "json", "true", "false", "null"
        };

        /// <summary>The text without anyone's name: accounts become "user3", and "Sarah's iPhone" becomes "someone's iPhone".</summary>
        private Func<string, string> WithoutNames(string? me)
        {
            var users = _login.GetAllUsers().Where(u => (u.UserName?.Length ?? 0) >= 3 && !NotAName.Contains(u.UserName!)).ToDictionary(u => u.UserName!, u => u.Id, StringComparer.OrdinalIgnoreCase);
            /* the owner account's name is known only as a hash, so it is taken from whoever asks */
            if (me?.Length >= 3 && !NotAName.Contains(me))
            {
                users.TryAdd(me, -1);
            }
            var names = users.Count == 0 ? null : new Regex(@"(?<![\p{L}\p{N}])(" + string.Join('|', users.Keys.OrderByDescending(n => n.Length).Select(Regex.Escape)) + @")(?![\p{L}\p{N}])", RegexOptions.IgnoreCase);
            return text =>
            {
                text = Possessive.Replace(text, m => m.Value.StartsWith("someone", StringComparison.Ordinal) || CommonPossessive.Contains(m.Value.Split('\'', '’', '\\')[0]) ? m.Value : "someone's");
                return names == null ? text : names.Replace(text, m => users.TryGetValue(m.Value, out int id) ? (id < 0 ? "you" : $"user{id}") : m.Value);
            };
        }

        /* words this server's own texts use with an 's */
        private static readonly HashSet<string> CommonPossessive = new(StringComparer.OrdinalIgnoreCase)
        {
            "car", "CANary", "Glovebox", "device", "phone", "server", "vehicle", "that", "it", "drive", "what", "there", "let", "engine", "week", "today", "one", "cluster", "maker"
        };

        /// <summary>The report's files. <paramref name="logBytes"/> caps the record, which is most of it.</summary>
        public List<(string Name, string Text)> Files(long logBytes, DateTimeOffset? since = null, string? me = null)
        {
            var clean = WithoutNames(me);
            return new List<(string Name, string Text)>
            {
                ("summary.md", Summary()),
                ("server.json", JsonSerializer.Serialize(ServerState(), Pretty)),
                ("canary.json", JsonSerializer.Serialize(CanaryState(), Pretty)),
                ("keys.json", JsonSerializer.Serialize(KeyState(), Pretty)),
                ("problems.txt", string.Join('\n', _debug.Problems())),
                ("server.log", _debug.Recorded(logBytes, since))
            }.Select(f => (f.Name, clean(f.Text))).ToList();
        }

        public void WriteZip(Stream to, bool withPhones, string? me = null)
        {
            using var zip = new ZipArchive(to, ZipArchiveMode.Create, true);
            void Add(string name, string text)
            {
                using var w = new StreamWriter(zip.CreateEntry(name, CompressionLevel.Optimal).Open(), new UTF8Encoding(false));
                w.Write(text);
            }
            Add("README.txt", ReadMe);
            foreach (var (name, text) in Files(40L * 1024 * 1024, null, me))
            {
                Add(name, text);
            }
            if (withPhones)
            {
                long left = 80L * 1024 * 1024;
                foreach (var r in PhoneReports())
                {
                    left -= r.Bytes;
                    if (left < 0 || ReportPath(r.Id) is not { } path)
                    {
                        break;
                    }
                    zip.CreateEntryFromFile(path, "phones/" + r.Id, CompressionLevel.NoCompression);
                }
            }
        }

        /* ───────── reports phones send here ───────── */

        private string ReportsDir => Path.Combine(_data, "glovebox", "reports");

        /// <summary>Keeps a phone's report. Null when it isn't a zip file or is too big.</summary>
        public async Task<string?> SavePhoneReport(Stream body, string from, CancellationToken cancel)
        {
            Directory.CreateDirectory(ReportsDir);
            /* the phone's name can hold a person's, so it isn't in the file's: the admin page reads it from beside it */
            string id = $"{DateTime.UtcNow:yyyyMMdd-HHmmss}-{Guid.NewGuid().ToString("N")[..6]}.zip";
            string path = Path.Combine(ReportsDir, id), tmp = path + ".tmp";
            long total = 0;
            var head = new byte[4];
            try
            {
                await using (var file = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    var buffer = new byte[81920];
                    int n;
                    while ((n = await body.ReadAsync(buffer, cancel)) > 0)
                    {
                        for (int i = 0; i < n && total + i < 4; i++)
                        {
                            head[total + i] = buffer[i];
                        }
                        total += n;
                        if (total > MaxPhoneReport)
                        {
                            return null;
                        }
                        await file.WriteAsync(buffer.AsMemory(0, n), cancel);
                    }
                }
                if (total < 100 || head[0] != 'P' || head[1] != 'K')
                {
                    return null;
                }
                File.Move(tmp, path, true);
                await File.WriteAllTextAsync(path + ".from", AppTokens.Clean(from, "a phone", 40), cancel);
            }
            finally
            {
                if (File.Exists(tmp))
                {
                    File.Delete(tmp);
                }
            }
            foreach (var old in PhoneReports().Skip(KeepPhoneReports))
            {
                DeletePhoneReport(old.Id);
            }
            return id;
        }

        public List<PhoneReport> PhoneReports()
        {
            if (!Directory.Exists(ReportsDir))
            {
                return new();
            }
            return new DirectoryInfo(ReportsDir).EnumerateFiles("*.zip").Where(f => ReportId.IsMatch(f.Name)).OrderByDescending(f => f.Name).Select(f =>
            {
                string from = File.Exists(f.FullName + ".from") ? AppTokens.Clean(File.ReadAllText(f.FullName + ".from"), "a phone", 40) : "a phone";
                return new PhoneReport(f.Name, from, new DateTimeOffset(f.LastWriteTimeUtc, TimeSpan.Zero), f.Length);
            }).ToList();
        }

        public string? ReportPath(string? id) => id != null && ReportId.IsMatch(id) && File.Exists(Path.Combine(ReportsDir, id)) ? Path.Combine(ReportsDir, id) : null;

        public bool DeletePhoneReport(string? id)
        {
            if (ReportPath(id) is not { } path)
            {
                return false;
            }
            File.Delete(path);
            File.Delete(path + ".from");
            return true;
        }
    }
}
