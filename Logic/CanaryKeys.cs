using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>A key Glovebox made for a vehicle's CANary device, as kept in data/canary/v&lt;id&gt;/keys.json.</summary>
    public sealed class CanaryIssuedKey
    {
        public int KeyId { get; set; }
        /// <summary>The key's owner: a user's id, or -1 for the owner account.</summary>
        public int UserId { get; set; }
        public string Name { get; set; } = string.Empty;
        /// <summary>Unix milliseconds; 0 for a key the device was already using when Glovebox started keeping this list.</summary>
        public long IssuedAt { get; set; }
        /// <summary>Where it was made: the phone's name, or "web page".</summary>
        public string Via { get; set; } = string.Empty;
        /// <summary>A key someone made by hand (not named "CANary ..."): never deleted automatically.</summary>
        public bool Adopted { get; set; }
    }

    public sealed class CanaryKeyState
    {
        public List<CanaryIssuedKey> Issued { get; set; } = new();
        /// <summary>The key the device checked in with last; 0 when it checked in without one (a server without sign-in).</summary>
        public int InUse { get; set; }
        /// <summary>Unix seconds of that check-in.</summary>
        public long UsedAt { get; set; }
        /// <summary>Whether the last check-in came without a key, which stops working once sign-in is turned on.</summary>
        public bool Keyless { get; set; }
    }

    /// <summary>
    /// The keys CANary devices use. Each vehicle's device gets a key of its own (View + Edit, named "CANary · the car"),
    /// made when someone sets the device up from the phone app or the web page. Setting it up again makes a new key and
    /// keeps the old one until the device checks in with the new one: only then are its older keys deleted, so a setup
    /// that didn't reach the device never leaves it without a working key. Lives outside Logic/Canary, which the
    /// self-test links on its own.
    /// </summary>
    public sealed class CanaryKeys
    {
        public const string StateFile = "keys.json";
        /// <summary>Unused keys kept per vehicle from setups that never reached the device; the oldest go beyond this.</summary>
        private const int MaxUnused = 5;

        private readonly CanaryStore _store;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly IUserLogic _userLogic;
        private readonly ILogger<CanaryKeys> _logger;
        private readonly CarCareTracker.Middleware.KeyActivity _activity;
        private readonly object _lock = new();

        public CanaryKeys(CanaryStore store, IApiKeyRecordDataAccess keys, IUserLogic userLogic, ILogger<CanaryKeys> logger,
            CarCareTracker.Middleware.KeyActivity activity)
        {
            _store = store;
            _keys = keys;
            _userLogic = userLogic;
            _logger = logger;
            _activity = activity;
        }

        public static string VehicleName(Vehicle? v) => v == null ? "vehicle" : $"{v.Year} {v.Make} {v.Model}".Trim();

        private CanaryKeyState Read(int vehicleId) => _store.ReadState<CanaryKeyState>(vehicleId, StateFile) ?? new CanaryKeyState();
        private void Write(int vehicleId, CanaryKeyState state) => _store.WriteState(vehicleId, StateFile, state);

        /// <summary>Makes a new key for the vehicle's device, owned by <paramref name="userId"/>. Null if it couldn't be stored.</summary>
        public (string Key, CanaryIssuedKey Record)? Issue(int vehicleId, Vehicle? vehicle, int userId, string via)
        {
            var made = AppTokens.Create(_userLogic, _keys, userId, AppTokens.CanaryPrefix + AppTokens.Clean(VehicleName(vehicle), $"vehicle {vehicleId}", 60), AppTokens.PhonePermissions);
            if (made == null)
            {
                return null;
            }
            _activity.Made(made.Value.Record.Id);
            var record = new CanaryIssuedKey
            {
                KeyId = made.Value.Record.Id,
                UserId = userId,
                Name = made.Value.Record.Name,
                IssuedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                Via = AppTokens.Clean(via, "Glovebox", 60)
            };
            lock (_lock)
            {
                var state = Read(vehicleId);
                state.Issued.Add(record);
                /* setups that never reached the device: keep the newest few unused keys, delete the rest */
                var unused = state.Issued.Where(x => x.KeyId != state.InUse && !x.Adopted).OrderByDescending(x => x.IssuedAt).Skip(MaxUnused).ToList();
                foreach (var old in unused)
                {
                    DeleteKey(old);
                    state.Issued.Remove(old);
                }
                Write(vehicleId, state);
            }
            _logger.LogInformation($"CANary: made key {record.KeyId} for vehicle {vehicleId} ({record.Via})");
            return (made.Value.Key, record);
        }

        /// <summary>
        /// A device checked in with <paramref name="plainKey"/> (or none). Remembers it as the key in use, and deletes the
        /// keys made for this vehicle before it: the device has moved on to this one.
        /// </summary>
        public void Used(int vehicleId, string? plainKey)
        {
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            APIKey? record = null;
            if (!string.IsNullOrWhiteSpace(plainKey))
            {
                var found = _keys.GetAPIKeyByKey(StaticHelper.GetHash(plainKey.Trim()));
                record = found != null && found.Id != default ? found : null;
            }
            lock (_lock)
            {
                var state = Read(vehicleId);
                bool changed = false;
                if (record == null)
                {
                    changed = state.InUse != 0 || !state.Keyless;
                    state.InUse = 0;
                    state.Keyless = true;
                }
                else
                {
                    var current = state.Issued.FirstOrDefault(x => x.KeyId == record.Id);
                    if (current == null)
                    {
                        /* a key made before this list was kept, or by hand: remember it, delete it only if it is a CANary key */
                        current = new CanaryIssuedKey
                        {
                            KeyId = record.Id,
                            UserId = record.UserId,
                            Name = record.Name,
                            IssuedAt = 0,
                            Via = "found in use",
                            Adopted = AppTokens.KindOf(record.Name) != AppTokens.Kind.Canary
                        };
                        /* the device came from another car (0.14) and brought its key: it is this car's now, and nothing
                           that happens to the other car's next device may delete it */
                        foreach (int other in _store.Vehicles().Concat(_store.NewCars()).Where(x => x != vehicleId))
                        {
                            var theirs = Read(other);
                            if (theirs.Issued.FirstOrDefault(x => x.KeyId == record.Id) is { } brought)
                            {
                                current = brought;
                                theirs.Issued.Remove(brought);
                                if (theirs.InUse == record.Id) theirs.InUse = 0;
                                Write(other, theirs);
                            }
                        }
                        state.Issued.Add(current);
                        changed = true;
                    }
                    if (state.InUse != record.Id || state.Keyless)
                    {
                        changed = true;
                        if (state.InUse != 0)
                        {
                            _logger.LogInformation($"CANary: the device of vehicle {vehicleId} moved to key {record.Id}");
                        }
                    }
                    state.InUse = record.Id;
                    state.Keyless = false;
                    foreach (var older in state.Issued.Where(x => x.KeyId != record.Id && !x.Adopted && x.IssuedAt < current.IssuedAt).ToList())
                    {
                        DeleteKey(older);
                        state.Issued.Remove(older);
                        changed = true;
                    }
                }
                if (changed || now - state.UsedAt > 3600)
                {
                    state.UsedAt = now;
                    Write(vehicleId, state);
                }
            }
        }

        /// <summary>The name of the phone whose token this is ("Pixel 9"), or null when it isn't a phone's.</summary>
        public string? PhoneName(string? plainKey)
        {
            if (string.IsNullOrWhiteSpace(plainKey))
            {
                return null;
            }
            var record = _keys.GetAPIKeyByKey(StaticHelper.GetHash(plainKey.Trim()));
            return record != null && record.Id != default && AppTokens.KindOf(record.Name) == AppTokens.Kind.Phone ? AppTokens.DisplayName(record.Name) : null;
        }

        /// <summary>The vehicle's keys, without those that were deleted elsewhere (the API keys list, a deleted user).</summary>
        public CanaryKeyState State(int vehicleId)
        {
            lock (_lock)
            {
                var state = Read(vehicleId);
                int before = state.Issued.Count;
                state.Issued.RemoveAll(x => { var k = _keys.GetAPIKeyById(x.KeyId); return k == null || k.Id == default; });
                if (state.Issued.Count != before && _store.Enabled)
                {
                    Write(vehicleId, state);
                }
                return state;
            }
        }

        /// <summary>The key the device uses, or the newest one made for it if it hasn't checked in with one yet.</summary>
        public CanaryIssuedKey? Current(int vehicleId)
        {
            var state = State(vehicleId);
            return state.Issued.FirstOrDefault(x => x.KeyId == state.InUse) ?? state.Issued.OrderByDescending(x => x.IssuedAt).FirstOrDefault();
        }

        /// <summary>Which vehicle each CANary key belongs to, for the admin page's key list.</summary>
        public Dictionary<int, int> VehicleByKey()
        {
            var result = new Dictionary<int, int>();
            foreach (int vehicleId in _store.Vehicles())
            {
                foreach (var k in Read(vehicleId).Issued)
                {
                    result[k.KeyId] = vehicleId;
                }
            }
            return result;
        }

        /// <summary>Deletes one of a vehicle's keys: the device stops reaching Glovebox if it was using it.</summary>
        public bool Revoke(int vehicleId, int keyId)
        {
            lock (_lock)
            {
                var state = Read(vehicleId);
                var record = state.Issued.FirstOrDefault(x => x.KeyId == keyId);
                bool deleted = _keys.DeleteAPIKeyById(keyId);
                if (record != null)
                {
                    state.Issued.Remove(record);
                }
                if (state.InUse == keyId)
                {
                    state.InUse = 0;
                }
                Write(vehicleId, state);
                return deleted;
            }
        }

        private void DeleteKey(CanaryIssuedKey k)
        {
            try
            {
                var existing = _keys.GetAPIKeyById(k.KeyId);
                if (existing != null && existing.Id != default && AppTokens.KindOf(existing.Name) == AppTokens.Kind.Canary)
                {
                    _keys.DeleteAPIKeyById(k.KeyId);
                    _logger.LogInformation($"CANary: deleted the older key {k.KeyId} ({k.Name})");
                }
            }
            catch (Exception ex) when (!Middleware.DataStoreGuard.IsDataStoreFailure(ex))
            {
                _logger.LogWarning($"CANary: the older key {k.KeyId} could not be deleted: {ex.Message}");
            }
        }
    }
}
