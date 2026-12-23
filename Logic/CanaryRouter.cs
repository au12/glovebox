using System.Security.Claims;
using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    /// <summary>Whoever brings something from a CANary: a phone, or the device itself with a key of its own.</summary>
    public sealed record CanaryCaller(int UserId, bool Root, string Name)
    {
        public static CanaryCaller From(ClaimsPrincipal user) => new(
            int.Parse(user.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1"), user.IsInRole(nameof(UserData.IsRootUser)), user.Identity?.Name ?? string.Empty);
    }

    /// <summary>Which car something belongs to, and how that is known.</summary>
    public sealed class CanaryRoute
    {
        /// <summary>The car: a vehicle's number, negative for one that isn't in the garage yet, 0 when it isn't known (<see cref="How"/> says why).</summary>
        public int VehicleId { get; init; }
        /// <summary>One of the constants below.</summary>
        public string How { get; init; } = Unknown;
        /// <summary>What the car is called, for people.</summary>
        public string Car { get; init; } = string.Empty;
        public CanaryNewCar? NewCar { get; init; }
        /// <summary>The device came here from another car with this check-in.</summary>
        public CanaryStay? Left { get; set; }

        /// <summary>The VIN CANary read is this vehicle's.</summary>
        public const string ByVin = "vin";
        /// <summary>Someone said that what reads this VIN is this vehicle.</summary>
        public const string Claimed = "person";
        /// <summary>The device was set up for this vehicle, whose VIN wasn't known: it is now.</summary>
        public const string Learned = "setup";
        /// <summary>The one vehicle of that maker, model year (and model) whose VIN wasn't known.</summary>
        public const string Guess = "guess";
        /// <summary>The only vehicle there is.</summary>
        public const string Only = "only";
        /// <summary>The car gives no VIN: where the device was all along.</summary>
        public const string Stayed = "stayed";
        /// <summary>The device was unplugged and this car says no VIN, although the one before did.</summary>
        public const string Unsure = "unsure";
        public const string New = "new";
        public const string Unknown = "unknown";
        public const string NotMine = "not_mine";
        /// <summary>It is another person's vehicle on this server.</summary>
        public const string Denied = "denied";
    }

    /// <summary>
    /// Decides which car a check-in or a drive belongs to. The VIN CANary reads decides, never the phone that brings it:
    /// a CANary stays in its car, people drive each other's, and one that is moved must not put its drives on the car it
    /// was in before. In order:
    ///
    /// 1. The vehicle with that VIN, or the one someone said it is.
    /// 2. The vehicle the device was set up for or was in, when that one has no VIN yet and the VIN doesn't contradict
    ///    its make and year. The VIN is saved to it.
    /// 3. The only vehicle it can be, by maker and model year. The VIN is saved to it.
    /// 4. A new car: its drives are kept apart, and Glovebox offers to add it.
    ///
    /// A car that gives no VIN stays with the vehicle its device was in; when the device was unplugged in between, the
    /// odometer has to fit. Lives outside Logic/Canary, which the self-test links on its own.
    /// </summary>
    public sealed class CanaryRouter
    {
        private readonly CanaryStore _store;
        private readonly CanaryCars _cars;
        private readonly IVehicleDataAccess _vehicles;
        private readonly IUserLogic _userLogic;
        private readonly IVehicleLogic _vehicleLogic;
        private readonly INtfyNotificationLogic _ntfy;
        private readonly VinDecoder _decoder;
        private readonly ILogger<CanaryRouter> _logger;
        private readonly object _lock = new();

        /// <summary>An odometer entered by hand may be a little ahead of the car's own.</summary>
        private const int OdometerSlack = 100;
        /// <summary>Further than anyone drives between two drives CANary records; only looked at when the device was unplugged.</summary>
        private const int OdometerJump = 3000;
        /// <summary>Nothing came from a new car for this long: nobody is going to add it.</summary>
        private const long NewCarDays = 120;

        public CanaryRouter(CanaryStore store, IVehicleDataAccess vehicles, IUserLogic userLogic, IVehicleLogic vehicleLogic, INtfyNotificationLogic ntfy,
            VinDecoder decoder, ILogger<CanaryRouter> logger)
        {
            _store = store;
            _cars = store.Cars;
            _vehicles = vehicles;
            _userLogic = userLogic;
            _vehicleLogic = vehicleLogic;
            _ntfy = ntfy;
            _decoder = decoder;
            _logger = logger;
        }

        public static string NameOf(Vehicle? v) => v == null ? string.Empty : $"{v.Year} {v.Make} {v.Model}".Trim();

        private bool MayEdit(CanaryCaller who, int vehicleId) => who.Root || _userLogic.UserCanEditVehicle(who.UserId, vehicleId, HouseholdPermission.Edit);

        private static bool Sold(Vehicle v) => !string.IsNullOrWhiteSpace(v.SoldDate);

        /// <summary>
        /// The VINs of cars that had a CANary before vehicles had a VIN of their own (0.14) are saved to them, once. Called
        /// from the housekeeping and before the first question, whichever comes first.
        /// </summary>
        public void Prepare()
        {
            if (_prepared || !_store.Enabled)
            {
                return;
            }
            lock (_lock)
            {
                if (_prepared)
                {
                    return;
                }
                var all = _vehicles.GetVehicles();
                var taken = all.Select(Vin.Of).Where(x => x.Length > 0).ToHashSet();
                foreach (int id in _store.Vehicles())
                {
                    var device = _store.GetDevice(id);
                    var vehicle = all.FirstOrDefault(v => v.Id == id);
                    string vin = device?.HomeVin is { Length: 17 } home ? home : device?.Vin ?? string.Empty;
                    if (vehicle == null || !Vin.IsFull(vin) || Vin.Of(vehicle).Length > 0 || taken.Contains(vin))
                    {
                        continue;
                    }
                    Vin.Set(vehicle, vin);
                    _vehicles.SaveVehicle(vehicle);
                    taken.Add(vin);
                    _logger.LogInformation($"CANary: the VIN it reads was saved to vehicle {id}");
                }
                _prepared = true;
            }
        }
        private volatile bool _prepared;

        /// <summary>
        /// Which car this is. <paramref name="hint"/> is the vehicle the caller names (0: none): what someone picked, or what
        /// a phone app or a CANary from before 0.14 believes. <paramref name="drive"/>: a finished drive, so a car that says no
        /// VIN isn't going to any more.
        /// </summary>
        public CanaryRoute Find(CanaryCaller who, string device, string? vin, bool unsure, int hint, double? odometerKm, bool drive)
        {
            Prepare();
            lock (_lock)
            {
                var all = _vehicles.GetVehicles();
                Vehicle? Car(int id) => id > 0 ? all.FirstOrDefault(v => v.Id == id) : null;
                CanaryRoute To(Vehicle v, string how) => new() { VehicleId = v.Id, How = how, Car = NameOf(v) };
                string read = Vin.Clean(vin);
                var home = _cars.Home(device);

                if (Vin.IsFull(read))
                {
                    var found = Car(_cars.ClaimOf(read));
                    string how = CanaryRoute.Claimed;
                    if (found == null)
                    {
                        how = CanaryRoute.ByVin;
                        var same = all.Where(v => Vin.Of(v) == read).ToList();
                        found = same.FirstOrDefault(v => v.Id == hint) ?? same.FirstOrDefault(v => v.Id == home?.VehicleId)
                            ?? same.OrderBy(Sold).FirstOrDefault(v => MayEdit(who, v.Id)) ?? same.FirstOrDefault();
                    }
                    if (found != null)
                    {
                        return MayEdit(who, found.Id) ? To(found, how) : new CanaryRoute { How = CanaryRoute.Denied, Car = NameOf(found) };
                    }
                    if (_cars.IsNotMine(read))
                    {
                        return new CanaryRoute { How = CanaryRoute.NotMine };
                    }
                    foreach (int id in new[] { hint, home?.VehicleId ?? 0 }.Distinct())
                    {
                        if (Car(id) is { } car && Vin.Of(car).Length == 0 && MayEdit(who, car.Id) && Vin.Fits(read, car.Year, car.Make) && OdometerFits(car, odometerKm, false))
                        {
                            return Learn(car, read, To(car, CanaryRoute.Learned));
                        }
                    }
                    var free = all.Where(v => !Sold(v) && Vin.Of(v).Length == 0 && MayEdit(who, v.Id)).ToList();
                    var guess = Vin.Guess(read, free, v => (v.Year, v.Make));
                    if (guess == null && free.Count == 1 && Vin.Fits(read, free[0].Year, free[0].Make) && all.Count(v => !Sold(v) && MayEdit(who, v.Id)) == 1)
                    {
                        guess = free[0];
                    }
                    if (guess != null && OdometerFits(guess, odometerKm, false))
                    {
                        return Learn(guess, read, To(guess, CanaryRoute.Guess));
                    }
                    return NewCar(who, read, device, all);
                }

                if (unsure)
                {
                    if (Car(home is { VehicleId: not 0 } ? home.VehicleId : hint) is not { } before || !MayEdit(who, before.Id))
                    {
                        return drive ? NewCar(who, string.Empty, device, all) : new CanaryRoute();
                    }
                    /* the car is only believed to be the same when its odometer says so; without one, it is the likelier of the two */
                    return drive && !OdometerFits(before, odometerKm, true) ? NewCar(who, string.Empty, device, all) : To(before, CanaryRoute.Unsure);
                }

                /* this car gives no VIN, or hasn't said it yet */
                if (Car(home?.VehicleId ?? 0) is { } stayed && MayEdit(who, stayed.Id))
                {
                    return To(stayed, CanaryRoute.Stayed);
                }
                if (Car(hint) is { } named)
                {
                    return MayEdit(who, named.Id) ? To(named, CanaryRoute.Learned) : new CanaryRoute { How = CanaryRoute.Denied, Car = NameOf(named) };
                }
                if (!drive)
                {
                    /* only for those who are asked about that car: anyone can name a device */
                    return home is { VehicleId: < 0 } && NewCarFor(who, home.VehicleId) is { } waiting
                        ? new CanaryRoute { VehicleId = waiting.Id, How = CanaryRoute.New, Car = waiting.Name, NewCar = waiting } : new CanaryRoute();
                }
                var mine = all.Where(v => !Sold(v) && MayEdit(who, v.Id)).ToList();
                var here = mine.Count == 1 ? To(mine[0], CanaryRoute.Only) : NewCar(who, string.Empty, device, all);
                /* A finished drive says for certain that its car gives no VIN. A device nobody has placed yet is in this one:
                   its next check-ins go there too, and with it when someone says which car it is. */
                if (here.VehicleId != 0 && home is not { VehicleId: not 0 } && device.Length > 0 && !CanaryDevice.IsPhone(device))
                {
                    _cars.Seen(device, here.VehicleId, here.Car, string.Empty, false, here.How, string.Empty, home?.Name ?? string.Empty, home?.Fw ?? string.Empty,
                        Math.Max(DateTimeOffset.UtcNow.ToUnixTimeSeconds(), home?.SeenAt ?? 0));
                }
                return here;
            }
        }

        private CanaryRoute Learn(Vehicle car, string vin, CanaryRoute route)
        {
            Vin.Set(car, vin);
            _vehicles.SaveVehicle(car);
            _logger.LogInformation($"CANary: vehicle {car.Id} got its VIN from the car ({route.How})");
            return route;
        }

        private CanaryRoute NewCar(CanaryCaller who, string vin, string device, List<Vehicle> all)
        {
            string key = vin.Length > 0 ? vin : device;
            if (_cars.IsNotMine(key))
            {
                return new CanaryRoute { How = CanaryRoute.NotMine };
            }
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            var car = _cars.NewCarFor(vin, device, who.UserId, now);
            if (car.Since == now && vin.Length > 0 && car.Make.Length == 0)
            {
                var known = VinDecoder.Offline(vin);
                car.Year = known.Year;
                car.Make = known.Make;
                /* probably this one, with a VIN someone mistyped */
                car.Near = all.Where(v => MayEdit(who, v.Id) && Vin.Distance(Vin.Of(v), vin) is 1 or 2).Select(v => v.Id).FirstOrDefault();
                _cars.SaveNewCar(car);
                _logger.LogInformation($"CANary: {device} is in a car that isn't in the garage (new car {-car.Id})");
            }
            if (vin.Length > 0 && !car.Decoded)
            {
                _ = DecodeAsync(car.Id, who);
            }
            return new CanaryRoute { VehicleId = car.Id, How = CanaryRoute.New, Car = car.Name, NewCar = car };
        }

        /// <summary>
        /// Looks the new car's VIN up, so people are asked about "2016 BMW 435i" and not a number. Knowing the model can also
        /// settle it: two BMWs of that year, but only one 435i.
        /// </summary>
        private async Task DecodeAsync(int id, CanaryCaller who)
        {
            lock (_decoding)
            {
                if (!_decoding.Add(id)) return;
            }
            try
            {
                if (_cars.NewCar(id) is not { Decoded: false } car)
                {
                    return;
                }
                var known = await _decoder.LookUpAsync(car.Vin);
                car = _cars.NewCar(id);
                if (car == null || known.Source != "nhtsa")
                {
                    return; /* no answer: asked again with the next check-in */
                }
                car.Year = known.Year;
                car.Make = known.Make;
                car.Model = known.Model;
                car.Details = known.Summary;
                car.Fuel = known.Fuel;
                car.Decoded = true;
                _cars.SaveNewCar(car);
                if (known.Model.Length < 2)
                {
                    return;
                }
                lock (_lock)
                {
                    static string Plain(string s) => new(s.ToLowerInvariant().Where(char.IsLetterOrDigit).ToArray());
                    string model = Plain(known.Model);
                    var same = _vehicles.GetVehicles().Where(v => !Sold(v) && Vin.Of(v).Length == 0 && MayEdit(who, v.Id) && v.Year > 0 && Math.Abs(v.Year - known.Year) <= 1
                        && Plain(v.Make).Length > 0 && (Plain(known.Make).Contains(Plain(v.Make)) || Plain(v.Make).Contains(Plain(known.Make)) || Vin.Fits(car.Vin, v.Year, v.Make) && Vin.Maker(car.Vin) != null)
                        && Plain(v.Model).Length > 1 && (Plain(v.Model).Contains(model) || model.Contains(Plain(v.Model)))).ToList();
                    var exact = same.Where(v => v.Year == known.Year).ToList();
                    if ((exact.Count == 1 ? exact[0] : same.Count == 1 ? same[0] : null) is { } match && OdometerFits(match, _store.GetDevice(id)?.OdometerKm, false))
                    {
                        Claim(id, match.Id, string.Empty);
                    }
                }
            }
            catch (Exception ex)
            {
                _logger.LogWarning($"CANary: the VIN of new car {-id} could not be looked up: {ex.Message}");
            }
            finally
            {
                lock (_decoding) _decoding.Remove(id);
            }
        }
        private readonly HashSet<int> _decoding = new();

        /// <summary>
        /// Whether this odometer can be the vehicle's: it never runs backwards. <paramref name="near"/> also asks that it
        /// hasn't jumped ahead, for a car that is only believed to be the same.
        /// </summary>
        private bool OdometerFits(Vehicle car, double? km, bool near)
        {
            if (km is not > 0)
            {
                return true;
            }
            int highest = _vehicleLogic.GetMaxMileage(car.Id);
            if (highest <= 0)
            {
                return true;
            }
            var settings = _store.GetSettings(car.Id);
            /* the unit of its records isn't known until CANary has been in it: kilometres, the larger number, contradicts least */
            bool known = settings.OdometerUnit is "mi" or "km";
            int reading = CanaryLogic.ToVehicleUnit(km.Value, known ? settings : new CanarySettings { OdometerUnit = "km" });
            return reading >= highest - OdometerSlack && (!near || !known || reading <= highest + OdometerJump);
        }

        /// <summary>
        /// A check-in: the device is in this car now. Notes it, tells people when it came from another one, and marks the car
        /// it left. One in no known car is noted too, so that someone can say which one it is.
        /// </summary>
        public void CheckedIn(CanaryRoute route, string device, string vin, bool unsure, string name, string fw, CanaryCaller who, long at)
        {
            if (device.Length == 0 || CanaryDevice.IsPhone(device))
            {
                return; /* a phone with a dongle goes from car to car all day: it has no home to keep */
            }
            var left = _cars.Seen(device, route.How == CanaryRoute.Unsure ? 0 : route.VehicleId, route.Car, Vin.Clean(vin), unsure, route.How, string.Empty, name, fw, at);
            if (left == null || left.VehicleId == route.VehicleId || left.VehicleId == 0)
            {
                return;
            }
            route.Left = left;
            if (left.VehicleId > 0 && _store.GetDevice(left.VehicleId) is { } old && old.Device == device)
            {
                old.LeftAt = at;
                old.LeftTo = route.Car;
                _store.SaveDevice(left.VehicleId, old);
            }
            string from = NameOf(left.VehicleId > 0 ? _vehicles.GetVehicleById(left.VehicleId) : null);
            if (from.Length == 0) from = left.Car;
            left.Car = from;
            _logger.LogInformation($"CANary: {device} moved from vehicle {left.VehicleId} to {route.VehicleId} ({route.How})");
            var tell = _vehicles.GetVehicleById(route.VehicleId > 0 ? route.VehicleId : left.VehicleId);
            if (tell == null || tell.Id == default || !_store.GetSettings(tell.Id).Notify)
            {
                return;
            }
            string title = route.VehicleId > 0 ? $"CANary moved to the {route.Car}" : "CANary is in a car that isn't in your garage";
            string text = route.VehicleId > 0
                ? $"{(from.Length > 0 ? $"It was in the {from} before. " : "")}It read the VIN by itself, so its drives and odometer now go to the {route.Car}."
                : $"{(from.Length > 0 ? $"It was in the {from} before. " : "")}{(route.NewCar!.Name.Length > 0 ? $"It looks like a {route.NewCar.Name}. " : "")}Its drives are kept: open Glovebox to add the car.";
            _ = Task.Run(async () =>
            {
                try
                {
                    await _ntfy.SendVehicleAlertAsync(tell, title, text, 3, new List<string> { "car" }, "canary");
                }
                catch (Exception ex)
                {
                    _logger.LogWarning($"CANary: the notice about {device} could not be sent: {ex.Message}");
                }
            });
        }

        /* ───── cars that aren't in the garage yet ───── */

        /// <summary>
        /// The new cars this person is asked about: found by their phone or key, or any for the owner account. One whose VIN
        /// was given to a vehicle meanwhile is that vehicle.
        /// </summary>
        public List<CanaryNewCar> NewCars(CanaryCaller who)
        {
            if (!_store.Enabled)
            {
                return new();
            }
            var result = new List<CanaryNewCar>();
            List<Vehicle>? all = null;
            foreach (var car in _cars.NewCars())
            {
                if (car.Vin.Length > 0)
                {
                    all ??= _vehicles.GetVehicles();
                    if (all.FirstOrDefault(v => Vin.Of(v) == car.Vin) is { } added)
                    {
                        Claim(car.Id, added.Id, string.Empty);
                        continue;
                    }
                }
                if (who.Root || car.Users.Contains(who.UserId))
                {
                    if (car.Vin.Length > 0 && !car.Decoded) _ = DecodeAsync(car.Id, who);
                    result.Add(car);
                }
            }
            return result;
        }

        public CanaryNewCar? NewCarFor(CanaryCaller who, int id) => _cars.NewCar(id) is { } car && (who.Root || car.Users.Contains(who.UserId)) ? car : null;

        /// <summary>
        /// The new car is this vehicle: it was just added, or turned out to be there already. Everything kept for it moves
        /// over, and the vehicle gets the VIN, unless it has a clearly different one: then what reads this VIN counts as this
        /// vehicle all the same (an engine computer from another car still says that one's).
        /// </summary>
        public int Claim(int newCarId, int vehicleId, string by)
        {
            lock (_lock)
            {
                var car = _cars.NewCar(newCarId);
                var vehicle = _vehicles.GetVehicleById(vehicleId);
                if (car == null || vehicle == null || vehicle.Id == default)
                {
                    return -1;
                }
                if (car.Vin.Length > 0)
                {
                    string own = Vin.Of(vehicle);
                    if (own.Length == 0 || Vin.Distance(own, car.Vin) is 1 or 2)
                    {
                        Vin.Set(vehicle, car.Vin);
                        _vehicles.SaveVehicle(vehicle);
                    }
                    else if (own != car.Vin)
                    {
                        _cars.Claim(car.Vin, vehicleId);
                    }
                }
                _cars.Renumber(newCarId, vehicleId, NameOf(vehicle), by);
                int moved = _store.MoveAll(newCarId, vehicleId);
                _logger.LogInformation($"CANary: new car {-newCarId} is vehicle {vehicleId} now, with {moved} drive(s)");
                return moved;
            }
        }

        /// <summary>"Not my car": what was kept goes, and nothing more is kept until someone takes it back.</summary>
        public void NotMine(int newCarId, string by)
        {
            lock (_lock)
            {
                if (_cars.NewCar(newCarId) is not { } car)
                {
                    return;
                }
                _cars.SetNotMine(car.Vin.Length > 0 ? car.Vin : car.Device, by, car.Name.Length > 0 ? car.Name : "A car without a VIN");
                _cars.Renumber(newCarId, 0, car.Name.Length > 0 ? car.Name : "Not your car", by);
                _store.DeleteVehicle(newCarId);
            }
        }

        /// <summary>
        /// Someone says a device is in this vehicle, whatever Glovebox thinks. When its car gives a VIN, that VIN is this
        /// vehicle's from now on, and the drives recorded with it come along.
        /// </summary>
        public int Assign(string device, int vehicleId, CanaryCaller who)
        {
            lock (_lock)
            {
                var vehicle = _vehicles.GetVehicleById(vehicleId);
                var home = _cars.Home(device);
                if (vehicle == null || vehicle.Id == default || home == null)
                {
                    return -1;
                }
                if (home.VehicleId < 0)
                {
                    return Claim(home.VehicleId, vehicleId, who.Name);
                }
                int from = home.VehicleId, moved = 0;
                long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                if (Vin.IsFull(home.Vin) && !home.Unsure)
                {
                    var before = from > 0 ? _vehicles.GetVehicleById(from) : null;
                    string own = Vin.Of(vehicle);
                    if (before != null && before.Id != vehicleId && Vin.Of(before) == home.Vin)
                    {
                        Vin.Set(before, own); /* the two were mixed up: each gets the other's */
                        _vehicles.SaveVehicle(before);
                        own = string.Empty;
                    }
                    if (own.Length == 0 || own == home.Vin)
                    {
                        Vin.Set(vehicle, home.Vin);
                        _vehicles.SaveVehicle(vehicle);
                        _cars.Claim(home.Vin, 0);
                    }
                    else
                    {
                        _cars.Claim(home.Vin, vehicleId);
                    }
                    if (from > 0 && from != vehicleId)
                    {
                        foreach (var trip in _store.TripsSnapshot(from).Where(t => t.Vin == home.Vin))
                        {
                            if (_store.MoveTrip(from, vehicleId, trip.Id)) moved++;
                        }
                    }
                }
                if (from > 0 && from != vehicleId && _store.GetDevice(from) is { } old && old.Device == device)
                {
                    var here = _store.GetDevice(from)!;
                    old.LeftAt = now;
                    old.LeftTo = NameOf(vehicle);
                    _store.SaveDevice(from, old);
                    here.HomeVin = string.Empty;
                    here.LastOdometerRecorded = 0;
                    here.LastOdometerRecordedAt = here.LastOdometerReadAt = 0;
                    _store.SaveDevice(vehicleId, here);
                }
                _cars.Seen(device, vehicleId, NameOf(vehicle), home.Vin, false, CanaryRoute.Claimed, who.Name, home.Name, home.Fw, Math.Max(now, home.SeenAt));
                _logger.LogInformation($"CANary: {device} was put in vehicle {vehicleId} by hand, with {moved} drive(s)");
                return moved;
            }
        }

        /// <summary>Hourly: new cars nobody added and nothing came from any more.</summary>
        public void Housekeeping()
        {
            Prepare();
            long limit = DateTimeOffset.UtcNow.ToUnixTimeSeconds() - NewCarDays * 86400;
            foreach (var car in _cars.NewCars().Where(x => x.SeenAt < limit))
            {
                _cars.Renumber(car.Id, 0, car.Name, string.Empty);
                _store.DeleteVehicle(car.Id);
                _logger.LogInformation($"CANary: new car {-car.Id} was never added and is forgotten");
            }
            foreach (int id in _store.NewCars())
            {
                _store.CleanLeftovers(id);
                if (_cars.NewCar(id) == null) _store.DeleteVehicle(id); /* a folder without its description */
            }
        }
    }
}
