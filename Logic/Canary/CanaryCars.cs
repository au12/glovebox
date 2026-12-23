using System.Text.Json;

namespace CarCareTracker.Canary
{
    /// <summary>One stretch of time a device spent in one car.</summary>
    public sealed class CanaryStay
    {
        /// <summary>The car: a vehicle's number, or negative for one that wasn't in the garage.</summary>
        public int VehicleId { get; set; }
        /// <summary>What the car was called then, for when it has gone from the garage.</summary>
        public string Car { get; set; } = string.Empty;
        public string Vin { get; set; } = string.Empty;
        public long From { get; set; }
        /// <summary>0: it is there now.</summary>
        public long To { get; set; }
        /// <summary>How that was known: "vin", "setup" (put there when it was set up), "person" (someone said so), "only", "guess".</summary>
        public string How { get; set; } = string.Empty;
        /// <summary>Who said so, when a person did.</summary>
        public string By { get; set; } = string.Empty;
    }

    /// <summary>Where a device lives: the car it is in, and those it has been in.</summary>
    public sealed class CanaryDeviceHome
    {
        /// <summary>The car it is in: a vehicle's number, negative for one that isn't in the garage yet, 0 unknown.</summary>
        public int VehicleId { get; set; }
        /// <summary>The VIN it read there last; empty when the car gives none.</summary>
        public string Vin { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Fw { get; set; } = string.Empty;
        public long SeenAt { get; set; }
        /// <summary>It was unplugged and hasn't read a VIN since: it may be in another car already.</summary>
        public bool Unsure { get; set; }
        /// <summary>Newest first; the first one is where it is now.</summary>
        public List<CanaryStay> Stays { get; set; } = new();
    }

    /// <summary>A phone that carries drives, by the name it gives itself towards CANary.</summary>
    public sealed class CanaryPhone
    {
        public int UserId { get; set; }
        /// <summary>Whose sign-in it uses.</summary>
        public string User { get; set; } = string.Empty;
        /// <summary>The phone as Glovebox lists it ("Pixel 9").</summary>
        public string Phone { get; set; } = string.Empty;
        /// <summary>The name for the mileage log, when someone chose another one.</summary>
        public string Driver { get; set; } = string.Empty;
        public long SeenAt { get; set; }
    }

    /// <summary>A VIN (or, for a car that gives none, a device) someone said isn't theirs: what comes from it isn't kept.</summary>
    public sealed class CanaryNotMine
    {
        public long At { get; set; }
        public string By { get; set; } = string.Empty;
        public string Car { get; set; } = string.Empty;
    }

    /// <summary>A car that isn't in the garage yet: data/canary/new/&lt;n&gt;/car.json.</summary>
    public sealed class CanaryNewCar
    {
        /// <summary>Negative.</summary>
        public int Id { get; set; }
        public string Vin { get; set; } = string.Empty;
        /// <summary>The device that found it.</summary>
        public string Device { get; set; } = string.Empty;
        public long Since { get; set; }
        public long SeenAt { get; set; }
        /// <summary>The people whose phones or keys brought something of it: they are asked about it, and the owner account.</summary>
        public List<int> Users { get; set; } = new();
        public int Year { get; set; }
        public string Make { get; set; } = string.Empty;
        public string Model { get; set; } = string.Empty;
        /// <summary>More of what the VIN says ("2.0 L, 4 cylinders, all-wheel drive"), for whoever is asked.</summary>
        public string Details { get; set; } = string.Empty;
        /// <summary>"Gasoline", "Diesel", "Electric", or empty.</summary>
        public string Fuel { get; set; } = string.Empty;
        /// <summary>The VIN was looked up: not again.</summary>
        public bool Decoded { get; set; }
        /// <summary>A car in the garage whose VIN differs in a character or two: probably this one, mistyped.</summary>
        public int Near { get; set; }

