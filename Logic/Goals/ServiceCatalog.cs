using System.Text;
using System.Text.Json;

namespace CarCareTracker.Logic
{
    public class ServiceCatalogEntry
    {
        public string Name { get; set; } = string.Empty;
        public bool BuiltIn { get; set; }
        /// <summary>A built-in name an admin took off the list (still listed for admins, to bring back).</summary>
        public bool Hidden { get; set; }
        /// <summary>Who added a custom name (user id; -1 is the owner account). 0 for built-ins.</summary>
        public int AddedBy { get; set; }
    }

    /// <summary>What data/catalog/services.json holds.</summary>
    public class ServiceCatalogFile
    {
        public int Version { get; set; } = 1;
        public List<ServiceCatalogCustom> Custom { get; set; } = new List<ServiceCatalogCustom>();
        public List<string> HiddenBuiltIns { get; set; } = new List<string>();
    }

    public class ServiceCatalogCustom
    {
        public string Name { get; set; } = string.Empty;
        public int AddedBy { get; set; }
        public DateTime AddedUtc { get; set; }
    }

    public interface IServiceCatalog
    {
        /// <summary>The list, built-ins first in their own order, then custom names A to Z. Hidden built-ins only when asked.</summary>
        List<ServiceCatalogEntry> List(bool includeHidden = false);
        /// <summary>Adds a custom name, or brings back a hidden built-in. False: it is already on the list.</summary>
        CatalogChange Add(string name, int userId, bool isAdmin);
        /// <summary>Removes a custom name (the person who added it, or an admin) or hides a built-in (admins).</summary>
        CatalogChange Remove(string name, int userId, bool isAdmin);
        void Reload();
    }

    public enum CatalogChange { Done, AlreadyListed, NotListed, NotAllowed, Invalid }

    /// <summary>
    /// The shared list of service names that description fields suggest (Add service, repair, upgrade,
    /// reminder and plan, on the web and in the apps). Built-in names come with Glovebox; the household's
    /// own names live in data/catalog/services.json, which LubeLogger ignores. Suggestions only: a
    /// description is always free text.
    /// </summary>
    public sealed class ServiceCatalog : IServiceCatalog
    {
        public const int MaxNameLength = 80;
        public const int MaxCustom = 500;

        /// <summary>The built-in names, in the order they are offered. Translated where they are shown.</summary>
        public static readonly IReadOnlyList<string> BuiltIns = new[]
        {
            "Oil change", "Oil filter", "Tire rotation", "Wheel alignment", "Tire replacement", "Tire repair",
            "Engine air filter", "Cabin air filter", "Fuel filter",
            "Front brake pads", "Rear brake pads", "Brake rotors", "Brake fluid flush",
            "Coolant flush", "Transmission fluid", "Differential fluid", "Transfer case fluid", "Power steering fluid",
            "Spark plugs", "Ignition coils", "Drive belts", "Timing belt", "Serpentine belt",
            "Battery replacement", "Wiper blades", "Light bulb replacement", "A/C service",
            "State inspection", "Emissions test", "Car wash and detailing"
        };

        private static readonly JsonSerializerOptions Json = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, WriteIndented = true };

        private readonly string _path;
        private readonly ILogger? _logger;
        private readonly object _lock = new();
        private ServiceCatalogFile? _file;

        public ServiceCatalog(string folder, ILogger? logger = null)
        {
            _path = Path.Combine(folder, "services.json");
            _logger = logger;
        }

        /// <summary>Trims, collapses inner whitespace and drops control characters. Empty when nothing usable is left.</summary>
        public static string Clean(string? name)
        {
            if (string.IsNullOrWhiteSpace(name))
            {
                return string.Empty;
            }
            var builder = new StringBuilder();
            bool space = false;
            foreach (var c in name.Trim())
            {
                if (char.IsControl(c))
                {
                    continue;
                }
                if (char.IsWhiteSpace(c))
                {
                    space = true;
                    continue;
                }
                if (space && builder.Length > 0)
                {
                    builder.Append(' ');
                }
                space = false;
                builder.Append(c);
            }
            return builder.ToString();
        }

