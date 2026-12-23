using System.Collections.Concurrent;
using System.Globalization;
using System.Security.Claims;
using System.Text.Json;
using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// What the Glovebox phone apps talk to. Everything here is Glovebox's own: upstream LubeLogger has no /api/app.
    ///
    /// A phone signs in once and gets a token of its own: an ordinary API key named "Glovebox app · (phone)",
    /// listed with the user's other API keys, so a lost phone is signed out by deleting it there. The key
    /// lives in the database table upstream already has, so switching images either way keeps it.
    /// </summary>
    [Authorize]
    public class AppController : Controller
    {
        public const string KeyPrefix = AppTokens.PhonePrefix;
        private static readonly ConcurrentDictionary<string, (int Count, DateTime Since)> Failures = new();

        private readonly IVehicleDataAccess _vehicles;
        private readonly IReminderRecordDataAccess _reminders;
        private readonly IReminderHelper _reminderHelper;
        private readonly INoteDataAccess _notes;
        private readonly IServiceRecordDataAccess _service;
        private readonly ICollisionRecordDataAccess _repairs;
        private readonly IUpgradeRecordDataAccess _upgrades;
        private readonly ITaxRecordDataAccess _taxes;
        private readonly IGasRecordDataAccess _gas;
        private readonly CanaryRecalls _recalls;
        private readonly IPlanRecordDataAccess _plans;
        private readonly ISupplyRecordDataAccess _supplies;
        private readonly IEquipmentRecordDataAccess _equipment;
        private readonly IInspectionRecordDataAccess _inspections;
        private readonly IGloveboxHelper _glovebox;
        private readonly IGasHelper _gasHelper;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly IVehicleLogic _vehicleLogic;
        private readonly IUserLogic _userLogic;
        private readonly ILoginLogic _loginLogic;
        private readonly IConfigHelper _config;
        private readonly CanaryStore _canary;
        private readonly CanaryReportBuilder _reports;
        private readonly CanaryCodeBook _codeBook;
        private readonly CanaryGuide _guide;
        private readonly ICanaryLogic _canaryLogic;
        private readonly IWebHostEnvironment _env;
        private readonly IDataProtector _cookieProtector;
        private readonly ILogger<AppController> _logger;
        private readonly CanaryKeys _canaryKeys;
        private readonly CarCareTracker.Middleware.KeyActivity _activity;
        private readonly CanaryRouter _router;

        public AppController(IVehicleDataAccess vehicles, IReminderRecordDataAccess reminders, IReminderHelper reminderHelper, INoteDataAccess notes,
            IServiceRecordDataAccess service, ICollisionRecordDataAccess repairs, IUpgradeRecordDataAccess upgrades, ITaxRecordDataAccess taxes,
            IGasRecordDataAccess gas, IApiKeyRecordDataAccess keys, IVehicleLogic vehicleLogic, IUserLogic userLogic, ILoginLogic loginLogic, IConfigHelper config,
            CanaryStore canary, CanaryReportBuilder reports, CanaryCodeBook codeBook, CanaryGuide guide, ICanaryLogic canaryLogic,
            IWebHostEnvironment env, IDataProtectionProvider protection, ILogger<AppController> logger, CanaryRecalls recalls,
            IPlanRecordDataAccess plans, ISupplyRecordDataAccess supplies, IEquipmentRecordDataAccess equipment,
            IInspectionRecordDataAccess inspections, IGloveboxHelper glovebox, IGasHelper gasHelper, CanaryKeys canaryKeys,
            CarCareTracker.Middleware.KeyActivity activity, CanaryRouter router)
        {
            _router = router;
            _canaryKeys = canaryKeys;
            _activity = activity;
            _recalls = recalls;
            _plans = plans;
            _supplies = supplies;
            _equipment = equipment;
            _inspections = inspections;
            _glovebox = glovebox;
            _gasHelper = gasHelper;
            _vehicles = vehicles;
            _reminders = reminders;
            _reminderHelper = reminderHelper;
            _notes = notes;
            _service = service;
            _repairs = repairs;
            _upgrades = upgrades;
            _taxes = taxes;
            _gas = gas;
            _keys = keys;
            _vehicleLogic = vehicleLogic;
            _userLogic = userLogic;
            _loginLogic = loginLogic;
            _config = config;
            _canary = canary;
            _reports = reports;
            _codeBook = codeBook;
            _guide = guide;
            _canaryLogic = canaryLogic;
            _env = env;
            _cookieProtector = protection.CreateProtector("login"); /* the same purpose as LoginController, so the cookie it writes is the normal one */
            _logger = logger;
        }

        private int UserId => int.Parse(User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1");
        private bool IsRoot => User.IsInRole(nameof(UserData.IsRootUser));

        public sealed class SignInRequest
        {
            public string? Username { get; set; }
            public string? Password { get; set; }
            public string? Device { get; set; }
        }

        /// <summary>
        /// Sign in from the app with a user name and password. On a server without sign-in, the credentials are
        /// ignored. OpenID users link a phone from Settings instead (a QR code), since their password is elsewhere.
        /// </summary>
        [AllowAnonymous]
        [HttpPost]
        [Route("/api/app/signin")]
        public IActionResult SignIn([FromBody] SignInRequest request)
        {
            string ip = HttpContext.Connection.RemoteIpAddress?.ToString() ?? "?";
            if (Failures.TryGetValue(ip, out var f) && f.Count >= 5 && DateTime.UtcNow - f.Since < TimeSpan.FromMinutes(5))
            {
                Response.StatusCode = 429;
                return Json(new { ok = false, error = "Too many attempts. Wait five minutes and try again." });
            }
            UserData user;
            if (!_config.GetServerAuthEnabled())
            {
                user = new UserData { Id = -1, UserName = "admin", IsAdmin = true, IsRootUser = true };
            }
            else
            {
                if (string.IsNullOrWhiteSpace(request.Username) || string.IsNullOrWhiteSpace(request.Password))
                {
                    Response.StatusCode = 400;
                    return Json(new { ok = false, error = "Enter your user name and password." });
                }
                user = _loginLogic.ValidateUserCredentials(new LoginModel { UserName = request.Username.Trim(), Password = request.Password });
                if (user.Id == default)
                {
                    Failures.AddOrUpdate(ip, (1, DateTime.UtcNow), (_, old) => DateTime.UtcNow - old.Since > TimeSpan.FromMinutes(5) ? (1, DateTime.UtcNow) : (old.Count + 1, old.Since));
                    _logger.LogWarning($"Failed app sign-in for {request.Username} from {ip}");
                    Response.StatusCode = 401;
                    return Json(new { ok = false, error = "That user name and password didn't work." });
                }
            }
            Failures.TryRemove(ip, out _);
            var token = MakeToken(user.Id, request.Device);
            if (token == null)
            {
                Response.StatusCode = 500;
                return Json(new { ok = false, error = "The server could not create a token for this phone." });
            }
            return Json(new { ok = true, token, user = new { name = user.UserName, admin = user.IsAdmin || user.IsRootUser }, server = ServerInfo() });
        }

        /// <summary>For the web page's "Link a phone": a token for the signed-in user, shown as a QR code the app scans.</summary>
        [HttpPost]
        [Route("/App/Link")]
        public IActionResult Link(string? device)
        {
            if (Request.Headers.ContainsKey("x-api-key"))
            {
                Response.StatusCode = 403;
                return Json(new { ok = false, error = "Link a phone from a signed-in browser." });
            }
            var token = MakeToken(UserId, string.IsNullOrWhiteSpace(device) ? "phone" : device);
            if (token == null)
            {
                return Json(new { ok = false, error = "The server could not create a token." });
            }
            string server = PublicUrl();
            return Json(new { ok = true, token, server, link = $"glovebox://link?server={Uri.EscapeDataString(server)}&token={token}" });
        }

        private string? MakeToken(int userId, string? device)
        {
            var made = AppTokens.CreatePhoneToken(_userLogic, _keys, userId, device);
            if (made != null) _activity.Made(made.Value.Record.Id);
            return made?.Key;
        }

        private APIKey? CurrentKey()
        {
            string key = Request.Headers["x-api-key"].ToString();
            if (string.IsNullOrWhiteSpace(key)) key = Request.Query["apiKey"].ToString();
            if (string.IsNullOrWhiteSpace(key)) return null;
            var record = _keys.GetAPIKeyByKey(StaticHelper.GetHash(key));
            return record.Id != default ? record : null;
        }

        /// <summary>The app signs out: its own token is deleted.</summary>
        [HttpPost]
        [Route("/api/app/signout")]
        public IActionResult SignOut()
        {
            var key = CurrentKey();
            if (key == null || !key.Name.StartsWith(KeyPrefix, StringComparison.Ordinal))
            {
                Response.StatusCode = 400;
                return Json(new { ok = false, error = "Not signed in with an app token." });
            }
            return Json(new { ok = _keys.DeleteAPIKeyById(key.Id) });
        }

        /// <summary>
        /// Opens a page of the web app inside the app, signed in: the app loads this with its token in the
        /// x-api-key header, and gets the normal sign-in cookie and a redirect to the page. Only app tokens
        /// can do this, and only to a page of this server.
        /// </summary>
        [HttpGet]
        [Route("/api/app/web")]
        public IActionResult Web(string? to)
        {
            string target = string.IsNullOrWhiteSpace(to) ? "/" : to;
            if (!target.StartsWith('/') || target.StartsWith("//") || target.StartsWith("/\\") || target.Contains("://"))
            {
                Response.StatusCode = 400;
                return Json(new { ok = false, error = "Only pages of this server can be opened." });
            }
            if (_config.GetServerAuthEnabled())
            {
                var key = CurrentKey();
                if (key == null || !key.Name.StartsWith(KeyPrefix, StringComparison.Ordinal))
                {
                    Response.StatusCode = 403;
                    return Json(new { ok = false, error = "Only an app token can open the web pages." });
                }
                var user = _loginLogic.ValidateAPIKey(Request.Headers["x-api-key"].ToString() is { Length: > 0 } h ? h : Request.Query["apiKey"].ToString());
                if (user.Id == default)
                {
                    Response.StatusCode = 403;
                    return Json(new { ok = false });
                }
                var cookie = new AuthCookie { UserData = user, ExpiresOn = DateTime.Now.AddDays(Math.Max(1, _config.GetAuthCookieLifeSpan())) };
                Response.Cookies.Append(StaticHelper.LoginCookieName, _cookieProtector.Protect(JsonSerializer.Serialize(cookie)),
                    new CookieOptions { Expires = new DateTimeOffset(cookie.ExpiresOn), HttpOnly = true, SameSite = SameSiteMode.Lax, Secure = Request.IsHttps });
            }
            return LocalRedirect(Url.IsLocalUrl(target) ? target : "/");
        }

        private object ServerInfo() => new
        {
            glovebox = StaticHelper.GloveboxVersion,
            lubelogger = StaticHelper.VersionNumber,
            canary = _canary.Enabled,
            /* what CANary reads decides which car something is for (0.14): the apps leave that to the server */
            canaryByVin = true,
            auth = _config.GetServerAuthEnabled(),
            locale = CultureInfo.CurrentCulture.Name,
            currency = CultureInfo.CurrentCulture.NumberFormat.CurrencySymbol
        };

        private string PublicUrl()
        {
            string domain = _config.GetServerDomain();
            if (!string.IsNullOrWhiteSpace(domain))
            {
                return domain.TrimEnd('/');
            }
            return $"{Request.Scheme}://{Request.Host}{Request.PathBase}";
        }

        private List<Vehicle> MyVehicles()
        {
            var vehicles = _vehicles.GetVehicles();
            if (!IsRoot)
            {
                vehicles = _userLogic.FilterUserVehicles(vehicles, UserId);
            }
            return vehicles.Where(x => string.IsNullOrWhiteSpace(x.SoldDate)).OrderBy(x => x.Year).ThenBy(x => x.Make).ToList();
        }

        /// <summary>
        /// Fill-ups CANary noticed in the last three weeks that have no fuel record within a day of them:
        /// the app offers to add each one, with the odometer filled in, and the amount when the engine
        /// computer counted the fuel used on every drive since the fill-up before (in the person's volume unit).
        /// </summary>
        private List<object> FillUps(int vehicleId, string unit, UserConfig userConfig)
        {
            var result = new List<object>();
            if (!_canary.Enabled || _canary.GetDevice(vehicleId) == null)
            {
                return result;
            }
            var clock = _reports.ClockFor(vehicleId);
            List<GasRecord>? gas = null;
            var dated = _canary.TripsSnapshot(vehicleId).Where(t => t.Start > 0).OrderBy(t => t.Start).ToList();
            double? Burnt(CanaryTrip fill)
            {
                /* the fuel used since the previous fill-up CANary saw, if every drive in between counted it */
                int at = dated.IndexOf(fill), before = dated.FindLastIndex(at - 1 < 0 ? 0 : at - 1, t => t.FillUp != null && t != fill);
                if (at <= 0 || before < 0 || before >= at)
                {
                    return null;
                }
                var between = dated.Skip(before).Take(at - before).ToList();
                if (between.Any(t => t.FuelL <= 0 && t.DistanceKm > 0.5))
                {
                    return null;
                }
                double litres = between.Sum(t => t.FuelL);
                return litres >= 3 ? litres : null;
            }
            string volumeUnit = userConfig.UseUKMPG ? "gal (UK)" : userConfig.UseMPG ? "gal" : "L";
            double perLitre = userConfig.UseUKMPG ? 1 / 4.54609 : userConfig.UseMPG ? 1 / 3.785411784 : 1;
            foreach (var t in dated.Where(t => t.FillUp != null).OrderByDescending(t => t.Start).Take(10))
            {
                var when = clock.Local(t.Start);
                if (when < DateTime.Now.AddDays(-21))
                {
                    break;
                }
                gas ??= _gas.GetGasRecordsByVehicleId(vehicleId);
                if (gas.Any(g => Math.Abs((g.Date.Date - when.Date).TotalDays) <= 1))
                {
                    continue;
                }
                int? odometer = t.FillUp!.OdoKm is > 0 ? (int)Math.Round(unit == "km" ? t.FillUp.OdoKm.Value : t.FillUp.OdoKm.Value / 1.609344) : null;
                double? estimate = Burnt(t) is double l ? Math.Round(l * perLitre, 1) : null;
                result.Add(new { tripId = t.Id, date = D(when), odometer, from = Math.Round(t.FillUp.From), to = Math.Round(t.FillUp.To),
                    estFuel = estimate, estFuelUnit = estimate != null ? volumeUnit : null });
            }
            return result;
        }

        /// <summary>
        /// Oil services (and the like) reset on the dash in the last 60 days that have no service record yet: the
        /// apps offer to log them, as they do fill-ups. A record within ten days that names the item (an "oil"
        /// change) counts as logged.
        /// </summary>
        private List<object> ServiceResets(int vehicleId, string unit)
        {
            var result = new List<object>();
            if (!_canary.Enabled || _canary.GetDevice(vehicleId) == null)
            {
                return result;
            }
            var clock = _reports.ClockFor(vehicleId);
            List<ServiceRecord>? records = null;
            foreach (var r in CanaryServiceResets.Find(_canary.TripsSnapshot(vehicleId)).OrderByDescending(x => x.Start).Take(5))
            {
                var when = clock.Local(r.Start);
                if (when < DateTime.Now.AddDays(-60))
                {
                    break;
                }
                records ??= _service.GetServiceRecordsByVehicleId(vehicleId);
                if (records.Any(x => Math.Abs((x.Date.Date - when.Date).TotalDays) <= 10 && (x.Description ?? string.Empty).Contains(r.Item, StringComparison.OrdinalIgnoreCase)))
                {
                    continue;
                }
                int? odometer = r.OdoKm is > 0 ? (int)Math.Round(unit == "km" ? r.OdoKm.Value : r.OdoKm.Value / 1.609344) : null;
                result.Add(new { tripId = r.TripId, date = D(when), odometer, item = r.Item, name = r.Name,
                    description = r.Item == "oil" ? "Oil change" : r.Name });
            }
            return result;
        }

        private static string D(DateTime d) => d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

        /// <summary>The record kinds as the apps name them, by the section of the web page they belong to.</summary>
        private static readonly (ImportMode Section, string Kind)[] Sections =
        {
            (ImportMode.ServiceRecord, "service"), (ImportMode.RepairRecord, "repair"), (ImportMode.UpgradeRecord, "upgrade"),
            (ImportMode.GasRecord, "fuel"), (ImportMode.OdometerRecord, "odometer"), (ImportMode.TaxRecord, "tax"),
            (ImportMode.NoteRecord, "note"), (ImportMode.ReminderRecord, "reminder"), (ImportMode.PlanRecord, "plan"),
            (ImportMode.SupplyRecord, "supply"), (ImportMode.EquipmentRecord, "equipment"), (ImportMode.InspectionRecord, "inspection")
        };

        /// <summary>What this token may do: a phone's own token is View + Edit; a signed-in browser may do everything.</summary>
        private List<string> Permissions()
        {
            if (User.IsInRole("APIKeyAuth"))
            {
                string key = Request.Headers["x-api-key"].ToString() is { Length: > 0 } h ? h : Request.Query["apiKey"].ToString();
                return _userLogic.GetAPIKeyPermissions(key).Select(p => p.ToString()).ToList();
            }
            return new List<string> { "View", "Edit", "Delete" };
        }

        /// <summary>
        /// Everything the app keeps for offline use, in one call: the garage, what's due, notes, each car's
        /// figures and recent history, and the list of documents attached to records (downloaded separately
        /// from /documents with the same token). `version` changes whenever any of it changes, so the app can
        /// skip the rest when it hasn't.
        ///
        /// What's due is worked out by the same code as the web pages (GloveboxHelper.GetDueItems), so both
        /// show the same items in the same order: overdue first, then by how soon each one comes up, with
        /// distance turned into days at the car's own pace.
        /// </summary>
        [HttpGet]
        [Route("/api/app/sync")]
        public IActionResult Sync(string? version = null)
        {
            var vehicles = MyVehicles();
            var userConfig = _config.GetUserConfig(User);
            bool hideCosts = userConfig.HideCostTracking;
            var now = DateTime.Now;
            var garage = new List<object>();
            foreach (var v in vehicles)
            {
                var records = _vehicleLogic.GetVehicleRecords(v.Id);
                var latest = _glovebox.GetLatestOdometer(records);
                int odometer = latest.Mileage;
                double daily = _glovebox.GetAverageDailyDistance(records);
                // Every reminder keeps its own row here: the apps nest a goal's lines themselves (Due.nest), counted for
                // today, so the list stays right offline and older apps still see every reminder.
                var reminderList = _reminders.GetReminderRecordsByVehicleId(v.Id);
                var due = _glovebox.GetDueItems(reminderList, odometer, daily, userConfig.Ntfy, now, nestGoals: false)
                    .Select(x => new
                    {
                        id = x.Id,
                        description = x.Description,
                        urgency = x.Urgency.ToString(),
                        /* overdue, urgent, soon, info (inside its heads-up window) or ok: the colour the web page gives it */
                        status = GloveboxFormat.StatusClass(x),
                        metric = x.UserMetric.ToString(),
                        dueDate = x.HasDate ? D(x.Date) : null,
                        dueOdometer = x.HasOdometer ? (int?)x.Mileage : null,
                        dueDays = x.HasDate ? x.DueDays : 0,
                        dueDistance = x.HasOdometer ? x.DueMileage : 0,
                        estimatedDays = x.EstimatedDays,
                        progress = x.Progress.HasValue ? Math.Round(x.Progress.Value, 3) : (double?)null,
                        headsUpMark = x.HeadsUpMark.HasValue ? Math.Round(x.HeadsUpMark.Value, 3) : (double?)null,
                        headsUp = x.InHeadsUpWindow,
                        headsUpDistance = x.EffectiveHeadsUpDistance,
                        headsUpDays = x.EffectiveHeadsUpDays,
                        recurring = x.IsRecurring,
                        muted = x.MuteNotifications,
                        notes = x.Notes,
                        tags = x.Tags,
                        /* service goals (0.9): the goal's id on its main reminder and on each line; a line also names its main reminder */
                        goalId = x.GoalId,
                        goalKind = x.GoalId == null ? null : x.GoalKind,
                        goalParentId = x.GoalId == null || x.GoalParentId == 0 ? (int?)null : x.GoalParentId
                    }).ToList();
                var allNotes = _notes.GetNotesByVehicleId(v.Id);
                var notes = allNotes.OrderByDescending(x => x.Pinned).ThenBy(x => x.Description)
                    .Select(x => new { id = x.Id, title = x.Description, text = x.NoteText, pinned = x.Pinned, tags = x.Tags, files = Files(x.Files) }).ToList();
                var plans = _plans.GetPlanRecordsByVehicleId(v.Id);
                var supplies = _supplies.GetSupplyRecordsByVehicleId(v.Id);
                var equipment = _equipment.GetEquipmentRecordsByVehicleId(v.Id);
                var inspections = _inspections.GetInspectionRecordsByVehicleId(v.Id);

                /* every record that has something attached, newest first; notes carry their own files above */
                var documents = new List<(DateTime Date, object Item)>();
                void Add(string kind, int id, DateTime date, int mileage, string description, List<UploadedFiles> files)
                {
                    var listed = Files(files);
                    if (listed.Count > 0)
                    {
                        documents.Add((date, new { kind, recordId = id, date = date == default ? "" : D(date), odometer = mileage, description, files = listed }));
                    }
                }
                foreach (var r in records.ServiceRecords) Add("service", r.Id, r.Date, r.Mileage, r.Description, r.Files);
                foreach (var r in records.CollisionRecords) Add("repair", r.Id, r.Date, r.Mileage, r.Description, r.Files);
                foreach (var r in records.UpgradeRecords) Add("upgrade", r.Id, r.Date, r.Mileage, r.Description, r.Files);
                foreach (var r in records.TaxRecords) Add("tax", r.Id, r.Date, 0, r.Description, r.Files);
                foreach (var r in records.GasRecords) Add("fuel", r.Id, r.Date, r.Mileage, "Fuel", r.Files);
                foreach (var r in records.OdometerRecords) Add("odometer", r.Id, r.Date, r.Mileage, "Odometer", r.Files);
                foreach (var r in plans) Add("plan", r.Id, r.DateModified, 0, r.Description, r.Files);
                foreach (var r in supplies) Add("supply", r.Id, r.Date, 0, r.Description, r.Files);
                foreach (var r in equipment) Add("equipment", r.Id, default, 0, r.Description, r.Files);
                foreach (var r in inspections) Add("inspection", r.Id, r.Date, r.Mileage, r.Description, r.Files);

                var history = _glovebox.GetRecentHistory(records, 8).Select(h => new
                {
                    kind = h.RecordType == ImportMode.RepairRecord ? "repair" : h.RecordType == ImportMode.UpgradeRecord ? "upgrade" : "service",
                    id = h.Id,
                    date = D(h.Date),
                    odometer = h.Mileage,
                    description = h.Description,
                    cost = hideCosts ? (decimal?)null : h.Cost,
                    files = h.AttachmentCount
                }).ToList();

                /* the web overview's "At a glance" */
                string economy = string.Empty, economyUnit = string.Empty;
                if (records.GasRecords.Count > 0)
                {
                    var rows = _gasHelper.GetGasRecordViewModels(records.GasRecords, userConfig.UseMPG, userConfig.UseUKMPG, v.IsElectric);
                    economy = _gasHelper.GetAverageGasMileage(rows, userConfig.UseMPG);
                    economyUnit = StaticHelper.GetFuelEconomyUnit(v.IsElectric, v.UseHours, userConfig.UseMPG, userConfig.UseUKMPG);
                    bool parsed = decimal.TryParse(economy, NumberStyles.Any, CultureInfo.CurrentCulture, out decimal average);
                    if (parsed && average != 0 && economyUnit == "l/100km" && userConfig.PreferredGasMileageUnit == "km/l")
                    {
                        average = 100 / average;
                        economyUnit = "km/l";
                    }
                    economy = parsed && average != 0 ? average.ToString("N1") : string.Empty;
                }
                decimal total = _vehicleLogic.GetVehicleTotalCost(records);
                int year = now.Year;
                decimal thisYear = records.ServiceRecords.Where(x => x.Date.Year == year).Sum(x => x.Cost)
                    + records.CollisionRecords.Where(x => x.Date.Year == year).Sum(x => x.Cost)
                    + records.UpgradeRecords.Where(x => x.Date.Year == year).Sum(x => x.Cost)
                    + records.GasRecords.Where(x => x.Date.Year == year).Sum(x => x.Cost)
                    + records.TaxRecords.Where(x => x.Date.Year == year).Sum(x => x.Cost);
                int distance = _vehicleLogic.GetMaxMileage(records) - _vehicleLogic.GetMinMileage(records);

                bool canEdit = IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Edit);
                bool canDelete = IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Delete);
                string unit = _canaryLogic.OdometerUnit(v.Id, User);
                garage.Add(new
                {
                    id = v.Id,
                    year = v.Year,
                    make = v.Make,
                    model = v.Model,
                    plate = v.LicensePlate ?? string.Empty, /* LiteDB keeps an empty one as none at all */
                    vin = Vin.Of(v),
                    /* what the web card shows on the plate: the licence plate, or the field chosen as the vehicle's identifier */
                    identifier = StaticHelper.GetVehicleIdentifier(v) is { } shown && shown != "N/A" ? shown : string.Empty,
                    tags = v.Tags,
                    fuelType = v.IsElectric ? "Electric" : v.IsDiesel ? "Diesel" : "Gasoline",
                    image = GloveboxFormat.HasPhoto(v.ImageLocation) && !v.ImageLocation.StartsWith("/defaults/") ? v.ImageLocation : null,
                    odometer,
                    odometerDate = latest.Date.HasValue ? D(latest.Date.Value) : null,
                    odometerUnit = unit,
                    /* how far the car goes in a day lately; 0 when there isn't enough history to say */
                    dailyDistance = Math.Round(daily, 2),
                    usesHours = v.UseHours,
                    electric = v.IsElectric,
                    canEdit,
                    canDelete,
                    canary = _canary.Enabled && _canary.GetDevice(v.Id) != null,
                    /* the car's CANary device, so the phone can pair with it over Bluetooth without typing its code;
                       only for people who can edit the vehicle */
                    canaryDevice = _canary.Enabled && canEdit && _canary.GetDevice(v.Id) is { Here: true } dev
                        ? new
                        {
                            id = dev.Device, name = dev.Name, linkCode = dev.LinkCode, firmware = dev.Fw, seenAt = dev.SeenAt, vin = Vin.Of(v) is { Length: 17 } own ? own : dev.Vin,
                            /* the odometer CANary last wrote to this car, so the apps can say a dongle isn't needed (0.8.1) */
                            odometer = dev.LastOdometerRecorded, odometerAt = dev.LastOdometerRecordedAt,
                            recordsOdometer = _canary.GetSettings(v.Id).RecordOdometer
                        }
                        : null,
                    due,
                    notes,
                    documents = documents.OrderByDescending(x => x.Date).Select(x => x.Item).ToList(),
                    history,
                    /* what this car's description fields suggest first: what was logged on it lately (0.9) */
                    recentDescriptions = ServiceSuggestions.Recent(records, reminderList),
                    counts = new Dictionary<string, int>
                    {
                        ["service"] = records.ServiceRecords.Count, ["repair"] = records.CollisionRecords.Count, ["upgrade"] = records.UpgradeRecords.Count,
                        ["fuel"] = records.GasRecords.Count, ["odometer"] = records.OdometerRecords.Count, ["tax"] = records.TaxRecords.Count,
                        ["note"] = allNotes.Count, ["reminder"] = due.Count, ["plan"] = plans.Count, ["supply"] = supplies.Count,
                        ["equipment"] = equipment.Count, ["inspection"] = inspections.Count
                    },
                    stats = new
                    {
                        fuelEconomy = economy,
                        fuelEconomyUnit = economyUnit,
                        lastFuelDate = records.GasRecords.Count > 0 ? D(records.GasRecords.Max(x => x.Date)) : null,
                        openPlans = plans.Count(x => x.Progress != PlanProgress.Done),
                        costThisYear = hideCosts ? (decimal?)null : thisYear,
                        costTotal = hideCosts ? (decimal?)null : total,
                        costPerDistance = hideCosts || distance <= 0 ? (decimal?)null : Math.Round(total / distance, 4)
                    },
                    fillUps = canEdit ? FillUps(v.Id, unit, userConfig) : new List<object>(),
                    serviceResets = canEdit ? ServiceResets(v.Id, unit) : new List<object>(),
                    /* safety recalls from the last monthly check (CANary cars only) */
                    recalls = (_canary.Enabled ? _recalls.Get(v.Id)?.Recalls : null)?.Select(r => new { campaign = r.Campaign, component = r.Component, summary = r.Summary, remedy = r.Remedy, date = r.Date, parkIt = r.ParkIt }).ToList()
                });
            }
            var account = new
            {
                name = User.Identity?.Name ?? string.Empty,
                /* the owner account may switch server-wide things on (CANary) from the phone; admins manage people */
                owner = IsRoot,
                admin = IsRoot || User.IsInRole(nameof(UserData.IsAdmin)),
                permissions = Permissions(),
                /* the sections this person has switched on in Settings > Vehicles */
                sections = Sections.Where(x => userConfig.VisibleTabs.Contains(x.Section)).Select(x => x.Kind).ToList(),
                hideCosts
            };
            // The shared list of service names (Settings > Records > Service types), as this person reads them (0.9).
            var translator = HttpContext.RequestServices.GetRequiredService<ITranslationHelper>();
            var serviceNames = HttpContext.RequestServices.GetRequiredService<IServiceCatalog>().List()
                .Select(x => x.BuiltIn ? translator.Translate(userConfig.UserLanguage, x.Name) : x.Name).ToList();
            // The cars CANary found that aren't in the garage yet, and where each CANary is (0.14).
            Dictionary<int, string>? names = null;
            string NameOf(int id) => (names ??= _vehicles.GetVehicles().ToDictionary(v => v.Id, CanaryRouter.NameOf)).GetValueOrDefault(id, string.Empty);
            var caller = CanaryCaller.From(User);
            var newCars = _canary.Enabled ? _router.NewCars(caller).Select(c => AppApiController.ShapeNewCar(c, _canary, NameOf)).ToList() : new List<object>();
            var editable = vehicles.Where(v => IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Edit)).Select(v => v.Id).ToHashSet();
            var canaries = _canary.Enabled ? _canary.Cars.Homes().Where(x => editable.Contains(x.Value.VehicleId) || x.Value.VehicleId < 0 && _router.NewCarFor(caller, x.Value.VehicleId) != null)
                .OrderBy(x => x.Key, StringComparer.Ordinal).Select(x => AppApiController.ShapeHome(x.Key, x.Value, _canary, NameOf)).ToList() : new List<object>();
            // Whose phones have been along in these cars, so an app can say who has CANary right now: this person's own, and
            // those on the drives of cars they may add to. Nobody else's on a server that several households share.
            var phones = _canary.Enabled ? _canary.Cars.Phones() : new Dictionary<string, CanaryPhone>();
            var along = phones.Count == 0 ? new HashSet<string>() : editable.SelectMany(id => _canary.TripsSnapshot(id)).Select(t => t.Phone).ToHashSet();
            var canaryPhones = phones.Where(p => p.Value.UserId == UserId || along.Contains(p.Key)).OrderBy(p => p.Key, StringComparer.Ordinal)
                .Select(p => new { phone = p.Key, driver = _canary.Cars.DriverOf(p.Key) }).ToList();
            var body = new { server = ServerInfo(), account, vehicles = garage, serviceNames, newCars, canaries, canaryPhones };
            var json = JsonSerializer.Serialize(body);
            string hash = StaticHelper.GetHash(json)[..16];
            if (version == hash)
            {
                return Json(new { version = hash, unchanged = true });
            }
            return Content(json.Insert(1, $"\"version\":\"{hash}\","), "application/json");
        }

        /// <summary>
        /// A record's attachments as the apps get them. A stored file keeps its /documents/... address (downloaded
        /// with the phone's token); a web link keeps its own address; a link to another record is left out.
        /// `kind` is what the web page's viewer would open it with.
        /// </summary>
        private static List<object> Files(List<UploadedFiles>? files) => AppFiles.List(files, includePending: false);

        /// <summary>The CANary report for one vehicle, as data for the app's native screen.</summary>
        [TypeFilter(typeof(CollaboratorFilter))]
        [HttpGet]
        [Route("/api/app/canary")]
        public IActionResult Canary(int vehicleId, string? week = null)
        {
            if (!_canary.Enabled)
            {
                Response.StatusCode = 404;
                return Json(new { ok = false, error = "CANary is switched off on this server." });
            }
            DateTime? start = DateTime.TryParseExact(week, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var parsed)
                && parsed.Year is >= 2000 and <= 2200 ? parsed : null;
            var w = _reports.Build(vehicleId, start);
            var device = _canary.GetDevice(vehicleId);
            var clock = _reports.ClockFor(vehicleId);
            var unit = _canaryLogic.OdometerUnit(vehicleId, User);
            var f = new CanaryFormat(unit != "km");
            object Finding(CanaryWeekCheck c)
            {
                var steps = _guide.Check(c.Check.Id, f);
                return new
                {
                    id = c.Check.Id,
                    title = c.Check.Title,
                    headline = c.Headline,
                    severity = CanaryFormat.SeverityClass(c.Status),
                    value = c.Value == null ? null : f.Value(c.Value, c.Check.Unit, c.Check.Dec),
                    sentence = f.Sentence(c),
                    change = c.Change,
                    drives = c.Drives,
                    drivesFlagged = c.DrivesFlagged,
                    detail = c.Check.Detail(c.Low),
                    causes = c.Check.Causes(c.Low),
                    first = steps.First,
                    urgency = steps.Urgency,
                    urgencyText = steps.UrgencyText
                };
            }
            var result = new
            {
                ok = true,
                week = D(w.Start),
                worst = CanaryFormat.SeverityClass(w.Worst),
                stats = new
                {
                    drives = w.Stats.Drives,
                    distance = f.Distance(w.Stats.DistanceKm),
                    duration = CanaryFormat.Duration(w.Stats.DurationS),
                    economy = f.Economy(w.Stats.DistanceKm, w.Stats.FuelL)
                },
                tuned = w.Tuned,
                findings = w.Findings.Select(Finding).ToList(),
                passed = w.Passed.Select(c => new { id = c.Check.Id, title = c.Check.Title, sentence = f.Sentence(c) }).ToList(),
                waiting = w.Waiting.Select(c => new { id = c.Check.Id, title = c.Check.Title, needs = c.Check.Needs }).ToList(),
                watched = w.Watched.Select(c => new { id = c.Check.Id, title = c.Check.Title, sentence = f.Sentence(c) }).ToList(),
                codes = w.Codes.Select(c =>
                {
                    var meaning = _codeBook.Describe(c.Code.Code);
                    var steps = _guide.Code(c.Code.Code, f);
                    return new
                    {
                        code = c.Code.Code,
                        kind = c.Code.Kind,
                        module = c.Code.Module,
                        meaning = meaning.Text,
                        note = _codeBook.Note(c.Code),
                        isNew = c.New,
                        drives = c.Drives,
                        causes = steps.Causes,
                        first = steps.First,
                        frame = c.Code.Frame
                    };
                }).ToList(),
                selfTests = w.SelfTests.Select(t => new { name = t.Name, value = t.Value, min = t.Min, max = t.Max, unit = t.Unit, passed = t.Passed, close = t.Close, limits = t.RealLimits }).ToList(),
                device = device == null ? null : new
                {
                    name = device.Name,
                    seen = clock.Local(device.SeenAt).ToString("s", CultureInfo.InvariantCulture),
                    firmware = device.Fw,
                    pendingTrips = device.PendingTrips,
                    odometer = device.LastOdometerRecorded,
                    batteryRestV = device.BatteryRestV,
                    batteryCrankV = device.BatteryCrankV,
                    service = device.Service.Select(s => new { item = s.Item, name = s.Name, distance = s.Km == null ? null : f.Distance(s.Km.Value), km = s.Km, days = s.Days }).ToList()
                }
            };
            return Json(result);
        }

        /// <summary>
        /// Setting up a CANary device from the phone: what the device needs to send its check-ins and drives
        /// to this server for one vehicle. The app passes it on to the device over Bluetooth, so nobody types
        /// an address or a key into CANary's own page. On a server with sign-in, a new key comes with it (View +
        /// Edit, "CANary · the car", owned by whoever sets it up, the owner account included); the device's older
        /// keys are deleted once it checks in with this one (<see cref="CanaryKeys"/>). A server without sign-in
        /// needs no key. With CANary switched off, the answer says so and whether this account may switch it on
        /// (<c>POST /api/app/canary/enable</c>), so the app can offer that instead of a dead end.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/setup")]
        public IActionResult CanarySetup(int vehicleId)
        {
            if (!_canary.Enabled)
            {
                Response.StatusCode = 409;
                return Json(new
                {
                    ok = false,
                    code = "canary_off",
                    canEnable = IsRoot,
                    error = IsRoot ? "CANary is switched off on this server. Switch it on to go on."
                        : "CANary is switched off on this server. Ask whoever runs it to switch it on in Admin > CANary."
                });
            }
            var vehicle = _vehicles.GetVehicleById(vehicleId);
            if (vehicle == null || vehicle.Id == default)
            {
                Response.StatusCode = 404;
                return Json(new { ok = false, code = "no_vehicle", error = "That vehicle isn't in Glovebox." });
            }
            string? key = null;
            if (_config.GetServerAuthEnabled())
            {
                var via = CurrentKey() is { } phone && phone.Name.StartsWith(KeyPrefix, StringComparison.Ordinal) ? AppTokens.DisplayName(phone.Name) : "phone app";
                var issued = _canaryKeys.Issue(vehicleId, vehicle, UserId, via);
                if (issued == null)
                {
                    Response.StatusCode = 500;
                    return Json(new { ok = false, code = "no_key", error = "Glovebox couldn't make a key for CANary. Try again; if it keeps failing, check the server's log." });
                }
                key = issued.Value.Key;
            }
            return Json(new
            {
                ok = true,
                vehicleId = vehicle.Id,
                vehicleName = CanaryKeys.VehicleName(vehicle),
                apiKey = key,
                odometerUnit = _canaryLogic.OdometerUnit(vehicleId, User),
                /* the server's clock, so the app can tell a check-in after this moment without trusting its own */
                serverTime = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                serverUrl = PublicUrl()
            });
        }

        /// <summary>
        /// Everything the phone shows about a car's CANary on the server's side: whether CANary is on (and whether
        /// this account may switch it on), when Glovebox last heard from the device, how many drives it has, and
        /// the key it uses. The phone puts this beside what the device itself says over Bluetooth.
        /// </summary>
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true })]
        [HttpGet]
        [Route("/api/app/canary/status")]
        public IActionResult CanaryStatus(int vehicleId)
        {
            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            bool auth = _config.GetServerAuthEnabled();
            if (!_canary.Enabled)
            {
                return Json(new { ok = true, enabled = false, canEnable = IsRoot, auth, serverTime = now });
            }
            var vehicle = _vehicles.GetVehicleById(vehicleId);
            if (vehicle == null || vehicle.Id == default)
            {
                Response.StatusCode = 404;
                return Json(new { ok = false, code = "no_vehicle", error = "That vehicle isn't in Glovebox." });
            }
            bool canEdit = IsRoot || _userLogic.UserCanEditVehicle(UserId, vehicleId, HouseholdPermission.Edit);
            var device = _canary.GetDevice(vehicleId);
            var trips = device == null ? new List<CanaryTrip>() : _canary.TripsSnapshot(vehicleId);
            var keys = canEdit ? _canaryKeys.State(vehicleId) : null;
            var current = canEdit ? _canaryKeys.Current(vehicleId) : null;
            string Owner(int id) => id == -1 ? "the owner account" : _loginLogic.GetAllUsers().FirstOrDefault(u => u.Id == id)?.UserName ?? "a deleted user";
            return Json(new
            {
                ok = true,
                enabled = true,
                canEnable = IsRoot,
                auth,
                serverTime = now,
                serverUrl = PublicUrl(),
                vehicle = new { id = vehicle.Id, name = CanaryKeys.VehicleName(vehicle), vin = Vin.Of(vehicle) },
                device = device == null ? null : new
                {
                    id = device.Device,
                    name = device.Name,
                    firmware = device.Fw,
                    vin = device.Vin,
                    seenAt = device.SeenAt,
                    /* it went to another car (0.14), and this is what it said last here */
                    leftAt = device.LeftAt > 0 ? device.LeftAt : (long?)null,
                    leftTo = device.LeftAt > 0 ? device.LeftTo : null,
                    unsure = device.Unsure,
                    firstSeenAt = device.FirstSeenAt,
                    checkins = device.Checkins,
                    pendingTrips = device.PendingTrips,
                    drives = trips.Count,
                    /* the newest drives this server holds: a phone doesn't collect those again, and tells the device they are here */
                    driveIds = canEdit ? trips.OrderByDescending(t => t.ReceivedAt).Take(400).Select(t => t.Id).ToList() : null,
                    lastDriveArrived = trips.Select(t => t.ReceivedAt).DefaultIfEmpty(0).Max(),
                    seenThrough = device.SeenThrough,
                    lastDrive = trips.Where(t => t.Start > 0).Select(t => (long?)t.Start).DefaultIfEmpty(null).Max(),
                    linkCode = canEdit ? device.LinkCode : null,
                    odometer = device.LastOdometerRecorded,
                    odometerAt = device.LastOdometerRecordedAt,
                    recordsOdometer = _canary.GetSettings(vehicle.Id).RecordOdometer
                },
                key = current == null ? null : new
                {
                    name = AppTokens.DisplayName(current.Name),
                    owner = Owner(current.UserId),
                    via = current.Via,
                    issuedAt = current.IssuedAt / 1000,
                    inUse = keys != null && keys.InUse == current.KeyId,
                    usedAt = keys?.UsedAt ?? 0
                },
                /* a device that checks in without a key stops reaching Glovebox once sign-in is turned on */
                keyless = keys?.Keyless == true && device != null
            });
        }

        /// <summary>Switches CANary on for the whole server, from the phone's setup. Only the owner account may.</summary>
        [Authorize(Roles = nameof(UserData.IsRootUser))]
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/canary/enable")]
        public IActionResult CanaryEnable()
        {
            try
            {
                _canary.SetEnabled(true);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                _logger.LogError($"CANary: the server switch could not be saved: {ex.Message}");
                Response.StatusCode = 500;
                return Json(new { ok = false, error = "Glovebox couldn't save the setting. Is its data folder writable?" });
            }
            _logger.LogInformation("CANary switched on from the phone app");
            return Json(new { ok = true });
        }

        /// <summary>
        /// Which of this person's cars a VIN belongs to: the one that has it, or the one someone said reads it. For apps from
        /// before 0.14, which decide themselves which car a CANary is in; newer ones leave that to the server.
        /// </summary>
        [HttpGet]
        [Route("/api/app/canary/vehicle")]
        public IActionResult CanaryVehicleForVin(string? vin)
        {
            string v = Vin.Clean(vin);
            if (!Vin.IsFull(v))
            {
                return Json(new { ok = true, vehicleId = (int?)null });
            }
            var mine = MyVehicles();
            if (_canary.Enabled)
            {
                _router.Prepare();
                mine = MyVehicles();
            }
            var match = mine.FirstOrDefault(x => _canary.Enabled && x.Id == _canary.Cars.ClaimOf(v)) ?? mine.FirstOrDefault(x => Vin.Of(x) == v)
                ?? mine.FirstOrDefault(x => Vin.Clean(x.LicensePlate) == v || (x.ExtraFields ?? new()).Any(f => Vin.Clean(f.Value) == v));
            return Json(new { ok = true, vehicleId = match?.Id, vehicleName = match == null ? null : CanaryKeys.VehicleName(match) });
        }

        /// <summary>The "What does this mean?" guide, for the app to keep offline. The ETag lets it skip unchanged copies.</summary>
        [HttpGet]
        [Route("/api/app/guide")]
        public IActionResult Guide()
        {
            var path = Path.Combine(_env.WebRootPath, "defaults", "canary_guide.json");
            var info = new FileInfo(path);
            string etag = $"\"{info.Length:x}-{info.LastWriteTimeUtc.Ticks:x}\"";
            if (Request.Headers.IfNoneMatch.ToString() == etag)
            {
                return StatusCode(304);
            }
            Response.Headers.ETag = etag;
            return PhysicalFile(path, "application/json");
        }
    }
}