        /// <summary>"2021 Ford F-150"; "2021 car" when the VIN's maker isn't known; empty when nothing is.</summary>
        public string Name => Make.Length + Model.Length == 0 ? (Year > 0 ? $"{Year} car" : string.Empty)
            : string.Join(" ", new[] { Year > 0 ? Year.ToString() : string.Empty, Make, Model }.Where(x => x.Length > 0));
    }

    /// <summary>data/canary/devices.json</summary>
    public sealed class CanaryCarsFile
    {
        public Dictionary<string, CanaryDeviceHome> Devices { get; set; } = new();
        /// <summary>
        /// VINs CANary reads that belong to a car whose own VIN is another: an engine computer from another car still
        /// says that one's.
        /// </summary>
        public Dictionary<string, int> Claims { get; set; } = new();
        public Dictionary<string, CanaryNotMine> NotMine { get; set; } = new();
        public Dictionary<string, CanaryPhone> Phones { get; set; } = new();
        public int LastNew { get; set; }
    }

    /// <summary>
    /// Which car each device is in. A CANary belongs to a car, not to a phone: phones only carry what it recorded. The
    /// file is written when something changes and read once; <see cref="CarCareTracker.Logic.CanaryRouter"/> decides,
    /// this only remembers.
    /// </summary>
    public sealed class CanaryCars
    {
        private const int MaxStays = 40;
        private readonly CanaryStore _store;
        private readonly string _path;
        private readonly object _lock = new();
        private CanaryCarsFile? _file;

        public CanaryCars(CanaryStore store, string path)
        {
            _store = store;
            _path = path;
        }

        private static long Now => DateTimeOffset.UtcNow.ToUnixTimeSeconds();

        /// <summary>
        /// The first time, the list is made from what each car's device said last: until 0.13 a device was only known
        /// through the car it reported for.
        /// </summary>
        private CanaryCarsFile File()
        {
            if (_file != null)
            {
                return _file;
            }
            _file = CanaryStore.ReadJson<CanaryCarsFile>(_path);
            if (_file == null)
            {
                _file = new CanaryCarsFile();
                foreach (int id in _store.Vehicles())
                {
                    if (_store.GetDevice(id) is not { } d || d.Device.Length == 0 || d.OnPhone)
                    {
                        continue;
                    }
                    string vin = d.HomeVin.Length == 17 ? d.HomeVin : d.Vin;
                    if (_file.Devices.TryGetValue(d.Device, out var other) && other.SeenAt >= d.SeenAt)
                    {
                        continue; /* it reported for two cars: the one it reported for last */
                    }
                    _file.Devices[d.Device] = new CanaryDeviceHome
                    {
                        VehicleId = id, Vin = vin, Name = d.Name, Fw = d.Fw, SeenAt = d.SeenAt,
                        Stays = { new CanaryStay { VehicleId = id, Vin = vin, From = d.FirstSeenAt, How = "setup" } }
                    };
                }
            }
            return _file;
        }

        private void Save()
        {
            if (_store.Enabled)
            {
                CanaryStore.WriteAtomic(_path, JsonSerializer.Serialize(_file, CanaryJson.Options));
            }
        }

        public void Reload()
        {
            lock (_lock)
            {
                _file = null;
            }
        }

        private static T Copy<T>(T value) => JsonSerializer.Deserialize<T>(JsonSerializer.Serialize(value, CanaryJson.Options), CanaryJson.Options)!;

        /* ───── devices ───── */

        public CanaryDeviceHome? Home(string device)
        {
            lock (_lock)
            {
                return File().Devices.TryGetValue(device, out var home) ? Copy(home) : null;
            }
        }

        public Dictionary<string, CanaryDeviceHome> Homes()
        {
            lock (_lock)
            {
                return Copy(File().Devices);
            }
        }

        /// <summary>The device that is in this car now (seen last, if several are).</summary>
        public KeyValuePair<string, CanaryDeviceHome>? DeviceIn(int vehicleId)
        {
            lock (_lock)
            {
                var found = File().Devices.Where(x => x.Value.VehicleId == vehicleId).OrderByDescending(x => x.Value.SeenAt).ToList();
                return found.Count == 0 ? null : new(found[0].Key, Copy(found[0].Value));
            }
        }

