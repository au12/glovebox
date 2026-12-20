using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// Names for the service/reminder description dropdown: built-in starters plus anything the
    /// household added. Custom names live in data/catalog/services.json so LubeLogger ignores them.
    /// </summary>
    public interface IServiceCatalog
    {
        /// <summary>Built-in and custom names, sorted, for the dropdown.</summary>
        IReadOnlyList<ServiceCatalogEntry> List();
        /// <summary>Adds a custom name. Returns false if it was already there (built-in or custom).</summary>
        bool Add(string name);
        /// <summary>Removes a custom name. Built-ins cannot be removed.</summary>
        bool Remove(string name);
    }

    public class ServiceCatalogEntry
    {
        public string Name { get; set; } = string.Empty;
        public bool BuiltIn { get; set; }
    }

    public sealed class ServiceCatalogStore : IServiceCatalog
    {
        private static readonly JsonSerializerOptions Json = new()
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            WriteIndented = true
        };

        private static readonly string[] BuiltIns =
        {
            "Oil change",
            "Brakes",
            "State inspection",
            "Lights",
            "Tires",
            "Steering",
            "Exhaust",
            "Windshield",
            "100,000-mile service",
            "Spark plugs",
            "Engine air filter",
            "Cabin filter",
            "Coolant",
            "Transmission fluid",
            "Brake fluid",
            "Serpentine belt",
            "Cabin air filter",
            "Fuel filter",
            "Battery",
            "Wiper blades",
            "Registration",
            "Insurance"
        };

        private readonly string _path;
        private readonly object _lock = new();

        public ServiceCatalogStore(string root)
        {
            Directory.CreateDirectory(root);
            _path = Path.Combine(root, "services.json");
        }

        public IReadOnlyList<ServiceCatalogEntry> List()
        {
            lock (_lock)
            {
                var custom = Read().Names
                    .Select(Normalize)
                    .Where(n => n.Length > 0)
                    .Distinct(StringComparer.OrdinalIgnoreCase)
                    .ToList();
                var builtInSet = new HashSet<string>(BuiltIns, StringComparer.OrdinalIgnoreCase);
                var result = BuiltIns
                    .Select(n => new ServiceCatalogEntry { Name = n, BuiltIn = true })
                    .Concat(custom.Where(n => !builtInSet.Contains(n)).Select(n => new ServiceCatalogEntry { Name = n, BuiltIn = false }))
                    .OrderBy(e => e.Name, StringComparer.OrdinalIgnoreCase)
                    .ToList();
                return result;
            }
        }

        public bool Add(string name)
        {
            name = Normalize(name);
            if (name.Length == 0)
            {
                return false;
            }
            lock (_lock)
            {
                if (BuiltIns.Any(b => string.Equals(b, name, StringComparison.OrdinalIgnoreCase)))
                {
                    return false;
                }
                var file = Read();
                if (file.Names.Any(n => string.Equals(n, name, StringComparison.OrdinalIgnoreCase)))
                {
                    return false;
                }
                file.Names.Add(name);
                Write(file);
                return true;
            }
        }

        public bool Remove(string name)
        {
            name = Normalize(name);
            if (name.Length == 0 || BuiltIns.Any(b => string.Equals(b, name, StringComparison.OrdinalIgnoreCase)))
            {
                return false;
            }
            lock (_lock)
            {
                var file = Read();
                int removed = file.Names.RemoveAll(n => string.Equals(n, name, StringComparison.OrdinalIgnoreCase));
                if (removed == 0)
                {
                    return false;
                }
                Write(file);
                return true;
            }
        }

        private ServiceCatalogFile Read()
        {
            try
            {
                if (!File.Exists(_path))
                {
                    return new ServiceCatalogFile();
                }
                return JsonSerializer.Deserialize<ServiceCatalogFile>(File.ReadAllText(_path), Json) ?? new ServiceCatalogFile();
            }
            catch (Exception ex) when (ex is JsonException or IOException)
            {
                return new ServiceCatalogFile();
            }
        }

        private void Write(ServiceCatalogFile file)
        {
            string temp = _path + ".tmp";
            File.WriteAllText(temp, JsonSerializer.Serialize(file, Json), new UTF8Encoding(false));
            File.Move(temp, _path, true);
        }

        private static string Normalize(string? name) => (name ?? string.Empty).Trim();

        private class ServiceCatalogFile
        {
            public List<string> Names { get; set; } = new();
        }
    }
}