        public List<ServiceCatalogEntry> List(bool includeHidden = false)
        {
            lock (_lock)
            {
                var file = Load();
                var hidden = new HashSet<string>(file.HiddenBuiltIns, StringComparer.OrdinalIgnoreCase);
                var list = BuiltIns
                    .Select(x => new ServiceCatalogEntry { Name = x, BuiltIn = true, Hidden = hidden.Contains(x) })
                    .Where(x => includeHidden || !x.Hidden)
                    .ToList();
                list.AddRange(file.Custom.OrderBy(x => x.Name, StringComparer.CurrentCultureIgnoreCase)
                    .Select(x => new ServiceCatalogEntry { Name = x.Name, AddedBy = x.AddedBy }));
                return list;
            }
        }

        public CatalogChange Add(string name, int userId, bool isAdmin)
        {
            name = Clean(name);
            if (name.Length == 0 || name.Length > MaxNameLength)
            {
                return CatalogChange.Invalid;
            }
            lock (_lock)
            {
                var file = Load();
                var builtIn = BuiltIns.FirstOrDefault(x => string.Equals(x, name, StringComparison.OrdinalIgnoreCase));
                if (builtIn != null)
                {
                    if (!file.HiddenBuiltIns.Contains(builtIn, StringComparer.OrdinalIgnoreCase))
                    {
                        return CatalogChange.AlreadyListed;
                    }
                    if (!isAdmin)
                    {
                        return CatalogChange.NotAllowed;
                    }
                    file.HiddenBuiltIns.RemoveAll(x => string.Equals(x, builtIn, StringComparison.OrdinalIgnoreCase));
                    Save(file);
                    return CatalogChange.Done;
                }
                if (file.Custom.Any(x => string.Equals(x.Name, name, StringComparison.OrdinalIgnoreCase)))
                {
                    return CatalogChange.AlreadyListed;
                }
                if (file.Custom.Count >= MaxCustom)
                {
                    return CatalogChange.Invalid;
                }
                file.Custom.Add(new ServiceCatalogCustom { Name = name, AddedBy = userId, AddedUtc = DateTime.UtcNow });
                Save(file);
                return CatalogChange.Done;
            }
        }

        public CatalogChange Remove(string name, int userId, bool isAdmin)
        {
            name = Clean(name);
            if (name.Length == 0)
            {
                return CatalogChange.Invalid;
            }
            lock (_lock)
            {
                var file = Load();
                var builtIn = BuiltIns.FirstOrDefault(x => string.Equals(x, name, StringComparison.OrdinalIgnoreCase));
                if (builtIn != null)
                {
                    if (!isAdmin)
                    {
                        return CatalogChange.NotAllowed;
                    }
                    if (file.HiddenBuiltIns.Contains(builtIn, StringComparer.OrdinalIgnoreCase))
                    {
                        return CatalogChange.NotListed;
                    }
                    file.HiddenBuiltIns.Add(builtIn);
                    Save(file);
                    return CatalogChange.Done;
                }
                var custom = file.Custom.FirstOrDefault(x => string.Equals(x.Name, name, StringComparison.OrdinalIgnoreCase));
                if (custom == null)
                {
                    return CatalogChange.NotListed;
                }
                if (!isAdmin && custom.AddedBy != userId)
                {
                    return CatalogChange.NotAllowed;
                }
                file.Custom.Remove(custom);
                Save(file);
                return CatalogChange.Done;
            }
        }

        public void Reload()
        {
            lock (_lock)
            {
                _file = null;
            }
        }