        /// <summary>
        /// The device is in this car. Returns the stay it ended, when that makes it a move from one car to another.
        /// </summary>
        public CanaryStay? Seen(string device, int vehicleId, string car, string vin, bool unsure, string how, string by, string name, string fw, long at)
        {
            lock (_lock)
            {
                var file = File();
                bool known = file.Devices.TryGetValue(device, out var home);
                home ??= new CanaryDeviceHome();
                if (known && at < home.SeenAt)
                {
                    return null; /* a phone brings this late: where it was then says nothing about now */
                }
                CanaryStay? left = null;
                bool changed = !known || home.Unsure != unsure || home.Name != name || home.Fw != fw || at - home.SeenAt > 3600;
                home.SeenAt = at;
                home.Unsure = unsure;
                home.Name = name;
                home.Fw = fw;
                if (vehicleId != 0 && (home.VehicleId != vehicleId || home.Stays.Count == 0))
                {
                    var last = home.Stays.FirstOrDefault();
                    if (last != null && last.To == 0)
                    {
                        last.To = at;
                        left = last;
                    }
                    home.Stays.Insert(0, new CanaryStay { VehicleId = vehicleId, Car = car, Vin = vin, From = at, How = how, By = by });
                    if (home.Stays.Count > MaxStays)
                    {
                        home.Stays.RemoveRange(MaxStays, home.Stays.Count - MaxStays);
                    }
                    home.VehicleId = vehicleId;
                    home.Vin = vin;
                    changed = true;
                }
                else if (vehicleId != 0)
                {
                    var now = home.Stays[0];
                    if (car.Length > 0 && now.Car != car || vin.Length > 0 && now.Vin != vin)
                    {
                        if (car.Length > 0) now.Car = car;
                        if (vin.Length > 0) now.Vin = home.Vin = vin;
                        changed = true;
                    }
                }
                file.Devices[device] = home;
                if (changed)
                {
                    Save();
                }
                return left == null ? null : Copy(left);
            }
        }

        public void ForgetDevice(string device)
        {
            lock (_lock)
            {
                if (File().Devices.Remove(device)) Save();
            }
        }

        /// <summary>Every mention of one car becomes another: a new car was added, or turned out to be one of the garage's.</summary>
        public void Renumber(int from, int to, string car, string by)
        {
            lock (_lock)
            {
                var file = File();
                foreach (var home in file.Devices.Values)
                {
                    if (home.VehicleId == from) home.VehicleId = to;
                    foreach (var stay in home.Stays.Where(x => x.VehicleId == from))
                    {
                        stay.VehicleId = to;
                        stay.Car = car;
                        if (stay.By.Length == 0) stay.By = by;
                    }
                }
                foreach (var vin in file.Claims.Where(x => x.Value == from).Select(x => x.Key).ToList())
                {
                    file.Claims[vin] = to;
                }
                Save();
            }
        }

        /* ───── VINs ───── */

        public int ClaimOf(string vin)
        {
            lock (_lock)
            {
                return File().Claims.GetValueOrDefault(vin);
            }
        }

        /// <summary>What CANary reads as <paramref name="vin"/> is this car, whatever its own VIN says; 0 ends that.</summary>
        public void Claim(string vin, int vehicleId)
        {
            lock (_lock)
            {
                var file = File();
                if (vehicleId == 0 ? file.Claims.Remove(vin) : file.Claims.GetValueOrDefault(vin) != vehicleId)
                {
                    if (vehicleId != 0) file.Claims[vin] = vehicleId;
                    Save();
                }
            }
        }

        public Dictionary<string, CanaryNotMine> NotMine()
        {
            lock (_lock)
            {
                return Copy(File().NotMine);
            }
        }

        public bool IsNotMine(string key)
        {
            lock (_lock)
            {
                return key.Length > 0 && File().NotMine.ContainsKey(key);
            }
        }

        public void SetNotMine(string key, string? by, string car)
        {
            lock (_lock)
            {
                var file = File();
                if (by == null ? file.NotMine.Remove(key) : file.NotMine.TryAdd(key, new CanaryNotMine { At = Now, By = by, Car = car }))
                {
                    Save();
                }
            }
        }

