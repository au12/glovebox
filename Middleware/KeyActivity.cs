using System.Collections.Concurrent;
using System.Text.Json;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;

namespace CarCareTracker.Middleware
{
    /// <summary>
    /// When each API key was last used: a phone syncing, CANary checking in, an integration calling the API. The
    /// admin page shows it, so a lost phone or a forgotten key is easy to spot. Also when Glovebox made a key, so one
    /// that hasn't been used yet says so, and since when this is kept (a key older than that may have been used before).
    /// Kept in data/glovebox/key-activity.json (Glovebox's own file; the database and LubeLogger don't know about it),
    /// written at most once a minute: <c>{"since": unix, "used": {keyId: unix}, "made": {keyId: unix}}</c>.
    /// </summary>
    public sealed class KeyActivity : IDisposable
    {
        private sealed class Stored
        {
            public long Since { get; set; }
            public Dictionary<string, long>? Used { get; set; }
            public Dictionary<string, long>? Made { get; set; }
        }

        private static readonly JsonSerializerOptions Json = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true };

        private readonly string _path;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly ILogger<KeyActivity> _logger;
        private readonly ConcurrentDictionary<int, long> _seen = new();
        private readonly ConcurrentDictionary<int, long> _made = new();
        /* until something is written, the time this process started: nothing was kept before it either */
        private long _since = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        /* hash of a key → its record id, so a busy phone doesn't cost a lookup per request; ids go stale when a key is deleted, which only means a write nobody reads */
        private readonly ConcurrentDictionary<string, int> _ids = new();
        private readonly Timer _timer;
        private volatile bool _dirty;
        private readonly object _write = new();

        public KeyActivity(string dataRoot, IApiKeyRecordDataAccess keys, ILogger<KeyActivity> logger)
        {
            _path = Path.Combine(dataRoot, "glovebox", "key-activity.json");
            _keys = keys;
            _logger = logger;
            try
            {
                if (File.Exists(_path))
                {
                    var stored = JsonSerializer.Deserialize<Stored>(File.ReadAllText(_path), Json) ?? new Stored();
                    if (stored.Since > 0) _since = stored.Since;
                    Load(stored.Used, _seen);
                    Load(stored.Made, _made);
                }
            }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
            {
                _logger.LogWarning($"Key activity could not be read and starts empty: {ex.Message}");
            }
            _timer = new Timer(_ => Flush(), null, TimeSpan.FromSeconds(60), TimeSpan.FromSeconds(60));
        }

        private static void Load(Dictionary<string, long>? from, ConcurrentDictionary<int, long> to)
        {
            foreach (var (id, at) in from ?? new())
            {
                if (int.TryParse(id, out int keyId) && at > 0) to[keyId] = at;
            }
        }

        /// <summary>Notes that a request came in with this key (the plain key from the x-api-key header or ?apiKey=).</summary>
        public void Seen(string plainKey)
        {
            if (string.IsNullOrWhiteSpace(plainKey) || plainKey.Length > 200)
            {
                return;
            }
            string hash = StaticHelper.GetHash(plainKey.Trim());
            if (!_ids.TryGetValue(hash, out int id))
            {
                var record = _keys.GetAPIKeyByKey(hash);
                if (record == null || record.Id == default)
                {
                    return;
                }
                id = record.Id;
                if (_ids.Count > 5000) _ids.Clear();
                _ids[hash] = id;
            }
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            long before = _seen.TryGetValue(id, out var b) ? b : 0;
            _seen[id] = now;
            if (now - before > 60) _dirty = true;
        }

        /// <summary>Unix seconds of the key's last use, or null if it hasn't been used since <see cref="Since"/>.</summary>
        public long? LastSeen(int keyId) => _seen.TryGetValue(keyId, out var at) ? at : null;

        /// <summary>Notes that Glovebox just made this key (a phone signing in, a CANary setup, Make a key).</summary>
        public void Made(int keyId)
        {
            if (keyId <= 0)
            {
                return;
            }
            _made[keyId] = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            _dirty = true;
        }

        /// <summary>Unix seconds of when Glovebox made the key, or null for a key made some other way or before <see cref="Since"/>.</summary>
        public long? MadeAt(int keyId) => _made.TryGetValue(keyId, out var at) ? at : null;

        /// <summary>Unix seconds since when uses are kept (the first start of Glovebox 0.8 or later).</summary>
        public long Since => _since;

        public void Forget(int keyId)
        {
            bool a = _seen.TryRemove(keyId, out _);
            bool b = _made.TryRemove(keyId, out _);
            if (a || b) _dirty = true;
        }

        public void Flush()
        {
            if (!_dirty)
            {
                return;
            }
            lock (_write)
            {
                try
                {
                    _dirty = false;
                    Directory.CreateDirectory(Path.GetDirectoryName(_path)!);
                    var copy = new Stored
                    {
                        Since = _since,
                        Used = _seen.ToDictionary(x => x.Key.ToString(), x => x.Value),
                        Made = _made.ToDictionary(x => x.Key.ToString(), x => x.Value)
                    };
                    string tmp = _path + ".tmp";
                    File.WriteAllText(tmp, JsonSerializer.Serialize(copy, Json));
                    File.Move(tmp, _path, true);
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                {
                    _dirty = true;
                    _logger.LogWarning($"Key activity could not be saved: {ex.Message}");
                }
            }
        }

        public void Dispose()
        {
            _timer.Dispose();
            Flush();
        }
    }

    /// <summary>Feeds <see cref="KeyActivity"/> from every request that carries an API key, signed in or not.</summary>
    public sealed class KeyActivityMiddleware
    {
        private readonly RequestDelegate _next;
        public KeyActivityMiddleware(RequestDelegate next) { _next = next; }

        public async Task InvokeAsync(HttpContext context, KeyActivity activity)
        {
            string key = context.Request.Headers["x-api-key"].ToString();
            if (string.IsNullOrWhiteSpace(key) && StaticHelper.GetPathAllowAPIKeyAuth(context.Request.Path))
            {
                key = context.Request.Query["apiKey"].ToString();
            }
            if (!string.IsNullOrWhiteSpace(key))
            {
                try
                {
                    activity.Seen(key);
                }
                catch (Exception)
                {
                    /* never in the way of the request itself; a database that is down shows up in the request */
                }
            }
            await _next(context);
        }
    }
}