        private ServiceCatalogFile Load()
        {
            if (_file != null)
            {
                return _file;
            }
            if (!File.Exists(_path))
            {
                _file = new ServiceCatalogFile();
                return _file;
            }
            try
            {
                var file = JsonSerializer.Deserialize<ServiceCatalogFile>(File.ReadAllText(_path), Json) ?? throw new JsonException("empty");
                file.Custom = (file.Custom ?? new()).Where(x => x != null).Select(x => { x.Name = Clean(x.Name); return x; })
                    .Where(x => x.Name.Length is > 0 and <= MaxNameLength)
                    .GroupBy(x => x.Name, StringComparer.OrdinalIgnoreCase).Select(g => g.First()).ToList();
                file.HiddenBuiltIns = (file.HiddenBuiltIns ?? new()).Where(x => BuiltIns.Contains(x, StringComparer.OrdinalIgnoreCase)).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
                _file = file;
            }
            catch (Exception ex) when (ex is JsonException or IOException or NotSupportedException or UnauthorizedAccessException)
            {
                // Kept aside and started again, so a broken file never blocks adding records and is never overwritten.
                var aside = $"{_path}.unreadable-{DateTime.Now:yyyyMMdd-HHmmss}";
                try
                {
                    File.Move(_path, aside, true);
                    _logger?.LogWarning("The service type list couldn't be read; it was kept as {Aside} and the list starts again from the built-in names.", aside);
                }
                catch (Exception moveError) when (moveError is IOException or UnauthorizedAccessException)
                {
                    _logger?.LogError("The service type list {Path} can't be read or moved aside: {Message}", _path, moveError.Message);
                }
                _file = new ServiceCatalogFile();
            }
            return _file;
        }

        private void Save(ServiceCatalogFile file)
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(_path)!);
                var temp = _path + ".tmp";
                File.WriteAllText(temp, JsonSerializer.Serialize(file, Json), new UTF8Encoding(false));
                File.Move(temp, _path, true);
                _file = file;
            }
            catch
            {
                // What's in memory was changed in place; read the file again next time rather than trust it.
                _file = null;
                throw;
            }
        }
    }
}

namespace CarCareTracker.Logic
{
    using CarCareTracker.Models;

    /// <summary>What a description field suggests for one car: what was logged on it lately, then the shared list.</summary>
    public static class ServiceSuggestions
    {
        /// <summary>
        /// Descriptions used on this car's service, repair and upgrade records and its reminders, the most
        /// recently used first, one of each (ignoring case), at most <paramref name="take"/>.
        /// </summary>
        public static List<string> Recent(VehicleRecords records, IEnumerable<ReminderRecord> reminders, int take = 12)
        {
            var used = records.ServiceRecords.Select(x => (x.Description, x.Date))
                .Concat(records.CollisionRecords.Select(x => (x.Description, x.Date)))
                .Concat(records.UpgradeRecords.Select(x => (x.Description, x.Date)))
                .Concat(reminders.Select(x => (x.Description, Date: DateTime.MinValue)))
                .Select(x => (Name: ServiceCatalog.Clean(x.Description), x.Date))
                .Where(x => x.Name.Length is > 0 and <= ServiceCatalog.MaxNameLength);
            return used.GroupBy(x => x.Name, StringComparer.OrdinalIgnoreCase)
                .Select(g => (Name: g.OrderByDescending(x => x.Date).First().Name, Last: g.Max(x => x.Date), Count: g.Count()))
                .OrderByDescending(x => x.Last).ThenByDescending(x => x.Count).ThenBy(x => x.Name, StringComparer.CurrentCultureIgnoreCase)
                .Take(Math.Max(0, take))
                .Select(x => x.Name)
                .ToList();
        }

        /// <summary>The names to offer, recent ones first, then the list, without repeats.</summary>
        public static List<string> Merge(IEnumerable<string> recent, IEnumerable<string> catalog)
        {
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            return recent.Concat(catalog).Where(x => !string.IsNullOrWhiteSpace(x) && seen.Add(x)).ToList();
        }
    }
}