        /* ───── cars that aren't in the garage yet ───── */

        public CanaryNewCar? NewCar(int id) => id < 0 ? _store.ReadState<CanaryNewCar>(id, "car.json") : null;

        public List<CanaryNewCar> NewCars() => _store.NewCars().Select(NewCar).Where(x => x != null).Select(x => x!).ToList();

        public void SaveNewCar(CanaryNewCar car) => _store.WriteState(car.Id, "car.json", car);

        /// <summary>
        /// The car with this VIN (or, when it gives none, found by this device), made if there is none. The number isn't
        /// used again, so a phone that still names an old one never gets another car.
        /// </summary>
        public CanaryNewCar NewCarFor(string vin, string device, int userId, long at)
        {
            lock (_lock)
            {
                var car = NewCars().FirstOrDefault(x => vin.Length > 0 ? x.Vin == vin : x.Vin.Length == 0 && x.Device == device);
                if (car == null)
                {
                    var file = File();
                    file.LastNew = Math.Max(file.LastNew, _store.NewCars().Select(x => -x).DefaultIfEmpty(0).Max()) + 1;
                    car = new CanaryNewCar { Id = -file.LastNew, Vin = vin, Device = device, Since = at, SeenAt = at, Users = { userId } };
                    Save();
                    SaveNewCar(car);
                }
                else if (!car.Users.Contains(userId) || at - car.SeenAt > 3600)
                {
                    if (!car.Users.Contains(userId)) car.Users.Add(userId);
                    car.SeenAt = Math.Max(car.SeenAt, at);
                    SaveNewCar(car);
                }
                return car;
            }
        }

        /* ───── phones, and whose they are ───── */

        public Dictionary<string, CanaryPhone> Phones()
        {
            lock (_lock)
            {
                return Copy(File().Phones);
            }
        }

        public void PhoneSeen(string name, int userId, string user, string phone)
        {
            if (string.IsNullOrWhiteSpace(name) || name.Length > 40)
            {
                return;
            }
            lock (_lock)
            {
                var file = File();
                long now = Now;
                if (!file.Phones.TryGetValue(name, out var known))
                {
                    if (file.Phones.Count >= 200) return; /* no list of made-up names grows without end */
                    file.Phones[name] = known = new CanaryPhone();
                }
                else if (known.UserId == userId && known.User == user && known.Phone == phone && now - known.SeenAt < 7 * 86400)
                {
                    return;
                }
                known.UserId = userId;
                known.User = user;
                known.Phone = phone;
                known.SeenAt = now;
                Save();
            }
        }

        /// <summary>The name drives with this phone get in the mileage log; empty goes back to the sign-in's own.</summary>
        public bool SetDriver(string phone, string driver)
        {
            lock (_lock)
            {
                if (!File().Phones.TryGetValue(phone, out var known))
                {
                    return false;
                }
                if (known.Driver != driver)
                {
                    known.Driver = driver;
                    Save();
                }
                return true;
            }
        }

        /// <summary>
        /// Who drove or rode along, from the phone that had CANary for the drive: the name someone chose for it, else whose
        /// sign-in it uses, else what the phone calls itself. A family that shares one sign-in sees the phones apart.
        /// </summary>
        public string DriverOf(string phone)
        {
            if (string.IsNullOrEmpty(phone))
            {
                return string.Empty;
            }
            lock (_lock)
            {
                var phones = File().Phones;
                if (!phones.TryGetValue(phone, out var p))
                {
                    return string.Empty;
                }
                if (p.Driver.Length > 0)
                {
                    return p.Driver;
                }
                bool shared = phones.Any(x => x.Key != phone && x.Value.UserId == p.UserId);
                return shared && p.Phone.Length > 0 ? (p.User.Length > 0 ? $"{p.User} ({p.Phone})" : p.Phone) : p.User.Length > 0 ? p.User : p.Phone;
            }
        }
    }
}
