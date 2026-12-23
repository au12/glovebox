using System.Globalization;
using System.Text.Json;
using CarCareTracker.Canary;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// Under /api/app (0.14): VINs, adding a vehicle, the cars CANary found that aren't in the garage yet, and which car
    /// each CANary is in. The phone apps and the web pages use the same addresses.
    /// </summary>
    public partial class AppApiController
    {
        private CanaryStore CanaryFiles => HttpContext.RequestServices.GetRequiredService<CanaryStore>();
        private CanaryRouter Router => HttpContext.RequestServices.GetRequiredService<CanaryRouter>();
        private VinDecoder Decoder => HttpContext.RequestServices.GetRequiredService<VinDecoder>();
        private CanaryCaller Caller => CanaryCaller.From(User);

        private const string CanaryOff = "CANary is switched off on this server.";

        // ---------------------------------------------------------------------------------------------
        // VINs
        // ---------------------------------------------------------------------------------------------

        /// <summary>
        /// What a VIN says about a car: year, make, model and fuel for a form, a line of details for people, and whether a car
        /// with it is in the garage already. Only its first 11 characters are looked up (NHTSA).
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [HttpGet]
        [Route("/api/app/vin/{vin}")]
        public async Task<IActionResult> LookUpVin(string vin)
        {
            string clean = Vin.Clean(vin);
            if (clean.Length < 5)
            {
                return Fail(400, "That is too short for a VIN.");
            }
            var d = await Decoder.LookUpAsync(clean, HttpContext.RequestAborted);
            var known = _vehicles.GetVehicles().FirstOrDefault(v => Vin.Of(v) == clean && (IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.View)));
            return Json(new
            {
                ok = true,
                vin = d.Vin,
                whole = d.Whole,
                /* false: the ninth character doesn't add up, so something was mistyped; null: this VIN has no such check */
                checkDigit = d.CheckDigit,
                year = d.Year > 0 ? d.Year : (int?)null,
                make = d.Make,
                model = d.Model,
                fuelType = d.Fuel,
                details = d.Summary,
                source = d.Source,
                vehicle = known == null ? null : new { id = known.Id, name = CanaryRouter.NameOf(known) }
            }, Web);
        }

        /// <summary>Sets or clears a vehicle's VIN: {"vin": "3VV..."}.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/app/vehicles/{vehicleId:int}/vin")]
        public IActionResult SetVin(int vehicleId, [FromBody] JsonElement body)
        {
            var vehicle = _vehicles.GetVehicleById(vehicleId);
            if (vehicle is not { Id: > 0 })
            {
                return Fail(404, "There is no such vehicle.");
            }
            string vin = body.ValueKind == JsonValueKind.Object ? Vin.Clean(Str(body, "vin")) : string.Empty;
            if (vin.Length is > 0 and < 5)
            {
                return Fail(400, "That is too short for a VIN.");
            }
            if (vin.Length == 17 && !Vin.IsFull(vin))
            {
                return Fail(400, "A VIN has no I, O or Q: they are easily taken for 1 and 0.");
            }
            if (vin.Length > 0 && _vehicles.GetVehicles().FirstOrDefault(v => v.Id != vehicleId && Vin.Of(v) == vin) is { } other)
            {
                bool visible = IsRoot || _userLogic.UserCanEditVehicle(UserId, other.Id, HouseholdPermission.View);
                return Fail(409, visible ? $"The {CanaryRouter.NameOf(other)} has that VIN already." : "Another vehicle on this server has that VIN already.");
            }
            Vin.Set(vehicle, vin);
            if (!_vehicles.SaveVehicle(vehicle))
            {
                return Fail(500, "The VIN could not be saved.");
            }
            Router.NewCars(Caller); /* a car CANary found with this VIN is this one: what was kept for it joins it */
            return Json(new { ok = true, vin, whole = Vin.IsFull(vin), checkDigit = Vin.CheckDigit(vin) }, Web);
        }

        /// <summary>
        /// Adds a vehicle: {"year": 2016, "make": "BMW", "model": "435i", "vin": "…", "licensePlate": "…", "fuelType": "Gasoline"}.
        /// The plate may be left out when there is a VIN. "newCar" names a car CANary found, whose drives then join it.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles")]
        public IActionResult AddVehicle([FromBody] JsonElement body)
        {
            if (body.ValueKind != JsonValueKind.Object)
            {
                return Fail(400, "Send the vehicle as JSON.");
            }
            int newCar = body.TryGetProperty("newCar", out var n) && n.TryGetInt32(out int number) ? Math.Abs(number) : 0;
            var found = newCar > 0 && CanaryFiles.Enabled ? Router.NewCarFor(Caller, -newCar) : null;
            if (newCar > 0 && found == null)
            {
                return Fail(404, "That car isn't waiting any more. Someone may have added it already.");
            }
            int year = body.TryGetProperty("year", out var y) && y.TryGetInt32(out int given) ? given : 0;
            string make = Str(body, "make").Trim(), model = Str(body, "model").Trim(), plate = Str(body, "licensePlate").Trim();
            string vin = Vin.Clean(Str(body, "vin"));
            if (vin.Length == 0 && found != null) vin = found.Vin;
            string fuel = Str(body, "fuelType") is "Diesel" or "Electric" ? Str(body, "fuelType") : "Gasoline";
            if (year is < 1900 or > 2200 || make.Length is 0 or > 80 || model.Length is 0 or > 120)
            {
                return Fail(400, "A vehicle needs a year, a make and a model.");
            }
            if (plate.Length == 0 && vin.Length == 0 && found == null)
            {
                return Fail(400, "A vehicle needs a license plate or a VIN.");
            }
            if (vin.Length > 0 && _vehicles.GetVehicles().Any(v => Vin.Of(v) == vin))
            {
                return Fail(409, "A vehicle with that VIN is in Glovebox already.");
            }
            var outcome = Upstream(api => api.AddVehicle(new VehicleImportModel
            {
                Year = year.ToString(CultureInfo.InvariantCulture),
                Make = make,
                Model = model,
                LicensePlate = plate.Length > 0 || vin.Length > 0 ? plate : "-",
                Vin = vin,
                FuelType = fuel
            }));
            if (!outcome.Success)
            {
                return Fail(outcome.Status, outcome.Message);
            }
            if (_vehicles.GetVehicleById(outcome.RecordId ?? 0) is not { Id: > 0 } added)
            {
                return Fail(500, "The vehicle could not be found again after it was added.");
            }
            if (added.LicensePlate == "-" && plate.Length == 0)
            {
                added.LicensePlate = string.Empty;
                _vehicles.SaveVehicle(added);
            }
            int drives = found == null ? 0 : Join(found.Id, added.Id);
            Router.NewCars(Caller);
            Response.StatusCode = 201;
            return Json(new { ok = true, id = added.Id, name = CanaryRouter.NameOf(added), drives }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // The cars CANary found, and where each CANary is
        // ---------------------------------------------------------------------------------------------

        private int Join(int newCarId, int vehicleId)
        {
            int moved = Router.Claim(newCarId, vehicleId, User.Identity?.Name ?? string.Empty);
            if (moved >= 0)
            {
                HttpContext.RequestServices.GetRequiredService<ICanaryLogic>().Joined(vehicleId, User, UserId);
            }
            return moved;
        }

        /// <summary>A car that isn't in the garage yet, as everyone who is asked about it sees it.</summary>
        internal static object ShapeNewCar(CanaryNewCar c, CanaryStore store, Func<int, string> nameOf) => new
        {
            id = -c.Id,
            vin = c.Vin,
            name = c.Name,
            year = c.Year > 0 ? c.Year : (int?)null,
            make = c.Make,
            model = c.Model,
            fuelType = c.Fuel,
            details = c.Details,
            device = c.Device,
            deviceName = store.GetDevice(c.Id)?.Name ?? string.Empty,
            since = c.Since,
            seenAt = c.SeenAt,
            drives = store.TripsSnapshot(c.Id).Count,
            /* a car in the garage whose VIN is one or two characters off: most likely this one, with a typo */
            near = c.Near > 0 && nameOf(c.Near) is { Length: > 0 } near ? new { id = c.Near, name = near } : null
        };

        /// <summary>One CANary and the cars it has been in, newest first.</summary>
        internal static object ShapeHome(string device, CanaryDeviceHome home, CanaryStore store, Func<int, string> nameOf) => new
        {
            device,
            /* what a phone needs to pair with it, wherever it is now: also in a car that isn't in the garage yet */
            linkCode = home.VehicleId != 0 && store.GetDevice(home.VehicleId) is { } known && known.Device == device && known.LinkCode is { Length: > 0 } code ? code : null,
            name = home.Name,
            firmware = home.Fw,
            vehicleId = Math.Max(0, home.VehicleId),
            newCar = home.VehicleId < 0 ? -home.VehicleId : (int?)null,
            vin = home.Vin,
            seenAt = home.SeenAt,
            /* it was unplugged and hasn't said which car it is in since */
            unsure = home.Unsure,
            stays = home.Stays.Select(s => new
            {
                vehicleId = Math.Max(0, s.VehicleId),
                car = nameOf(s.VehicleId) is { Length: > 0 } now ? now : s.Car,
                vin = s.Vin,
                from = s.From,
                to = s.To > 0 ? s.To : (long?)null,
                how = s.How,
                by = s.By
            })
        };

        private Func<int, string> Names()
        {
            var all = _vehicles.GetVehicles().ToDictionary(v => v.Id, CanaryRouter.NameOf);
            return id => all.GetValueOrDefault(id, string.Empty);
        }

        private bool MaySee(CanaryDeviceHome home) => IsRoot || (home.VehicleId > 0 ? _userLogic.UserCanEditVehicle(UserId, home.VehicleId, HouseholdPermission.Edit)
            : home.VehicleId < 0 ? Router.NewCarFor(Caller, home.VehicleId) != null
            : home.Stays.Any(s => s.VehicleId > 0 && _userLogic.UserCanEditVehicle(UserId, s.VehicleId, HouseholdPermission.Edit)));

        /// <summary>
        /// Every CANary this person may manage with the car it is in and those it was in, the cars they are asked about, the
        /// ones someone said aren't theirs, and the phones that carry drives.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpGet]
        [Route("/api/app/canary/cars")]
        public IActionResult CanaryCars()
        {
            var store = CanaryFiles;
            if (!store.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            var newCars = Router.NewCars(Caller);
            var names = Names();
            return Json(new
            {
                ok = true,
                devices = store.Cars.Homes().Where(x => MaySee(x.Value)).OrderByDescending(x => x.Value.SeenAt).Select(x => ShapeHome(x.Key, x.Value, store, names)).ToList(),
                newCars = newCars.Select(c => ShapeNewCar(c, store, names)).ToList(),
                notMine = IsAdminUser ? store.Cars.NotMine().Select(x => new { key = x.Key, car = x.Value.Car, by = x.Value.By, at = x.Value.At }).ToList() : null,
                phones = store.Cars.Phones().Where(x => IsAdminUser || x.Value.UserId == UserId)
                    .Select(x => new { phone = x.Key, shown = x.Value.Phone, user = x.Value.User, driver = x.Value.Driver, seenAt = x.Value.SeenAt }).ToList()
            }, Web);
        }

        /// <summary>"It's one of my cars": {"vehicleId": 3}. Its drives join that vehicle, which gets the VIN.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/cars/{id:int}/claim")]
        public IActionResult ClaimNewCar(int id, [FromBody] JsonElement body)
        {
            if (!CanaryFiles.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            if (Router.NewCarFor(Caller, -id) == null)
            {
                return Fail(404, "That car isn't waiting any more. Someone may have added it already.");
            }
            int vehicleId = body.ValueKind == JsonValueKind.Object && body.TryGetProperty("vehicleId", out var v) && v.TryGetInt32(out int given) ? given : 0;
            if (body.ValueKind == JsonValueKind.Object && body.TryGetProperty("newest", out var newest) && newest.ValueKind == JsonValueKind.True)
            {
                /* the web page's own dialog just added it, and doesn't learn its number */
                vehicleId = _vehicles.GetVehicles().Where(x => IsRoot || _userLogic.UserCanEditVehicle(UserId, x.Id, HouseholdPermission.Edit)).Select(x => x.Id).DefaultIfEmpty(0).Max();
            }
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 } vehicle)
            {
                return Fail(404, "There is no such vehicle.");
            }
            if (!IsRoot && !_userLogic.UserCanEditVehicle(UserId, vehicleId, HouseholdPermission.Edit))
            {
                return Fail(403, "This sign-in isn't allowed to change that vehicle.");
            }
            int drives = Join(-id, vehicleId);
            return drives < 0 ? Fail(500, "That could not be saved.") : Json(new { ok = true, id = vehicleId, name = CanaryRouter.NameOf(vehicle), drives }, Web);
        }

        /// <summary>"Not my car": what was kept of it goes, and what CANary records there isn't kept until an admin takes that back.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/cars/{id:int}/dismiss")]
        public IActionResult DismissNewCar(int id)
        {
            if (!CanaryFiles.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            if (Router.NewCarFor(Caller, -id) == null)
            {
                return Fail(404, "That car isn't waiting any more. Someone may have added it already.");
            }
            Router.NotMine(-id, User.Identity?.Name ?? string.Empty);
            return Json(new { ok = true }, Web);
        }

        /// <summary>Takes "Not my car" back: {"key": "…"}, the VIN or device it was said about. Admins only.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/cars/mine")]
        public IActionResult MineAfterAll([FromBody] JsonElement body)
        {
            if (!CanaryFiles.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            if (!IsAdminUser)
            {
                return Fail(403, "Only an admin can take that back.");
            }
            CanaryFiles.Cars.SetNotMine(body.ValueKind == JsonValueKind.Object ? Str(body, "key") : string.Empty, null, string.Empty);
            return Json(new { ok = true }, Web);
        }

        /// <summary>
        /// Puts a CANary in another vehicle by hand: {"vehicleId": 3}. When its car gives a VIN, that VIN is this vehicle's from
        /// then on, and the drives recorded with it come along.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/devices/{device}/car")]
        public IActionResult PutDevice(string device, [FromBody] JsonElement body)
        {
            var store = CanaryFiles;
            if (!store.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            if (store.Cars.Home(device) is not { } home || !MaySee(home))
            {
                return Fail(404, "Glovebox doesn't know that CANary.");
            }
            int vehicleId = body.ValueKind == JsonValueKind.Object && body.TryGetProperty("vehicleId", out var v) && v.TryGetInt32(out int given) ? given : 0;
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 } vehicle)
            {
                return Fail(404, "There is no such vehicle.");
            }
            if (!IsRoot && !_userLogic.UserCanEditVehicle(UserId, vehicleId, HouseholdPermission.Edit))
            {
                return Fail(403, "This sign-in isn't allowed to change that vehicle.");
            }
            int drives = home.VehicleId < 0 ? Join(home.VehicleId, vehicleId) : Router.Assign(device, vehicleId, Caller);
            return drives < 0 ? Fail(500, "That could not be saved.") : Json(new { ok = true, id = vehicleId, name = CanaryRouter.NameOf(vehicle), drives }, Web);
        }

        /// <summary>The name drives with a phone get in the mileage log: {"phone": "Pixel 9 1a2b", "driver": "Sam"}. Empty goes back to the sign-in's own.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/phones")]
        public IActionResult NamePhone([FromBody] JsonElement body)
        {
            var store = CanaryFiles;
            if (!store.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            string phone = body.ValueKind == JsonValueKind.Object ? Str(body, "phone") : string.Empty;
            if (!store.Cars.Phones().TryGetValue(phone, out var known) || (!IsAdminUser && known.UserId != UserId))
            {
                return Fail(404, "Glovebox doesn't know that phone.");
            }
            store.Cars.SetDriver(phone, AppTokens.Clean(Str(body, "driver"), string.Empty, 60));
            return Json(new { ok = true, driver = store.Cars.DriverOf(phone) }, Web);
        }

        /// <summary>Who drove, for one drive: {"driver": "Sam"}. Empty goes back to whose phone was along.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/app/vehicles/{vehicleId:int}/drives/{tripId}/driver")]
        public IActionResult SetDriver(int vehicleId, string tripId, [FromBody] JsonElement body)
        {
            var store = CanaryFiles;
            if (!store.Enabled)
            {
                return Fail(404, CanaryOff);
            }
            if (store.GetTrip(vehicleId, tripId) is not { } trip)
            {
                return Fail(404, "There is no such drive.");
            }
            string driver = body.ValueKind == JsonValueKind.Object ? AppTokens.Clean(Str(body, "driver"), string.Empty, 60) : string.Empty;
            var said = store.ReadState<Dictionary<string, string>>(vehicleId, CanaryStore.DriversFile) ?? new();
            if (driver.Length == 0 || driver == store.Cars.DriverOf(trip.Phone)) said.Remove(tripId); else said[tripId] = driver;
            store.WriteState(vehicleId, CanaryStore.DriversFile, said);
            return Json(new { ok = true, driver = said.GetValueOrDefault(tripId, store.Cars.DriverOf(trip.Phone)) }, Web);
        }
    }
}
