using System.Globalization;
using System.Collections.Concurrent;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace CarCareTracker.Canary
{
    /// <summary>
    /// Where CANary data lives on the server: plain files under data/canary, so they work the same with
    /// either database and can be backed up, inspected or removed by hand.
    ///
    ///   profiles/&lt;hash&gt;.json           vehicle profiles as the device uploaded them
    ///   v&lt;vehicle&gt;/device.json          the device's last check-in
    ///   v&lt;vehicle&gt;/settings.json        the owner's choices for this vehicle
    ///   v&lt;vehicle&gt;/trips/&lt;id&gt;.cnl.part   an upload in progress
    ///   v&lt;vehicle&gt;/trips/&lt;id&gt;.cnl.gz     a complete raw log
    ///   v&lt;vehicle&gt;/trips/&lt;id&gt;.json       the server's analysis of that log
    ///   new/&lt;n&gt;/...                     the same for a car that isn't in the garage yet, with car.json (what is known of it)
    ///   devices.json                   which car each device is in, and has been in (CanaryCars)
    ///
    /// A car that isn't in the garage yet has the negative number -n everywhere here, so its drives are kept and
    /// analysed like any other's until someone adds it or says it isn't theirs.
    /// </summary>
    public sealed class CanaryStore
    {
        public const int MaxChunkBytes = 8 * 1024 * 1024;
        /// <summary>A day of non-stop driving records well under this; anything larger is a mistake or mischief.</summary>
        public const long MaxTripBytes = 256L * 1024 * 1024;
        private static readonly Regex TripIdPattern = new("^[0-9A-Za-z][0-9A-Za-z-]{5,47}$", RegexOptions.Compiled);
        private static readonly Regex HashPattern = new("^[0-9a-f]{8}$", RegexOptions.Compiled);

        private readonly string _root;
        private readonly ConcurrentDictionary<int, object> _locks = new();
        private readonly ConcurrentDictionary<int, List<CanaryTrip>> _trips = new();
        private readonly ConcurrentDictionary<string, CanaryProfile?> _profiles = new();

        public CanaryStore(string root)
        {
            _root = root;
            Cars = new CanaryCars(this, Path.Combine(root, "devices.json"));
        }

        /// <summary>Which car each device is in.</summary>
        public CanaryCars Cars { get; }

        /* ───── the server-wide switch ───── */

        private readonly object _switchLock = new();
        private bool? _enabled;
        private string SwitchPath => Path.Combine(_root, "server.json");

        /// <summary>
        /// Whether CANary is switched on for this server. It is off until an admin turns it on, so a server
        /// that never sees a device shows no trace of it and nothing is written under data/canary. The one
        /// exception: a server that already holds CANary data from before the switch existed starts
        /// switched on, once, so an upgrade changes nothing for it.
        /// </summary>
        public bool Enabled
        {
            get
            {
                if (_enabled is bool known)
                {
                    return known;
                }
                lock (_switchLock)
                {
                    if (_enabled is bool settled)
                    {
                        return settled;
                    }
                    bool value = false;
                    try
                    {
                        var saved = ReadJson<CanaryServerSwitch>(SwitchPath);
                        if (saved != null)
                        {
                            value = saved.Enabled;
                        }
                        else if (Vehicles().Count > 0)
                        {
                            value = true;
                            WriteSwitch(true);
                        }
                    }
                    catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                    {
                        value = false;
                    }
                    _enabled = value;
                    return value;
                }
            }
        }

        /// <summary>Turns CANary on or off for the whole server. Turning it off keeps every file; nothing is deleted.</summary>
        public void SetEnabled(bool enabled)
        {
            lock (_switchLock)
            {
                // Off on a server that never had CANary on leaves the disk untouched.
                if (enabled || Directory.Exists(_root))
                {
                    WriteSwitch(enabled);
                }
                _enabled = enabled;
            }
        }

        /// <summary>Forgets everything held in memory, after the files were replaced by restoring a backup.</summary>
        public void Reload()
        {
            lock (_switchLock)
            {
                _enabled = null;
            }
            _trips.Clear();
            _profiles.Clear();
            Cars.Reload();
        }

        private void WriteSwitch(bool enabled)
        {
            WriteAtomic(SwitchPath, JsonSerializer.Serialize(new CanaryServerSwitch { Enabled = enabled }, CanaryJson.Options));
        }

        public static bool ValidTripId(string? id) => id != null && TripIdPattern.IsMatch(id);
        public static bool ValidHash(string? hash) => hash != null && HashPattern.IsMatch(hash);

        private object LockFor(int vehicleId) => _locks.GetOrAdd(vehicleId, _ => new object());
        private string VehicleDir(int vehicleId) => vehicleId < 0 ? Path.Combine(_root, "new", (-vehicleId).ToString(CultureInfo.InvariantCulture)) : Path.Combine(_root, $"v{vehicleId}");
        private string TripsDir(int vehicleId) => Path.Combine(VehicleDir(vehicleId), "trips");
        private string PartPath(int vehicleId, string tripId) => Path.Combine(TripsDir(vehicleId), tripId + ".cnl.part");
        /// <summary>A packed upload in progress (CANary 0.6): kept apart from an unpacked one of the same drive.</summary>
        private string PackedPartPath(int vehicleId, string tripId) => Path.Combine(TripsDir(vehicleId), tripId + ".cnz.part");
        private string RawPath(int vehicleId, string tripId) => Path.Combine(TripsDir(vehicleId), tripId + ".cnl.gz");
        private string SummaryPath(int vehicleId, string tripId) => Path.Combine(TripsDir(vehicleId), tripId + ".json");
        private string ProfilePath(string hash) => Path.Combine(_root, "profiles", hash + ".json");

        internal static void WriteAtomic(string path, string text)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            string temp = path + ".tmp";
            File.WriteAllText(temp, text, new UTF8Encoding(false));
            File.Move(temp, path, true);
        }

        internal static T? ReadJson<T>(string path) where T : class
        {
            try
            {
                return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), CanaryJson.Options) : null;
            }
            catch (Exception ex) when (ex is JsonException or IOException)
            {
                return null;
            }
        }

        /* ───── device and settings ───── */

        public bool HasDevice(int vehicleId) => File.Exists(Path.Combine(VehicleDir(vehicleId), "device.json"));

        public CanaryDevice? GetDevice(int vehicleId) => ReadJson<CanaryDevice>(Path.Combine(VehicleDir(vehicleId), "device.json"));

        public void SaveDevice(int vehicleId, CanaryDevice device)
        {
            lock (LockFor(vehicleId))
            {
                WriteAtomic(Path.Combine(VehicleDir(vehicleId), "device.json"), JsonSerializer.Serialize(device, CanaryJson.Options));
            }
        }

        public CanarySettings GetSettings(int vehicleId) => ReadJson<CanarySettings>(Path.Combine(VehicleDir(vehicleId), "settings.json")) ?? new CanarySettings();

        public void SaveSettings(int vehicleId, CanarySettings settings)
        {
            lock (LockFor(vehicleId))
            {
                WriteAtomic(Path.Combine(VehicleDir(vehicleId), "settings.json"), JsonSerializer.Serialize(settings, CanaryJson.Options));
            }
        }

        /// <summary>Small pieces of per-vehicle state kept beside the data, such as which alerts were sent.</summary>
        public T? ReadState<T>(int vehicleId, string name) where T : class => ReadJson<T>(Path.Combine(VehicleDir(vehicleId), name));

        public void WriteState<T>(int vehicleId, string name, T value) where T : class
        {
            lock (LockFor(vehicleId))
            {
                WriteAtomic(Path.Combine(VehicleDir(vehicleId), name), JsonSerializer.Serialize(value, CanaryJson.Options));
            }
        }

        /* ───── profiles ───── */

        public bool HasProfile(string hash) => ValidHash(hash) && File.Exists(ProfilePath(hash));

        /// <summary>FNV-1a, 32 bit: the hash the device computes over the same bytes.</summary>
        public static string ProfileHash(ReadOnlySpan<byte> json)
        {
            uint h = 2166136261u;
            foreach (byte b in json)
            {
                h ^= b;
                h *= 16777619u;
            }
            return h.ToString("x8");
        }

        public bool SaveProfile(string hash, byte[] json, out string error)
        {
            error = string.Empty;
            if (!ValidHash(hash))
            {
                error = "bad profile hash";
                return false;
            }
            if (ProfileHash(json) != hash)
            {
                error = "profile does not match its hash";
                return false;
            }
            try
            {
                CanaryProfile.Parse(Encoding.UTF8.GetString(json), hash);
            }
            catch (JsonException)
            {
                error = "profile is not valid JSON";
                return false;
            }
            Directory.CreateDirectory(Path.Combine(_root, "profiles"));
            File.WriteAllBytes(ProfilePath(hash), json);
            _profiles.TryRemove(hash, out _);
            return true;
        }

        public CanaryProfile? GetProfile(string? hash)
        {
            if (!ValidHash(hash))
            {
                return null;
            }
            return _profiles.GetOrAdd(hash!, h =>
            {
                try
                {
                    return File.Exists(ProfilePath(h)) ? CanaryProfile.Parse(File.ReadAllText(ProfilePath(h)), h) : null;
                }
                catch (Exception ex) when (ex is JsonException or IOException)
                {
                    return null;
                }
            });
        }

        /// <summary>The profile a log was recorded with or, failing that, the one the vehicle's device uses now.</summary>
        public CanaryProfile? ProfileFor(int vehicleId, string? hash)
        {
            return GetProfile(hash) ?? GetProfile(GetDevice(vehicleId)?.ProfileHash);
        }

        /* ───── uploads ───── */

        /// <summary>Bytes of a trip's raw log the server already holds, and whether that is all of it.</summary>
        public (long Received, bool Complete) UploadStatus(int vehicleId, string tripId, bool packed = false)
        {
            lock (LockFor(vehicleId))
            {
                var done = GetTrips(vehicleId).FirstOrDefault(x => x.Id == tripId);
                if (done != null)
                {
                    return (done.RawSize, true);
                }
                var part = new FileInfo(packed ? PackedPartPath(vehicleId, tripId) : PartPath(vehicleId, tripId));
                return (part.Exists ? part.Length : 0, false);
            }
        }

        public sealed class ChunkResult
        {
            public long Received;
            public bool Complete;
            public string? Error;
            /// <summary>A packed drive that did not unpack to the recording the device described (answered 422).</summary>
            public bool Unpacked422;
            /// <summary>Set when this chunk finished a trip.</summary>
            public CanaryTrip? Trip;
        }

        /// <summary>
        /// Appends one chunk of a raw log. Uploads resume: a chunk is only accepted at the offset the
        /// server has reached, and its checksum must match. The last chunk triggers the analysis.
        /// </summary>
        public ChunkResult AppendChunk(int vehicleId, string tripId, long offset, long total, uint crc, byte[] body, long startIfUnknown,
            bool packed = false, long rawSize = 0, uint rawCrc = 0)
        {
            lock (LockFor(vehicleId))
            {
                var done = GetTrips(vehicleId).FirstOrDefault(x => x.Id == tripId);
                if (done != null)
                {
                    return new ChunkResult { Received = done.RawSize, Complete = true };
                }
                if (total <= 0 || offset < 0 || body.Length > MaxChunkBytes)
                {
                    return new ChunkResult { Error = "bad chunk" };
                }
                if (total > MaxTripBytes || (packed && (rawSize <= 0 || rawSize > MaxTripBytes)))
                {
                    return new ChunkResult { Error = "drive too large" };
                }
                Directory.CreateDirectory(TripsDir(vehicleId));
                string part = packed ? PackedPartPath(vehicleId, tripId) : PartPath(vehicleId, tripId);
                long have = File.Exists(part) ? new FileInfo(part).Length : 0;
                if (have > total)
                {
                    /* what is here was of another copy of this drive: this one can only be right from its start */
                    File.Delete(part);
                    have = 0;
                }
                if (offset != have || offset + body.Length > total)
                {
                    /* out of step: say where we are and let the device continue from there */
                    return new ChunkResult { Received = have };
                }
                if (body.Length > 0)
                {
                    if (Crc32(body) != crc)
                    {
                        return new ChunkResult { Received = have, Error = "checksum mismatch" };
                    }
                    using var file = new FileStream(part, FileMode.Append, FileAccess.Write, FileShare.None);
                    file.Write(body, 0, body.Length);
                    have += body.Length;
                }
                if (have < total)
                {
                    return new ChunkResult { Received = have };
                }
                if (packed && !Unpack(part, PartPath(vehicleId, tripId), rawSize, rawCrc))
                {
                    File.Delete(part);
                    File.Delete(PartPath(vehicleId, tripId));
                    return new ChunkResult { Received = 0, Error = "the packed drive did not unpack to the recording", Unpacked422 = true };
                }
                if (packed)
                {
                    File.Delete(part);
                }
                var trip = Complete(vehicleId, tripId, startIfUnknown);
                return new ChunkResult { Received = have, Complete = true, Trip = trip };
            }
        }

        private CanaryTrip Complete(int vehicleId, string tripId, long startIfUnknown)
        {
            string part = PartPath(vehicleId, tripId), raw = RawPath(vehicleId, tripId);
            long size = new FileInfo(part).Length;
            using (var input = File.OpenRead(part))
            using (var output = new GZipStream(File.Create(raw + ".tmp"), CompressionLevel.Optimal))
            {
                input.CopyTo(output);
            }
            File.Move(raw + ".tmp", raw, true);
            File.Delete(part);
            var trip = Analyze(vehicleId, tripId, startIfUnknown) ?? new CanaryTrip { Id = tripId };
            trip.Id = tripId; /* the file name is the authority, whatever the header says */
            trip.RawSize = size;
            trip.ReceivedAt = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            SaveTrip(vehicleId, trip);
            return trip;
        }

        private CanaryTrip? Analyze(int vehicleId, string tripId, long startIfUnknown)
        {
            try
            {
                using var log = CanaryLog.OpenRaw(RawPath(vehicleId, tripId));
                var trip = CanaryLog.Analyze(log, header => ProfileFor(vehicleId, header.ProfileHash), startIfUnknown);
                trip.ProfileUsed = ProfileFor(vehicleId, trip.ProfileHash)?.Hash ?? string.Empty;
                return trip;
            }
            catch (Exception ex) when (ex is not OutOfMemoryException)
            {
                /* Whatever is wrong with this log, the upload must still finish: a drive that throws here
                   would otherwise be sent again from the start on every sync, forever. It is kept as a
                   bare entry, with its raw data, and can be analysed again after a fix. */
                LastAnalysisError = $"{tripId}: {ex.GetType().Name}: {ex.Message}";
                return null;
            }
        }

        /// <summary>The most recent drive that could not be analysed, for the log.</summary>
        public string? LastAnalysisError { get; private set; }

        private void SaveTrip(int vehicleId, CanaryTrip trip)
        {
            WriteAtomic(SummaryPath(vehicleId, trip.Id), JsonSerializer.Serialize(trip, CanaryJson.Options));
            var list = GetTrips(vehicleId);
            lock (list)
            {
                list.RemoveAll(x => x.Id == trip.Id);
                list.Add(trip.Trimmed(IsOld(trip)));
                list.Sort((a, b) => a.Start.CompareTo(b.Start));
            }
        }

        /* ───── trips ───── */

        /// <summary>Every analysed drive of a vehicle, oldest first. Loaded once, then kept in memory.</summary>
        public List<CanaryTrip> GetTrips(int vehicleId)
        {
            return _trips.GetOrAdd(vehicleId, id =>
            {
                var list = new List<CanaryTrip>();
                string dir = TripsDir(id);
                if (Directory.Exists(dir))
                {
                    foreach (var file in Directory.EnumerateFiles(dir, "*.json"))
                    {
                        var trip = ReadJson<CanaryTrip>(file);
                        if (trip != null && ValidTripId(trip.Id))
                        {
                            list.Add(trip.Trimmed(IsOld(trip)));
                        }
                    }
                }
                list.Sort((a, b) => a.Start.CompareTo(b.Start));
                return list;
            });
        }

        /// <summary>Drives older than this keep only their verdicts in memory; reports on their weeks read the rest from disk.</summary>
        private static bool IsOld(CanaryTrip t) => (t.Start > 0 ? t.Start : t.ReceivedAt) < DateTimeOffset.UtcNow.AddDays(-120).ToUnixTimeSeconds();

        /// <summary>The given drives with everything a report needs: trimmed ones are read back from disk.</summary>
        public List<CanaryTrip> WithCheckData(int vehicleId, List<CanaryTrip> trips)
        {
            if (!trips.Any(x => x.IsTrimmed))
            {
                return trips;
            }
            return trips.Select(t => t.IsTrimmed && ReadJson<CanaryTrip>(SummaryPath(vehicleId, t.Id)) is { } full && full.Id == t.Id ? full : t).ToList();
        }

        /// <summary>One drive fewer waits on the device: it came in. The device's own count follows with its next check-in.</summary>
        public void DriveArrived(int vehicleId)
        {
            lock (LockFor(vehicleId))
            {
                if (GetDevice(vehicleId) is { PendingTrips: > 0 } device)
                {
                    device.PendingTrips--;
                    SaveDevice(vehicleId, device);
                }
            }
        }

        /// <summary>A snapshot that is safe to enumerate while uploads continue.</summary>
        public List<CanaryTrip> TripsSnapshot(int vehicleId)
        {
            var list = GetTrips(vehicleId);
            lock (list)
            {
                return list.ToList();
            }
        }

        /// <summary>One drive in full, signal figures included (read from disk: the list in memory leaves them out).</summary>
        public CanaryTrip? GetTrip(int vehicleId, string tripId)
        {
            if (!ValidTripId(tripId))
            {
                return null;
            }
            var cached = TripsSnapshot(vehicleId).FirstOrDefault(x => x.Id == tripId);
            if (cached == null)
            {
                return null;
            }
            var full = ReadJson<CanaryTrip>(SummaryPath(vehicleId, tripId));
            return full != null && full.Id == tripId ? full : cached;
        }

        public bool HasRaw(int vehicleId, string tripId) => ValidTripId(tripId) && File.Exists(RawPath(vehicleId, tripId));

        public Stream? OpenRaw(int vehicleId, string tripId) => HasRaw(vehicleId, tripId) ? CanaryLog.OpenRaw(RawPath(vehicleId, tripId)) : null;

        /// <summary>
        /// Analyses again every drive whose summary came from older code, or that was analysed before its
        /// vehicle profile arrived. Returns how many were redone.
        /// </summary>
        public int Reanalyze(int vehicleId, bool all = false)
        {
            int redone = 0;
            lock (LockFor(vehicleId))
            {
                foreach (var old in TripsSnapshot(vehicleId))
                {
                    bool stale = all || old.V < CanaryTrip.CurrentVersion || (old.Checks.Count == 0 && ProfileFor(vehicleId, old.ProfileHash) is { Checks.Count: > 0 });
                    if (!stale || old.RawDeleted || !HasRaw(vehicleId, old.Id))
                    {
                        continue;
                    }
                    var fresh = Analyze(vehicleId, old.Id, old.Start);
                    if (fresh == null)
                    {
                        continue;
                    }
                    fresh.Id = old.Id;
                    fresh.RawSize = old.RawSize;
                    fresh.ReceivedAt = old.ReceivedAt;
                    SaveTrip(vehicleId, fresh);
                    redone++;
                }
            }
            return redone;
        }

        /// <summary>Which car holds this drive, whole and analysed: 0 when none does. The numbers of drives are unique.</summary>
        public int CarOfTrip(string tripId, params int[] first)
        {
            if (!ValidTripId(tripId))
            {
                return 0;
            }
            foreach (int id in first.Concat(Vehicles()).Concat(NewCars()).Distinct())
            {
                if (id != 0 && File.Exists(SummaryPath(id, tripId)))
                {
                    return id;
                }
            }
            return 0;
        }

        /// <summary>
        /// Puts a drive on another car: the recording, its analysis and what someone noted about it (the purpose in the
        /// mileage log, who drove). False when it isn't there.
        /// </summary>
        public bool MoveTrip(int from, int to, string tripId)
        {
            if (from == to || !ValidTripId(tripId))
            {
                return false;
            }
            /* always the same order, so two moves in opposite directions can't wait for each other */
            lock (LockFor(Math.Min(from, to)))
            {
                lock (LockFor(Math.Max(from, to)))
                {
                    var trip = ReadJson<CanaryTrip>(SummaryPath(from, tripId));
                    if (trip == null || trip.Id != tripId)
                    {
                        return false;
                    }
                    Directory.CreateDirectory(TripsDir(to));
                    if (!File.Exists(SummaryPath(to, tripId)))
                    {
                        if (File.Exists(RawPath(from, tripId)))
                        {
                            File.Move(RawPath(from, tripId), RawPath(to, tripId), true);
                        }
                        SaveTrip(to, trip);
                        foreach (var name in new[] { PurposesFile, DriversFile })
                        {
                            var notes = ReadState<Dictionary<string, string>>(from, name);
                            if (notes != null && notes.Remove(tripId, out var note))
                            {
                                var there = ReadState<Dictionary<string, string>>(to, name) ?? new();
                                there[tripId] = note;
                                WriteState(to, name, there);
                                WriteState(from, name, notes);
                            }
                        }
                    }
                    DeleteTrip(from, tripId);
                    return true;
                }
            }
        }

        public const string PurposesFile = "purposes.json";
        /// <summary>Who drove, where someone said so for one drive.</summary>
        public const string DriversFile = "drivers.json";

        /// <summary>
        /// Everything of one car goes to another: a new car that was added to the garage or turned out to be one of its cars.
        /// The other car's own settings, keys and notes stay; it takes over the check-in when that is newer.
        /// </summary>
        public int MoveAll(int from, int to)
        {
            int moved = 0;
            foreach (var trip in TripsSnapshot(from))
            {
                if (MoveTrip(from, to, trip.Id)) moved++;
            }
            var device = GetDevice(from);
            if (device != null && (GetDevice(to) is not { } there || there.SeenAt <= device.SeenAt))
            {
                SaveDevice(to, device);
            }
            /* an upload in the middle goes on at the other car */
            string parts = TripsDir(from);
            if (Directory.Exists(parts))
            {
                Directory.CreateDirectory(TripsDir(to));
                foreach (var file in Directory.EnumerateFiles(parts, "*.part").ToList())
                {
                    string target = Path.Combine(TripsDir(to), Path.GetFileName(file));
                    if (!File.Exists(target)) File.Move(file, target);
                }
            }
            DeleteVehicle(from);
            return moved;
        }

        public bool DeleteTrip(int vehicleId, string tripId)
        {
            if (!ValidTripId(tripId))
            {
                return false;
            }
            lock (LockFor(vehicleId))
            {
                foreach (var path in new[] { SummaryPath(vehicleId, tripId), RawPath(vehicleId, tripId), PartPath(vehicleId, tripId), PackedPartPath(vehicleId, tripId) })
                {
                    if (File.Exists(path))
                    {
                        File.Delete(path);
                    }
                }
                var list = GetTrips(vehicleId);
                lock (list)
                {
                    return list.RemoveAll(x => x.Id == tripId) > 0;
                }
            }
        }

        /// <summary>Removes raw logs older than the owner's limit. The analysis of each drive stays.</summary>
        public int ApplyRetention(int vehicleId)
        {
            int months = GetSettings(vehicleId).RawRetentionMonths;
            if (months <= 0)
            {
                return 0;
            }
            long cutoff = DateTimeOffset.UtcNow.AddMonths(-months).ToUnixTimeSeconds();
            int removed = 0;
            lock (LockFor(vehicleId))
            {
                foreach (var trip in TripsSnapshot(vehicleId))
                {
                    long when = trip.Start > 0 ? trip.Start : trip.ReceivedAt;
                    if (trip.RawDeleted || when >= cutoff)
                    {
                        continue;
                    }
                    string raw = RawPath(vehicleId, trip.Id);
                    if (File.Exists(raw))
                    {
                        File.Delete(raw);
                    }
                    /* save the full summary, not the trimmed copy kept in memory */
                    var full = ReadJson<CanaryTrip>(SummaryPath(vehicleId, trip.Id)) ?? trip;
                    full.RawDeleted = true;
                    SaveTrip(vehicleId, full);
                    removed++;
                }
            }
            return removed;
        }

        /// <summary>
        /// Removes what interrupted work leaves behind: uploads the device gave up on (it removed the
        /// drive, or was replaced) once they have not grown for 30 days, and half-written files from a
        /// restart in the middle of a save. Returns how many files went.
        /// </summary>
        public int CleanLeftovers(int vehicleId)
        {
            int removed = 0;
            lock (LockFor(vehicleId))
            {
                foreach (var dir in new[] { VehicleDir(vehicleId), TripsDir(vehicleId) })
                {
                    if (!Directory.Exists(dir))
                    {
                        continue;
                    }
                    foreach (var file in new DirectoryInfo(dir).EnumerateFiles())
                    {
                        var age = DateTime.UtcNow - file.LastWriteTimeUtc;
                        /* the other copy of a drive that is here in full (it came both ways at once) is of no use to anyone */
                        bool finished = file.Name.EndsWith(".part", StringComparison.Ordinal) && age > TimeSpan.FromHours(1)
                            && File.Exists(SummaryPath(vehicleId, file.Name.Split('.')[0]));
                        bool stale = finished || (file.Name.EndsWith(".part", StringComparison.Ordinal) && age > TimeSpan.FromDays(30))
                            || (file.Name.EndsWith(".tmp", StringComparison.Ordinal) && age > TimeSpan.FromDays(1));
                        if (stale)
                        {
                            try
                            {
                                file.Delete();
                                removed++;
                            }
                            catch (IOException)
                            {
                            }
                        }
                    }
                }
            }
            return removed;
        }

        /// <summary>Bytes of raw logs kept on disk for a vehicle.</summary>
        public long RawBytesOnDisk(int vehicleId)
        {
            string dir = TripsDir(vehicleId);
            return Directory.Exists(dir) ? new DirectoryInfo(dir).EnumerateFiles("*.cnl.*").Sum(x => x.Length) : 0;
        }

        /// <summary>Forgets a vehicle entirely: called when the vehicle itself is deleted.</summary>
        public void DeleteVehicle(int vehicleId)
        {
            lock (LockFor(vehicleId))
            {
                string dir = VehicleDir(vehicleId);
                if (Directory.Exists(dir))
                {
                    Directory.Delete(dir, true);
                }
                _trips.TryRemove(vehicleId, out _);
            }
        }

        /// <summary>Vehicles that have a device or data.</summary>
        public List<int> Vehicles()
        {
            var ids = new List<int>();
            if (!Directory.Exists(_root))
            {
                return ids;
            }
            foreach (var dir in Directory.EnumerateDirectories(_root, "v*"))
            {
                if (int.TryParse(Path.GetFileName(dir).AsSpan(1), out int id))
                {
                    ids.Add(id);
                }
            }
            return ids;
        }

        /// <summary>The cars that aren't in the garage yet, as negative numbers.</summary>
        public List<int> NewCars()
        {
            var ids = new List<int>();
            string dir = Path.Combine(_root, "new");
            if (!Directory.Exists(dir))
            {
                return ids;
            }
            foreach (var car in Directory.EnumerateDirectories(dir))
            {
                if (int.TryParse(Path.GetFileName(car), NumberStyles.None, CultureInfo.InvariantCulture, out int id) && id > 0)
                {
                    ids.Add(-id);
                }
            }
            ids.Sort((a, b) => b.CompareTo(a));
            return ids;
        }

        /* ───── one upload of a drive at a time ───── */

        private readonly ConcurrentDictionary<string, (string Who, long At)> _uploading = new();
        /// <summary>Someone who stopped sending holds a drive for this long; then another one may go on where they stopped.</summary>
        public const int UploadHoldS = 90;

        /// <summary>
        /// Two phones, or a phone and the device's own Wi-Fi, may both have a drive to bring. One of them sends it: the other
        /// is told who does and when to ask again. Returns null when <paramref name="who"/> may go on.
        /// </summary>
        public (string By, int RetryS)? UploadBusy(string tripId, string who, bool sending)
        {
            long now = Environment.TickCount64 / 1000;
            if (_uploading.TryGetValue(tripId, out var held) && held.Who != who && now - held.At < UploadHoldS)
            {
                return (held.Who, (int)Math.Clamp(UploadHoldS - (now - held.At), 5, UploadHoldS));
            }
            if (sending)
            {
                _uploading[tripId] = (who, now);
                if (_uploading.Count > 500)
                {
                    foreach (var old in _uploading.Where(x => now - x.Value.At >= UploadHoldS).Select(x => x.Key).ToList()) _uploading.TryRemove(old, out _);
                }
            }
            return null;
        }

        public void UploadDone(string tripId) => _uploading.TryRemove(tripId, out _);

        private static readonly uint[] CrcTable = BuildCrcTable();
        private static uint[] BuildCrcTable()
        {
            var table = new uint[256];
            for (uint i = 0; i < 256; i++)
            {
                uint c = i;
                for (int k = 0; k < 8; k++)
                {
                    c = (c & 1) != 0 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
                }
                table[i] = c;
            }
            return table;
        }

        /// <summary>CRC-32 as in zip and gzip: what the device sends with every chunk.</summary>
        public static uint Crc32(ReadOnlySpan<byte> data) => Crc32Update(0xFFFFFFFFu, data) ^ 0xFFFFFFFFu;

        private static uint Crc32Update(uint c, ReadOnlySpan<byte> data)
        {
            foreach (byte b in data)
            {
                c = CrcTable[(c ^ b) & 0xFF] ^ (c >> 8);
            }
            return c;
        }

        /// <summary>
        /// A packed drive (CANary 0.6, "enc=cnz"): gzip members, one after another, of the recording with each
        /// data line's time written as the step from the data line before. Adds the steps back up and writes the
        /// recording to <paramref name="rawPath"/>; true only when it has the size and CRC-32 the device sent.
        /// </summary>
        public static bool Unpack(string packedPath, string rawPath, long rawSize, uint rawCrc)
        {
            try
            {
                using var input = new GZipStream(File.OpenRead(packedPath), CompressionMode.Decompress);
                using var output = new FileStream(rawPath, FileMode.Create, FileAccess.Write, FileShare.None);
                var line = new MemoryStream();
                long prev = 0, size = 0;
                uint crc = 0xFFFFFFFFu;
                var buffer = new byte[64 * 1024];
                void Put(ReadOnlySpan<byte> bytes)
                {
                    size += bytes.Length;
                    if (size > rawSize)
                    {
                        throw new InvalidDataException("longer than the recording");
                    }
                    crc = Crc32Update(crc, bytes);
                    output.Write(bytes);
                }
                void EndLine(bool newline)
                {
                    var b = line.GetBuffer().AsSpan(0, (int)line.Length);
                    int sp1 = b.IndexOf((byte)' '), sp2 = sp1 < 0 ? -1 : b[(sp1 + 1)..].IndexOf((byte)' ');
                    bool data = b.Length > 0 && (b[0] == (byte)'-' || (b[0] >= (byte)'0' && b[0] <= (byte)'9')) && sp1 > 0 && sp2 >= 0
                        && b[(sp1 + 2 + sp2)..].IndexOf((byte)' ') < 0;
                    if (data && long.TryParse(System.Text.Encoding.ASCII.GetString(b[..sp1]), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out long step))
                    {
                        prev += step;
                        Put(System.Text.Encoding.ASCII.GetBytes(prev.ToString(CultureInfo.InvariantCulture)));
                        Put(b[sp1..]);
                    }
                    else
                    {
                        Put(b);
                    }
                    if (newline)
                    {
                        Put("\n"u8);
                    }
                    line.SetLength(0);
                }
                int n;
                while ((n = input.Read(buffer, 0, buffer.Length)) > 0)
                {
                    int start = 0;
                    for (int i = 0; i < n; i++)
                    {
                        if (buffer[i] == (byte)'\n')
                        {
                            line.Write(buffer, start, i - start);
                            EndLine(true);
                            start = i + 1;
                        }
                    }
                    line.Write(buffer, start, n - start);
                    if (line.Length > 1024 * 1024)
                    {
                        return false; /* no line of a recording is anywhere near this long */
                    }
                }
                if (line.Length > 0)
                {
                    EndLine(false); /* a last line cut short keeps its missing newline */
                }
                return size == rawSize && (crc ^ 0xFFFFFFFFu) == rawCrc;
            }
            catch (Exception ex) when (ex is InvalidDataException or IOException)
            {
                return false;
            }
        }
    }
}
