using System.Collections.Concurrent;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// Where service goals live: plain files under data/goals, so they work with either database
    /// and survive a switch back to LubeLogger (which ignores the folder).
    /// </summary>
    public sealed class GoalStore
    {
        private static readonly JsonSerializerOptions Json = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            WriteIndented = true,
            Converters = { new JsonStringEnumConverter(JsonNamingPolicy.CamelCase) }
        };

        private readonly string _root;
        private readonly ConcurrentDictionary<int, object> _locks = new();

        public GoalStore(string root)
        {
            _root = root;
        }

        public string Root => _root;

        private object LockFor(int vehicleId) => _locks.GetOrAdd(vehicleId, _ => new object());
        private string PathFor(int vehicleId) => System.IO.Path.Combine(_root, $"{vehicleId}.json");

        public List<ServiceGoal> GetGoals(int vehicleId)
        {
            lock (LockFor(vehicleId))
            {
                return Read(vehicleId).Goals;
            }
        }

        public ServiceGoal? GetGoal(int vehicleId, string goalId)
        {
            return GetGoals(vehicleId).FirstOrDefault(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
        }

        public void SaveGoals(int vehicleId, List<ServiceGoal> goals)
        {
            lock (LockFor(vehicleId))
            {
                var path = PathFor(vehicleId);
                if (goals.Count == 0)
                {
                    if (File.Exists(path))
                    {
                        File.Delete(path);
                    }
                    return;
                }
                WriteAtomic(path, JsonSerializer.Serialize(new ServiceGoalFile { Goals = goals }, Json));
            }
        }

        public void UpsertGoal(int vehicleId, ServiceGoal goal)
        {
            lock (LockFor(vehicleId))
            {
                var file = Read(vehicleId);
                var index = file.Goals.FindIndex(g => string.Equals(g.Id, goal.Id, StringComparison.OrdinalIgnoreCase));
                if (index >= 0)
                {
                    file.Goals[index] = goal;
                }
                else
                {
                    file.Goals.Add(goal);
                }
                WriteAtomic(PathFor(vehicleId), JsonSerializer.Serialize(file, Json));
            }
        }

        public bool RemoveGoal(int vehicleId, string goalId)
        {
            lock (LockFor(vehicleId))
            {
                var file = Read(vehicleId);
                int removed = file.Goals.RemoveAll(g => string.Equals(g.Id, goalId, StringComparison.OrdinalIgnoreCase));
                if (removed == 0)
                {
                    return false;
                }
                if (file.Goals.Count == 0)
                {
                    var path = PathFor(vehicleId);
                    if (File.Exists(path))
                    {
                        File.Delete(path);
                    }
                }
                else
                {
                    WriteAtomic(PathFor(vehicleId), JsonSerializer.Serialize(file, Json));
                }
                return true;
            }
        }

        /// <summary>Every reminder id that any goal on this vehicle uses as a parent or a line.</summary>
        public HashSet<int> ReminderIdsInUse(int vehicleId, string? exceptGoalId = null)
        {
            var ids = new HashSet<int>();
            foreach (var goal in GetGoals(vehicleId))
            {
                if (exceptGoalId != null && string.Equals(goal.Id, exceptGoalId, StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
                ids.Add(goal.ParentReminderId);
                foreach (var item in goal.Items)
                {
                    ids.Add(item.ReminderId);
                }
            }
            return ids;
        }

        private ServiceGoalFile Read(int vehicleId)
        {
            try
            {
                var path = PathFor(vehicleId);
                if (!File.Exists(path))
                {
                    return new ServiceGoalFile();
                }
                return JsonSerializer.Deserialize<ServiceGoalFile>(File.ReadAllText(path), Json) ?? new ServiceGoalFile();
            }
            catch (Exception ex) when (ex is JsonException or IOException)
            {
                return new ServiceGoalFile();
            }
        }

        private static void WriteAtomic(string path, string text)
        {
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(path)!);
            string temp = path + ".tmp";
            File.WriteAllText(temp, text, new UTF8Encoding(false));
            File.Move(temp, path, true);
        }
    }
}
