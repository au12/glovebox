using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.Filters;
using System.Globalization;
using System.Security.Claims;
using System.Text.Json;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// CANary: the device-facing API a dongle talks to (/api/canary/...), and the pages that turn what
    /// it uploads into a weekly health report with the raw data behind it.
    /// </summary>
    [Authorize]
    public class CanaryController : Controller
    {
        private readonly CanaryStore _store;
        private readonly CanaryReportBuilder _reports;
        private readonly CanaryCodeBook _codeBook;
        private readonly CanaryGuide _guide;
        private readonly ICanaryLogic _logic;
        private readonly IVehicleDataAccess _vehicles;
        private readonly IUserLogic _userLogic;
        private readonly IConfigHelper _config;
        private readonly ILogger<CanaryController> _logger;
        private readonly IServiceRecordDataAccess _service;
        private readonly ICollisionRecordDataAccess _repairs;
        private readonly CanaryRecalls _recalls;
        private readonly CanaryKeys _keys;
        private readonly CanaryRouter _router;

        public CanaryController(CanaryStore store, CanaryReportBuilder reports, CanaryCodeBook codeBook, CanaryGuide guide, ICanaryLogic logic,
            IVehicleDataAccess vehicles, IUserLogic userLogic, IConfigHelper config, ILogger<CanaryController> logger,
            IServiceRecordDataAccess service, ICollisionRecordDataAccess repairs, CanaryRecalls recalls, CanaryKeys keys, CanaryRouter router)
        {
            _keys = keys;
            _router = router;
            _recalls = recalls;
            _service = service;
            _repairs = repairs;
            _store = store;
            _reports = reports;
            _codeBook = codeBook;
            _guide = guide;
            _logic = logic;
            _vehicles = vehicles;
            _userLogic = userLogic;
            _config = config;
            _logger = logger;
        }

        private int GetUserID() => int.Parse(User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1");

        /// <summary>The device reads a few fixed field names, so replies are written out exactly rather than left to the app's JSON conventions.</summary>
        private ContentResult Reply(object value, int status = 200)
        {
            Response.StatusCode = status;
            return Content(JsonSerializer.Serialize(value), "application/json");
        }
        private ContentResult Refuse(string error, int status = 400)
        {
            Middleware.RequestTrace.Note(HttpContext, $"refused: {error}");
            return Reply(new Dictionary<string, object> { ["ok"] = false, ["error"] = error }, status);
        }

        private static string CanaryJsonText(JsonElement e, string name) => e.TryGetProperty(name, out var v) ? CanaryJson.Str(v) ?? "?" : "?";

        private string PlainKey()
        {
            string key = Request.Headers["x-api-key"].ToString();
            return string.IsNullOrWhiteSpace(key) ? Request.Query["apiKey"].ToString() : key;
        }

        /// <summary>
        /// What a phone app or a device is told about where its check-in or drive went. <c>vehicle_id</c> is a vehicle of the
        /// garage; a car that isn't in it yet has <c>new_car</c> instead.
        /// </summary>
        private static void Tell(Dictionary<string, object> reply, CanaryRoute route)
        {
            reply["how"] = route.How;
            if (route.VehicleId > 0)
            {
                reply["vehicle_id"] = route.VehicleId;
                reply["vehicle"] = route.Car;
            }
            else if (route.NewCar is { } car)
            {
                reply["new_car"] = new Dictionary<string, object> { ["id"] = -car.Id, ["vin"] = car.Vin, ["name"] = car.Name };
            }
            if (route.Left is { } left)
            {
                reply["moved_from"] = new Dictionary<string, object> { ["vehicle_id"] = Math.Max(0, left.VehicleId), ["vehicle"] = left.Car };
            }
        }

        private ContentResult NotYours(CanaryRoute route) => Reply(new Dictionary<string, object>
        {
            ["ok"] = false,
            ["code"] = "not_yours",
            ["vehicle"] = route.Car,
            ["error"] = "This car is in Glovebox, but this sign-in may not add to it. Ask whoever keeps it to share it with you."
        }, 403);

        /* ───────────── the server-wide switch ───────────── */

        /// <summary>
        /// With CANary switched off for the server, every CANary address answers "not found". A device
        /// then takes the server for a plain LubeLogger and keeps only the odometer up to date through
        /// the standard API, and nothing is written under data/canary.
        /// </summary>
        public override void OnActionExecuting(ActionExecutingContext context)
        {
            string action = context.ActionDescriptor.RouteValues.TryGetValue("action", out var name) ? name ?? string.Empty : string.Empty;
            if (!_store.Enabled && action != nameof(SetEnabled))
            {
                context.Result = context.HttpContext.Request.Path.StartsWithSegments("/api/canary")
                    ? Refuse("CANary is switched off on this server", 404)
                    : NotFound();
                return;
            }
            base.OnActionExecuting(context);
        }

        /// <summary>Settings > Server > CANary. Turning it off hides the section and keeps every file.</summary>
        [Authorize(Roles = nameof(UserData.IsRootUser))]
        [HttpPost]
        public IActionResult SetEnabled(bool enabled)
        {
            try
            {
                _store.SetEnabled(enabled);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                _logger.LogError($"CANary: the server switch could not be saved: {ex.Message}");
                return Json(OperationResponse.Failed("The setting could not be saved. Is the data folder writable?"));
            }
            return Json(OperationResponse.Succeed(enabled ? "CANary is on" : "CANary is off"));
        }

        /* ───────────── device API ───────────── */

        /// <summary>Tells a device that this server understands CANary, as opposed to plain LubeLogger.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/canary/hello")]
        public IActionResult Hello()
        {
            return Reply(new Dictionary<string, object> { ["canary_api"] = 1, ["server"] = "Glovebox", ["version"] = StaticHelper.GloveboxVersion, ["routes_by_vin"] = 1 });
        }

        /// <summary>
        /// A device checks in every time it joins Wi-Fi: who it is, the odometer, and how the last drive
        /// went. The odometer is recorded here; the reply says whether the vehicle profile is needed.
        /// A phone that took the check-in over Bluetooth delivers it with its own token and
        /// <c>via=phone&amp;at=&lt;unix seconds&gt;</c>, the moment it took it; that says nothing about the device's own key.
        ///
        /// Which car it is for is decided by the VIN in it (<see cref="CanaryRouter"/>), so a CANary that was moved to another
        /// car needs no new setup. <paramref name="vehicleId"/> is only what the sender believes, 0 when it doesn't know; the
        /// reply says where it went.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/canary/checkin")]
        public async Task<IActionResult> Checkin(int vehicleId = 0, string? via = null, long at = 0, string? phone = null)
        {
            JsonDocument doc;
            try
            {
                doc = await JsonDocument.ParseAsync(Request.Body);
            }
            catch (JsonException)
            {
                return Refuse("check-in is not valid JSON");
            }
            using (doc)
            {
                if (doc.RootElement.ValueKind != JsonValueKind.Object)
                {
                    return Refuse("check-in is not valid JSON");
                }
                string key = PlainKey();
                bool carried = via == "phone";
                string through = carried ? _keys.PhoneName(key) ?? AppTokens.Clean(phone, "a phone", 40) : string.Empty;
                var caller = CanaryCaller.From(User);
                var root = doc.RootElement;
                string Of(string name) => root.TryGetProperty(name, out var v) ? CanaryJson.Str(v) ?? string.Empty : string.Empty;
                bool unsure = root.TryGetProperty("unsure", out var u) && u.ValueKind == JsonValueKind.True;
                double? odometer = root.TryGetProperty("odometer_km", out var km) && km.ValueKind == JsonValueKind.Number && km.TryGetDouble(out double value) && value > 0 && double.IsFinite(value) ? value : null;
                string device = Of("device");
                if (carried)
                {
                    PhoneSeen(phone, through);
                }
                else if (CanaryDevice.IsPhone(device))
                {
                    /* CANary in a phone app, reading the car through a dongle: this phone is what its drives come with */
                    PhoneSeen(Of("phone"), _keys.PhoneName(key) ?? string.Empty);
                }
                var route = _router.Find(caller, device, Of("vin"), unsure, Math.Max(0, vehicleId), odometer, drive: false);
                if (route.How == CanaryRoute.Denied)
                {
                    Middleware.RequestTrace.Note(HttpContext, $"device={device} refused: someone else's vehicle");
                    return NotYours(route);
                }
                long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds(), taken = carried && at > now - 31 * 86400 && at < now ? at : now;
                _router.CheckedIn(route, device, Of("vin"), unsure, Of("name"), Of("fw"), caller, taken);
                if (route.VehicleId == 0)
                {
                    /* nothing to file it under: a car someone said isn't theirs, or one that hasn't said its VIN yet */
                    Middleware.RequestTrace.Note(HttpContext, $"device={device} car={route.How}");
                    var idle = new Dictionary<string, object> { ["ok"] = true, ["have_profile"] = true, ["time"] = DateTimeOffset.UtcNow.ToUnixTimeSeconds(), ["packed_uploads"] = 1 };
                    if (route.How == CanaryRoute.NotMine) idle["ignored"] = true;
                    Tell(idle, route);
                    return Reply(idle);
                }
                vehicleId = route.VehicleId;
                var result = _logic.Checkin(vehicleId, root, User, GetUserID(), through, carried ? at : 0);
                Middleware.RequestTrace.Note(HttpContext, $"device={device} fw={Of("fw")} car={vehicleId} by={route.How}{(unsure ? " unplugged" : "")}{(route.Left != null ? $" moved from {route.Left.VehicleId}" : "")} through={(carried ? through : "itself")}"
                    + $" age={(carried && at > 0 ? DateTimeOffset.UtcNow.ToUnixTimeSeconds() - at : 0)}s profile={(result.HaveProfile ? "here" : "wanted")} odometer={(result.OdometerRecorded ? "recorded" : "kept")}{(result.Older ? " older than what is known" : "")}");
                /* an engine on a phone uses the phone's own token, which is no device key to keep track of, or to delete with the device */
                if (!carried && !CanaryDevice.IsPhone(device))
                {
                    try
                    {
                        /* which key the device used: its older keys go once it has moved on to a new one */
                        _keys.Used(vehicleId, key);
                    }
                    catch (Exception ex) when (!Middleware.DataStoreGuard.IsDataStoreFailure(ex))
                    {
                        _logger.LogWarning($"CANary: the key of vehicle {vehicleId}'s device could not be noted: {ex.Message}");
                    }
                }
                var reply = new Dictionary<string, object>
                {
                    ["ok"] = true,
                    ["have_profile"] = result.HaveProfile,
                    ["time"] = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                    ["odometer"] = new Dictionary<string, object> { ["recorded"] = result.OdometerRecorded, ["value"] = result.OdometerValue, ["unit"] = result.OdometerUnit },
                    /* drives may come packed (CANary 0.6): about a sixth of the bytes, see CanaryStore.Unpack */
                    ["packed_uploads"] = 1
                };
                Tell(reply, route);
                /* A server with a real time zone (TZ set) tells the device today's offset, so the device
                   follows daylight saving time. A server on plain UTC says nothing and the device keeps its own. */
                var zone = TimeZoneInfo.Local;
                if (zone.BaseUtcOffset != TimeSpan.Zero || zone.SupportsDaylightSavingTime)
                {
                    reply["tz_offset_min"] = (int)zone.GetUtcOffset(DateTimeOffset.UtcNow).TotalMinutes;
                }
                return Reply(reply);
            }
        }

        /// <summary>Stores a vehicle profile. Profiles are shared by every vehicle that uses the same one.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/canary/profile")]
        public async Task<IActionResult> PutProfile(string hash)
        {
            if (!CanaryStore.ValidHash(hash))
            {
                return Refuse("bad profile hash");
            }
            using var buffer = new MemoryStream();
            await Request.Body.CopyToAsync(buffer);
            if (buffer.Length == 0 || buffer.Length > 1024 * 1024)
            {
                return Refuse("profile is empty or too large");
            }
            if (!_store.SaveProfile(hash, buffer.ToArray(), out string error))
            {
                return Refuse(error);
            }
            /* drives that arrived before their profile can be analysed now */
            foreach (int vehicleId in _store.Vehicles().Concat(_store.NewCars()).ToList())
            {
                _store.Reanalyze(vehicleId);
            }
            return Reply(new Dictionary<string, object> { ["ok"] = true });
        }

        /// <summary>Remembers whose phone this is, by the name it gives itself towards CANary: a drive says which phone was along.</summary>
        private void PhoneSeen(string? phone, string shown)
        {
            if (!string.IsNullOrWhiteSpace(phone))
            {
                _store.Cars.PhoneSeen(AppTokens.Clean(phone, string.Empty, 40), GetUserID(), User.Identity?.Name ?? string.Empty, shown);
            }
        }

        /// <summary>
        /// Who is sending a drive. Two of them must never send the same one at a time: two phones that both copied it, or a
        /// phone and the device over its own Wi-Fi.
        /// </summary>
        private string Sender(string? phone, string? device)
        {
            if (!string.IsNullOrWhiteSpace(phone)) return AppTokens.Clean(phone, "a phone", 40);
            string key = PlainKey();
            return _keys.PhoneName(key) ?? (string.IsNullOrWhiteSpace(device) ? "another device" : "CANary itself");
        }

        private ContentResult Busy((string By, int RetryS) busy, long received) => Reply(new Dictionary<string, object>
        {
            ["ok"] = false,
            ["code"] = "busy",
            ["by"] = busy.By,
            ["retry_s"] = busy.RetryS,
            ["received"] = received,
            ["error"] = $"{busy.By} is sending this drive right now."
        }, 409);

        /// <summary>
        /// The car a drive belongs to: by the VIN it was recorded with (<c>vin=</c>, from 0.14), else the vehicle the sender
        /// names, as before. "?" says the device had been unplugged and this car gives no VIN; "-" that the car never gave one.
        /// </summary>
        private CanaryRoute RouteOf(int vehicleId, string? device, string? vin)
        {
            var caller = CanaryCaller.From(User);
            if (vin != null)
            {
                return _router.Find(caller, device ?? string.Empty, vin, vin == "?", Math.Max(0, vehicleId), null, drive: true);
            }
            var vehicle = vehicleId > 0 ? _vehicles.GetVehicleById(vehicleId) : null;
            if (vehicle == null || vehicle.Id == default)
            {
                return new CanaryRoute();
            }
            return new CanaryRoute { VehicleId = CanEdit(vehicleId) ? vehicleId : 0, How = CanEdit(vehicleId) ? CanaryRoute.Stayed : CanaryRoute.Denied, Car = CanaryRouter.NameOf(vehicle) };
        }

        /// <summary>The answer for a drive that has no car to go to; null when it has one.</summary>
        private IActionResult? NoCar(CanaryRoute route, string id)
        {
            if (route.How == CanaryRoute.Denied)
            {
                Middleware.RequestTrace.Note(HttpContext, "refused: someone else's vehicle");
                return NotYours(route);
            }
            if (route.How == CanaryRoute.NotMine)
            {
                /* said not to be theirs: the sender may let go of it */
                Middleware.RequestTrace.Note(HttpContext, $"drive {id} is of a car that isn't theirs: not kept");
                return Reply(new Dictionary<string, object> { ["ok"] = true, ["received"] = 0, ["complete"] = true, ["kept"] = false, ["ignored"] = true, ["how"] = route.How });
            }
            return route.VehicleId == 0 ? Refuse("no such vehicle", 404) : null;
        }

        /// <summary>How much of a drive's raw log the server already has, so an interrupted upload resumes.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpGet]
        [Route("/api/canary/trips/{id}/status")]
        public IActionResult TripStatus(string id, int vehicleId = 0, string? enc = null, string? device = null, string? vin = null, string? phone = null)
        {
            if (!CanaryStore.ValidTripId(id))
            {
                return Refuse("bad trip id");
            }
            var route = RouteOf(vehicleId, device, vin);
            if (NoCar(route, id) is { } none)
            {
                return none;
            }
            /* here already, whichever car it was put on */
            if (_store.CarOfTrip(id, route.VehicleId, vehicleId) is not 0 and int there)
            {
                Middleware.RequestTrace.Note(HttpContext, $"complete=True car={there}");
                var done = new Dictionary<string, object> { ["ok"] = true, ["received"] = _store.UploadStatus(there, id).Received, ["complete"] = true };
                Tell(done, there == route.VehicleId ? route : new CanaryRoute { VehicleId = Math.Max(0, there), How = route.How, NewCar = _store.Cars.NewCar(there), Car = there > 0 ? CanaryRouter.NameOf(_vehicles.GetVehicleById(there)) : string.Empty });
                return Reply(done);
            }
            var (received, complete) = _store.UploadStatus(route.VehicleId, id, enc == "cnz");
            if (_store.UploadBusy(id, Sender(phone, device), sending: false) is { } busy)
            {
                Middleware.RequestTrace.Note(HttpContext, $"received={received} busy: {busy.By} is sending it");
                return Busy(busy, received);
            }
            Middleware.RequestTrace.Note(HttpContext, $"received={received} complete={complete} car={route.VehicleId} by={route.How}");
            var reply = new Dictionary<string, object> { ["ok"] = true, ["received"] = received, ["complete"] = complete };
            Tell(reply, route);
            return Reply(reply);
        }

        /// <summary>Receives one piece of a drive's raw log. The last piece starts the analysis.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/canary/trips/{id}/chunk")]
        public async Task<IActionResult> TripChunk(string id, long offset, long total, string? crc, int vehicleId = 0, long start = 0,
            string? enc = null, long rawsize = 0, string? rawcrc = null, string? device = null, string? vin = null, string? phone = null)
        {
            if (!CanaryStore.ValidTripId(id))
            {
                return Refuse("bad trip id");
            }
            if (Request.ContentLength > CanaryStore.MaxChunkBytes)
            {
                return Refuse("chunk too large", 413);
            }
            var route = RouteOf(vehicleId, device, vin);
            if (NoCar(route, id) is { } none)
            {
                return none;
            }
            string sender = Sender(phone, device);
            if (_store.UploadBusy(id, sender, sending: true) is { } busy)
            {
                Middleware.RequestTrace.Note(HttpContext, $"busy: {busy.By} is sending it");
                return Busy(busy, _store.UploadStatus(route.VehicleId, id, enc == "cnz").Received);
            }
            using var buffer = new MemoryStream();
            await Request.Body.CopyToAsync(buffer);
            if (buffer.Length > CanaryStore.MaxChunkBytes)
            {
                return Refuse("chunk too large", 413);
            }
            uint.TryParse(crc, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out uint checksum);
            CanaryStore.ChunkResult result;
            try
            {
                bool packed = enc == "cnz";
                uint.TryParse(rawcrc, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out uint rawChecksum);
                if (!string.IsNullOrEmpty(enc) && !packed)
                {
                    return Refuse("unknown encoding", 400);
                }
                if (_store.CarOfTrip(id, route.VehicleId, vehicleId) is not 0 and int there && there != route.VehicleId)
                {
                    result = new CanaryStore.ChunkResult { Received = total, Complete = true }; /* it was put on another car since */
                }
                else
                {
                    result = _store.AppendChunk(route.VehicleId, id, offset, total, checksum, buffer.ToArray(), start, packed, rawsize, rawChecksum);
                }
            }
            catch (IOException ex)
            {
                _logger.LogError($"CANary: could not store a chunk of {id}: {ex.Message}");
                return Refuse("the server could not store the data", 500);
            }
            Middleware.RequestTrace.Note(HttpContext, $"got={buffer.Length} received={result.Received} complete={result.Complete} car={route.VehicleId}{(result.Error != null ? $" error=\"{result.Error}\"" : "")}"
                + (result.Trip is { } done ? $" drive km={done.DistanceKm:0.0} checks={done.Checks.Count} worst={done.Worst}" : ""));
            if (result.Error != null)
            {
                if (result.Unpacked422)
                {
                    _logger.LogWarning($"CANary: drive {id} arrived packed but did not unpack to the recording; the device sends it unpacked next");
                }
                return Reply(new Dictionary<string, object> { ["ok"] = false, ["error"] = result.Error, ["received"] = result.Received }, result.Unpacked422 ? 422 : 400);
            }
            if (result.Complete)
            {
                _store.UploadDone(id);
            }
            if (result.Trip != null)
            {
                var trip = result.Trip;
                if (_store.LastAnalysisError is string failed && failed.StartsWith(id + ":", StringComparison.Ordinal))
                {
                    _logger.LogWarning($"CANary: drive {failed} (kept without analysis)");
                }
                if (!string.IsNullOrWhiteSpace(phone) || _keys.PhoneName(PlainKey()) != null)
                {
                    PhoneSeen(phone, sender);
                }
                /* The recording itself has the last word on which car this was: a sender from before 0.14 names the car it
                   believes in, and one CANary couldn't be sure of is told apart by its odometer. */
                var settled = _router.Find(CanaryCaller.From(User), trip.Device.Length > 0 ? trip.Device : device ?? string.Empty, trip.Vin, trip.Unsure, Math.Max(0, vehicleId), trip.OdoStartKm, drive: true);
                if (settled.How == CanaryRoute.NotMine)
                {
                    _store.DeleteTrip(route.VehicleId, trip.Id);
                    _logger.LogInformation($"CANary: drive {trip.Id} was of a car someone said isn't theirs; not kept");
                    return Reply(new Dictionary<string, object> { ["ok"] = true, ["received"] = result.Received, ["complete"] = true, ["kept"] = false, ["ignored"] = true, ["how"] = settled.How });
                }
                if (settled.VehicleId != 0 && settled.VehicleId != route.VehicleId && _store.MoveTrip(route.VehicleId, settled.VehicleId, trip.Id))
                {
                    _logger.LogInformation($"CANary: drive {trip.Id} came for vehicle {route.VehicleId} but belongs to {settled.VehicleId} ({settled.How})");
                    route = settled;
                }
                _store.DriveArrived(route.VehicleId);
                if (route.VehicleId > 0)
                {
                    int car = route.VehicleId;
                    _ = Task.Run(() => _logic.TripReceivedAsync(car, trip));
                }
            }
            var reply = new Dictionary<string, object> { ["ok"] = true, ["received"] = result.Received, ["complete"] = result.Complete };
            Tell(reply, route);
            return Reply(reply);
        }

        /* ───────────── pages ───────────── */

        private CanaryFormat FormatFor(int vehicleId)
        {
            var unit = _logic.OdometerUnit(vehicleId, User);
            return new CanaryFormat(unit != "km");
        }

        private bool CanEdit(int vehicleId) => User.IsInRole(nameof(UserData.IsRootUser)) || _userLogic.UserCanEditVehicle(GetUserID(), vehicleId, HouseholdPermission.Edit);

        /// <summary>The CANary section of a vehicle page: the weekly report and the raw data behind it.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult Report(int vehicleId, string? week = null)
        {
            DateTime? start = DateTime.TryParseExact(week, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var parsed)
                && parsed.Year is >= 2000 and <= 2200 ? parsed : null; /* the report steps weeks and years from here: keep clear of DateTime's ends */
            var model = Shell(vehicleId);
            model.Week = _reports.Build(vehicleId, start);
            return PartialView("_Report", model);
        }

        private CanaryViewModel Shell(int vehicleId)
        {
            var trips = _store.TripsSnapshot(vehicleId);
            return new CanaryViewModel
            {
                Vehicle = _vehicles.GetVehicleById(vehicleId),
                Device = _store.GetDevice(vehicleId),
                Settings = _store.GetSettings(vehicleId),
                Format = FormatFor(vehicleId),
                CodeBook = _codeBook,
                Guide = _guide,
                Clock = _reports.ClockFor(vehicleId),
                AuthEnabled = _config.GetServerAuthEnabled(),
                ServerUrl = PublicUrl(),
                CurrentKey = CanEdit(vehicleId) ? _keys.Current(vehicleId) : null,
                KeyState = CanEdit(vehicleId) ? _keys.State(vehicleId) : null,
                CanEdit = CanEdit(vehicleId),
                OdometerUnit = _logic.OdometerUnit(vehicleId, User),
                TripCount = trips.Count,
                RawBytes = _store.RawBytesOnDisk(vehicleId),
                UndatedTrips = trips.Count(x => x.Start <= 0),
                Recalls = _recalls.Get(vehicleId),
                Stays = CanEdit(vehicleId) && _store.Cars.DeviceIn(vehicleId) is { } here
                    ? new CanaryStaysViewModel { Device = here.Key, Home = here.Value, Names = _vehicles.GetVehicles().ToDictionary(v => v.Id, CanaryRouter.NameOf) } : null
            };
        }

        /// <summary>Who drove or rode along: what someone said for this drive, else whose phone had CANary for it.</summary>
        private string DriverOf(CanaryTrip trip, Dictionary<string, string> said) => said.GetValueOrDefault(trip.Id) ?? _store.Cars.DriverOf(trip.Phone);
        private Dictionary<string, string> DriversSaid(int vehicleId) => _store.ReadState<Dictionary<string, string>>(vehicleId, CanaryStore.DriversFile) ?? new();

        /// <summary>
        /// A one-page report to hand a mechanic: the car, its trouble codes with what they mean and the
        /// conditions when they were stored, what CANary's checks found over the last four weeks, the car's
        /// own failed self-tests, the moments the driver marked, and the recent service history. Printable.
        /// </summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult Handoff(int vehicleId)
        {
            var model = new CanaryHandoffViewModel { Shell = Shell(vehicleId) };
            var start = DateTime.Today.AddDays(-28);
            var week = _reports.Build(vehicleId);
            model.Weeks.Add(week);
            for (int i = 0; i < 3 && week.Previous is { } prev; i++)
            {
                week = _reports.Build(vehicleId, prev);
                model.Weeks.Add(week);
            }
            var clock = model.Shell.Clock;
            model.Marks = _store.TripsSnapshot(vehicleId).Where(t => t.Start > 0 && t.Marks.Count > 0 && clock.Local(t.Start) >= start)
                .OrderByDescending(t => t.Start).SelectMany(t => t.Marks.Select(m => (When: clock.Local(t.Start).AddSeconds(m.T), m.Note, Trip: t.Id))).Take(20).ToList();
            model.History = _service.GetServiceRecordsByVehicleId(vehicleId).Select(r => (r.Date, r.Mileage, r.Description, Kind: "Service"))
                .Concat(_repairs.GetCollisionRecordsByVehicleId(vehicleId).Select(r => (r.Date, r.Mileage, r.Description, Kind: "Repair")))
                .OrderByDescending(r => r.Date).Take(12).ToList();
            return View("Handoff", model);
        }

        /// <summary>
        /// The mileage log: every recorded drive in a range with its start and end odometer, distance and a
        /// purpose (business, personal, commute, medical, charity), for taxes and reimbursements. Printable,
        /// and as CSV. Purposes are kept in data/canary (purposes.json), not the database.
        /// </summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult MileageLog(int vehicleId, string? from = null, string? to = null, string? format = null)
        {
            var clock = _reports.ClockFor(vehicleId);
            DateTime Parse(string? s, DateTime fallback) => DateTime.TryParseExact(s, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) && d.Year is >= 2000 and <= 2200 ? d : fallback;
            var end = Parse(to, clock.Now.Date);
            var start = Parse(from, new DateTime(end.Year, 1, 1));
            var purposes = _store.ReadState<Dictionary<string, string>>(vehicleId, CanaryStore.PurposesFile) ?? new();
            var drivers = DriversSaid(vehicleId);
            var unit = _logic.OdometerUnit(vehicleId, User);
            double Conv(double km) => unit == "km" ? km : km / 1.609344;
            var rows = _store.TripsSnapshot(vehicleId).Where(t => t.Start > 0)
                .Select(t => (Trip: t, When: clock.Local(t.Start)))
                .Where(x => x.When.Date >= start && x.When.Date <= end)
                .OrderBy(x => x.When)
                .Select(x => new CanaryMileageRow
                {
                    TripId = x.Trip.Id,
                    When = x.When,
                    Minutes = (int)Math.Round(x.Trip.DurationS / 60),
                    OdoStart = x.Trip.OdoStartKm is > 0 ? Math.Round(Conv(x.Trip.OdoStartKm.Value)) : null,
                    OdoEnd = x.Trip.OdoEndKm is > 0 ? Math.Round(Conv(x.Trip.OdoEndKm.Value)) : null,
                    Distance = Math.Round(Conv(x.Trip.DistanceKm), 1),
                    Purpose = purposes.GetValueOrDefault(x.Trip.Id, ""),
                    Driver = DriverOf(x.Trip, drivers)
                }).ToList();
            var model = new CanaryMileageViewModel { Shell = Shell(vehicleId), From = start, To = end, Rows = rows, Unit = unit };
            var phones = _store.Cars.Phones();
            model.Phones = _store.TripsSnapshot(vehicleId).Select(t => t.Phone).Where(p => p.Length > 0 && phones.ContainsKey(p)).Distinct()
                .Select(p => (p, phones[p].Phone.Length > 0 ? phones[p].Phone : p, _store.Cars.DriverOf(p))).ToList();
            model.Drivers = model.Phones.Select(p => p.Driver).Concat(drivers.Values).Where(d => d.Length > 0).Distinct().Order().ToList();
            if (format == "csv")
            {
                var sb = new System.Text.StringBuilder("Date,Start,Minutes,Odometer start,Odometer end,Distance (" + unit + "),Purpose,Driver\n");
                /* a name with a comma or a quote; one that starts like a formula is no formula */
                static string Cell(string s) => s.IndexOfAny(new[] { ',', '"', '\n', '\r' }) < 0 && !(s.Length > 0 && "=+-@".Contains(s[0])) ? s : $"\"{(s.Length > 0 && "=+-@".Contains(s[0]) ? "'" : "")}{s.Replace("\"", "\"\"")}\"";
                foreach (var r in rows)
                {
                    sb.Append(CultureInfo.InvariantCulture, $"{r.When:yyyy-MM-dd},{r.When:HH:mm},{r.Minutes},{r.OdoStart},{r.OdoEnd},{r.Distance},{r.Purpose},{Cell(r.Driver)}\n");
                }
                return File(System.Text.Encoding.UTF8.GetBytes(sb.ToString()), "text/csv", $"mileage-{vehicleId}-{start:yyyyMMdd}-{end:yyyyMMdd}.csv");
            }
            return View("MileageLog", model);
        }

        /// <summary>Sets a drive's purpose in the mileage log.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        public IActionResult SetPurpose(int vehicleId, string tripId, string? purpose)
        {
            purpose = purpose?.Trim().ToLowerInvariant() ?? "";
            if (!CanaryMileageViewModel.Purposes.Contains(purpose) && purpose.Length > 0)
            {
                return Reply(new Dictionary<string, object> { ["ok"] = false, ["error"] = "Unknown purpose" }, 400);
            }
            if (_store.GetTrip(vehicleId, tripId) == null)
            {
                return Reply(new Dictionary<string, object> { ["ok"] = false, ["error"] = "No such drive" }, 404);
            }
            var purposes = _store.ReadState<Dictionary<string, string>>(vehicleId, CanaryStore.PurposesFile) ?? new();
            if (purpose.Length == 0) purposes.Remove(tripId); else purposes[tripId] = purpose;
            _store.WriteState(vehicleId, CanaryStore.PurposesFile, purposes);
            return Reply(new Dictionary<string, object> { ["ok"] = true });
        }

        /// <summary>Looks the car's safety recalls up now (NHTSA). The report reloads to show them.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpPost]
        public async Task<IActionResult> CheckRecalls(int vehicleId)
        {
            var v = _vehicles.GetVehicleById(vehicleId);
            var check = await _recalls.CheckAsync(vehicleId, v.Year, v.Make, v.Model, Vin.Of(v) is { Length: > 0 } vin ? vin : _store.GetDevice(vehicleId)?.Vin);
            _recalls.TakeNew(vehicleId); /* seen here: no ntfy alert for these later */
            return Reply(new Dictionary<string, object> { ["ok"] = check.Error == null, ["error"] = check.Error ?? "", ["count"] = check.Recalls.Count });
        }

        /// <summary>The settings dialog for a vehicle.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, false, HouseholdPermission.Edit })]
        [HttpGet]
        public IActionResult Settings(int vehicleId)
        {
            return PartialView("_Settings", Shell(vehicleId));
        }

        /// <summary>How many findings the latest week has: the small count beside the section's name.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true })]
        [HttpGet]
        public IActionResult Badge(int vehicleId)
        {
            if (!_store.HasDevice(vehicleId) && _store.TripsSnapshot(vehicleId).Count == 0)
            {
                return Reply(new Dictionary<string, object> { ["connected"] = false, ["count"] = 0, ["worst"] = "nodata" });
            }
            var week = _reports.Build(vehicleId);
            int count = week.Findings.Count() + (week.Codes.Count > 0 ? 1 : 0);
            return Reply(new Dictionary<string, object> { ["connected"] = true, ["count"] = count, ["worst"] = week.Worst.Name() });
        }

        /// <summary>One drive: its numbers, what the checks found, and the charts' frame.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult Trip(int vehicleId, string tripId)
        {
            var trip = _store.GetTrip(vehicleId, tripId);
            if (trip == null)
            {
                return NotFound();
            }
            var model = new CanaryTripViewModel
            {
                VehicleId = vehicleId,
                Trip = trip,
                Profile = _store.ProfileFor(vehicleId, trip.ProfileUsed.Length > 0 ? trip.ProfileUsed : trip.ProfileHash),
                Format = FormatFor(vehicleId),
                CodeBook = _codeBook,
                Guide = _guide,
                When = _reports.ClockFor(vehicleId).TripTime(trip),
                ServiceResets = CanaryServiceResets.Find(_store.TripsSnapshot(vehicleId)).Where(r => r.TripId == trip.Id).ToList(),
                HasRaw = _store.HasRaw(vehicleId, tripId),
                Driver = DriverOf(trip, DriversSaid(vehicleId)),
                CanEdit = CanEdit(vehicleId)
            };
            return PartialView("_Trip", model);
        }

        /// <summary>"What does this mean?" for one reading of one drive.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult Explain(int vehicleId, string tripId, string signal)
        {
            var trip = _store.GetTrip(vehicleId, tripId);
            if (trip == null || string.IsNullOrEmpty(signal) || signal.Length > 64)
            {
                return NotFound();
            }
            var profile = _store.ProfileFor(vehicleId, trip.ProfileUsed.Length > 0 ? trip.ProfileUsed : trip.ProfileHash);
            var def = profile?.Signals.FirstOrDefault(x => x.Id == signal);
            trip.Signals.TryGetValue(signal, out var stats);
            bool? warm = trip.Signals.TryGetValue("coolant_temp", out var coolant) && coolant.N > 0 ? coolant.Max >= 70 : null;
            var explained = _guide.Explain(signal, def?.Name ?? stats?.Name ?? signal, def?.Unit ?? stats?.Unit, def?.Dec ?? 1, stats, warm, FormatFor(vehicleId));
            return PartialView("_Explain", explained);
        }

        /// <summary>Chart data for a drive, read from its raw log and reduced to a few hundred points per signal.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true })]
        [HttpGet]
        public IActionResult Series(int vehicleId, string tripId, string signals, int points = 500)
        {
            var ids = (signals ?? string.Empty).Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Distinct().Take(12).ToList();
            using var raw = _store.OpenRaw(vehicleId, tripId);
            if (raw == null || ids.Count == 0)
            {
                return Reply(new Dictionary<string, object> { ["ok"] = false, ["error"] = "The raw data of this drive is no longer stored." }, 404);
            }
            var format = FormatFor(vehicleId);
            var (duration, series) = CanaryLog.ReadSeries(raw, ids, points);
            var trip = _store.GetTrip(vehicleId, tripId);
            var profile = _store.ProfileFor(vehicleId, trip == null ? null : trip.ProfileUsed.Length > 0 ? trip.ProfileUsed : trip.ProfileHash);
            return Reply(new Dictionary<string, object>
            {
                ["ok"] = true,
                ["duration"] = duration,
                ["marks"] = (trip?.Marks ?? new()).Select(m => new Dictionary<string, object> { ["t"] = m.T, ["note"] = m.Note }),
                ["series"] = series.Select(s =>
                {
                    int dec = profile?.Signals.FirstOrDefault(x => x.Id == s.Id)?.Dec ?? 1;
                    var unit = format.Convert(0, s.Unit, dec);
                    double Convert(double v) => Math.Round(format.Convert(v, s.Unit, dec).Value, 4);
                    return new Dictionary<string, object>
                    {
                        ["id"] = s.Id,
                        ["name"] = s.Name,
                        ["unit"] = unit.Unit,
                        ["dec"] = unit.Dec,
                        ["t"] = s.T,
                        ["v"] = s.V.Select(Convert),
                        ["lo"] = s.Lo.Select(Convert),
                        ["hi"] = s.Hi.Select(Convert)
                    };
                })
            });
        }

        /// <summary>The raw log of a drive exactly as the device recorded it.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        public IActionResult Raw(int vehicleId, string tripId)
        {
            var raw = _store.OpenRaw(vehicleId, tripId);
            if (raw == null)
            {
                return NotFound();
            }
            return File(raw, "text/plain", $"{tripId}.cnl");
        }

        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        public IActionResult SaveSettings(int vehicleId, bool recordOdometer, string odometerUnit, int odometerOffset, bool weekStartsSunday, int rawRetentionMonths, bool notify, bool weeklyDigest, bool serviceReminders = false)
        {
            var settings = _store.GetSettings(vehicleId);
            string unit = odometerUnit == "km" ? "km" : "mi";
            if ((unit != settings.OdometerUnit || odometerOffset != settings.OdometerOffset) && _store.GetDevice(vehicleId) is { } device)
            {
                /* readings are now in other numbers: the next one starts fresh instead of looking like a jump */
                device.LastOdometerRecorded = 0;
                device.LastOdometerRecordedAt = 0;
                device.LastOdometerReadAt = 0;
                _store.SaveDevice(vehicleId, device);
            }
            settings.RecordOdometer = recordOdometer;
            settings.OdometerUnit = odometerUnit == "km" ? "km" : "mi";
            settings.OdometerOffset = odometerOffset;
            settings.WeekStartsSunday = weekStartsSunday;
            settings.RawRetentionMonths = Math.Clamp(rawRetentionMonths, 0, 120);
            settings.Notify = notify;
            settings.WeeklyDigest = weeklyDigest;
            if (serviceReminders && !settings.ServiceReminders)
            {
                settings.ServiceReminderIds.Clear(); /* switching it on again brings back reminders deleted before */
            }
            settings.ServiceReminders = serviceReminders;
            _store.SaveSettings(vehicleId, settings);
            _store.ApplyRetention(vehicleId);
            return Json(OperationResponse.Succeed("CANary settings saved"));
        }

        /// <summary>Stops or resumes reporting one check for this vehicle: for a known quirk the owner has decided to live with.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        public IActionResult Mute(int vehicleId, string checkId, bool mute)
        {
            var settings = _store.GetSettings(vehicleId);
            settings.Muted.RemoveAll(x => x == checkId);
            if (mute && !string.IsNullOrWhiteSpace(checkId) && checkId.Length <= 64)
            {
                settings.Muted.Add(checkId);
            }
            _store.SaveSettings(vehicleId, settings);
            return Json(OperationResponse.Succeed(mute ? "This check is no longer reported" : "This check is reported again"));
        }

        /// <summary>
        /// Creates a key for the device and shows it once (the web page's way; the phone app does this by itself).
        /// The device's older keys are deleted once it checks in with this one.
        /// </summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        public IActionResult CreateKey(int vehicleId)
        {
            if (!_config.GetServerAuthEnabled())
            {
                return Json(OperationResponse.Failed("This Glovebox has no login, so the device needs no key."));
            }
            var issued = _keys.Issue(vehicleId, _vehicles.GetVehicleById(vehicleId), GetUserID(), "web page");
            return Json(issued == null
                ? OperationResponse.Failed("A key could not be made.")
                : OperationResponse.Succeed("Key created", new { apiKey = issued.Value.Key, name = issued.Value.Record.Name }));
        }

        /// <summary>The address phones and devices reach this server at: the configured server URL, else this request's.</summary>
        private string PublicUrl()
        {
            string domain = _config.GetServerDomain();
            return !string.IsNullOrWhiteSpace(domain) ? domain.TrimEnd('/') : $"{Request.Scheme}://{Request.Host}{Request.PathBase}";
        }

        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Delete })]
        [HttpPost]
        public IActionResult DeleteTrip(int vehicleId, string tripId)
        {
            return Json(_store.DeleteTrip(vehicleId, tripId) ? OperationResponse.Succeed("Drive deleted") : OperationResponse.Failed("That drive was not found"));
        }

        /// <summary>Runs the analysis again over every stored raw log, for instance after a profile was corrected.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        public IActionResult Reanalyze(int vehicleId)
        {
            int redone = _store.Reanalyze(vehicleId, true);
            return Json(OperationResponse.Succeed($"Analysed {redone} {(redone == 1 ? "drive" : "drives")} again"));
        }

        /// <summary>Removes the device and everything it uploaded for this vehicle. Odometer records stay.</summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Delete })]
        [HttpPost]
        public IActionResult Forget(int vehicleId)
        {
            _store.DeleteVehicle(vehicleId);
            return Json(OperationResponse.Succeed("CANary data removed"));
        }
    }
}
