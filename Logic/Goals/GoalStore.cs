using System.Collections.Concurrent;
using System.Text;
using System.Text.Json;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// Where service goals live: one small file per vehicle under data/goals (vehicle-N.json), so they
    /// work the same with LiteDB and PostgreSQL and are simply ignored by LubeLogger.
    ///
    /// Reads are cached and checked against the file's time and size, so the garage, the sync and ntfy
    /// can ask for every car on every request without touching the disk more than a stat. Writes are
    /// atomic (temp file, then rename) and serialised per vehicle.
    ///
    /// A file that can't be read is never treated as "no goals" for a write: it is moved aside
    /// (vehicle-N.json.unreadable-yyyyMMdd-HHmmss) and logged before anything new is written, so nothing
    /// is lost. For display it means "no goals": every reminder then shows on its own, which hides nothing.
    /// </summary>
    public sealed class GoalStore
    {
        private static readonly JsonSerializerOptions Json = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            WriteIndented = true
        };

        private sealed record Cached(DateTime WriteTimeUtc, long Length, IReadOnlyList<ServiceGoal> Goals, bool Unreadable);

        private readonly string _root;
        private readonly ILogger? _logger;
        private readonly ConcurrentDictionary<int, Cached> _cache = new();
        private readonly ConcurrentDictionary<int, object> _locks = new();

        public GoalStore(string root, ILogger? logger = null)
        {
            _root = root;
            _logger = logger;
        }

        public string Root => _root;

        public string PathFor(int vehicleId) => Path.Combine(_root, $"vehicle-{vehicleId}.json");

        /// <summary>The vehicle's goals. Never throws; an unreadable file reads as none (and is logged once).</summary>
        public IReadOnlyList<ServiceGoal> Get(int vehicleId)
        {
            if (vehicleId <= 0)
            {
                return Array.Empty<ServiceGoal>();
            }
            var path = PathFor(vehicleId);
            FileInfo info;
            try
            {
                info = new FileInfo(path);
                if (!info.Exists)
                {
                    _cache.TryRemove(vehicleId, out _);
                    return Array.Empty<ServiceGoal>();
                }
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                return Array.Empty<ServiceGoal>();
            }
            if (_cache.TryGetValue(vehicleId, out var cached) && cached.WriteTimeUtc == info.LastWriteTimeUtc && cached.Length == info.Length)
            {
                return cached.Goals;
            }
            lock (LockFor(vehicleId))
            {
                var (goals, unreadable) = ReadFile(path);
                if (unreadable)
                {
                    _logger?.LogError("Service goals for vehicle {VehicleId} can't be read ({Path}); its reminders show on their own until the file is fixed or the goals are set up again.", vehicleId, path);
                }
                var entry = new Cached(info.LastWriteTimeUtc, info.Length, goals.AsReadOnly(), unreadable);
                _cache[vehicleId] = entry;
                return entry.Goals;
            }
        }

        /// <summary>
        /// Reads, changes and writes the vehicle's goals as one step. <paramref name="change"/> gets a
        /// private copy it may edit freely; whatever it leaves is written (an empty list removes the file).
        /// </summary>
        public T Change<T>(int vehicleId, Func<List<ServiceGoal>, T> change)
        {
            if (vehicleId <= 0)
            {
                throw new ArgumentOutOfRangeException(nameof(vehicleId));
            }
            lock (LockFor(vehicleId))
            {
                var path = PathFor(vehicleId);
                var (goals, unreadable) = File.Exists(path) ? ReadFile(path) : (new List<ServiceGoal>(), false);
                if (unreadable)
                {
                    var aside = $"{path}.unreadable-{DateTime.Now:yyyyMMdd-HHmmss}";
                    File.Move(path, aside, true);
                    _logger?.LogWarning("Service goals for vehicle {VehicleId} couldn't be read; the file was kept as {Aside} and a new one started.", vehicleId, aside);
                    goals = new List<ServiceGoal>();
                }
                var result = change(goals);
                Write(vehicleId, goals);
                return result;
            }
        }

        /// <summary>Forgets what was read, after a restore replaced the folder.</summary>
        public void Forget() => _cache.Clear();

        private object LockFor(int vehicleId) => _locks.GetOrAdd(vehicleId, _ => new object());

        private static (List<ServiceGoal> Goals, bool Unreadable) ReadFile(string path)
        {
            try
            {
                var text = File.ReadAllText(path);
                var file = JsonSerializer.Deserialize<ServiceGoalFile>(text, Json);
                if (file?.Goals == null)
                {
                    return (new List<ServiceGoal>(), true);
                }
                // Drop anything that can't be right, rather than trusting a hand-edited file.
                var seenIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                var seenReminders = new HashSet<int>();
                var goals = new List<ServiceGoal>();
                foreach (var goal in file.Goals)
                {
                    if (goal == null || string.IsNullOrWhiteSpace(goal.Id) || goal.ParentReminderId <= 0 || !seenIds.Add(goal.Id) || !seenReminders.Add(goal.ParentReminderId))
                    {
                        continue;
                    }
                    goal.Kind = ServiceGoalKinds.Normalize(goal.Kind);
                    goal.Starter ??= string.Empty;
                    goal.CreatedBy ??= string.Empty;
                    goal.Items = (goal.Items ?? new List<int>()).Where(x => x > 0 && seenReminders.Add(x)).ToList();
                    goals.Add(goal);
                }
                return (goals, false);
            }
            catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException or UnauthorizedAccessException)
            {
                return (new List<ServiceGoal>(), true);
            }
        }

        private void Write(int vehicleId, List<ServiceGoal> goals)
        {
            var path = PathFor(vehicleId);
            _cache.TryRemove(vehicleId, out _);
            if (goals.Count == 0)
            {
                if (File.Exists(path))
                {
                    File.Delete(path);
                }
                return;
            }
            Directory.CreateDirectory(_root);
            var temp = path + ".tmp";
            File.WriteAllText(temp, JsonSerializer.Serialize(new ServiceGoalFile { Goals = goals }, Json), new UTF8Encoding(false));
            File.Move(temp, path, true);
        }
    }
}
