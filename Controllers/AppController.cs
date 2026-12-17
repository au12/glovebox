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
        public const string KeyPrefix = "Glovebox app · ";
        private static readonly List<HouseholdPermission> AppPermissions = new() { HouseholdPermission.View, HouseholdPermission.Edit };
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

        public AppController(IVehicleDataAccess vehicles, IReminderRecordDataAccess reminders, IReminderHelper reminderHelper, INoteDataAccess notes,
            IServiceRecordDataAccess service, ICollisionRecordDataAccess repairs, IUpgradeRecordDataAccess upgrades, ITaxRecordDataAccess taxes,
            IGasRecordDataAccess gas, IApiKeyRecordDataAccess keys, IVehicleLogic vehicleLogic, IUserLogic userLogic, ILoginLogic loginLogic, IConfigHelper config,
            CanaryStore canary, CanaryReportBuilder reports, CanaryCodeBook codeBook, CanaryGuide guide, ICanaryLogic canaryLogic,
            IWebHostEnvironment env, IDataProtectionProvider protection, ILogger<AppController> logger, CanaryRecalls recalls)
        {
            _recalls = recalls;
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
            string name = (device ?? "phone").Trim();
            name = new string(name.Where(c => !char.IsControl(c)).ToArray());
            if (name.Length == 0) name = "phone";
            if (name.Length > 40) name = name[..40];
            var existing = _keys.GetAPIKeyRecordsByUserId(userId).Select(x => x.Name.ToLowerInvariant()).ToHashSet();
            string keyName = KeyPrefix + name;
            for (int n = 2; existing.Contains(keyName.ToLowerInvariant()) && n < 100; n++)
            {
                keyName = $"{KeyPrefix}{name} ({n})";
            }
            var result = _userLogic.CreateAPIKey(userId, keyName, AppPermissions);
            if (!result.Success)
            {
                return null;
            }
            /* OperationResponse carries the key in an anonymous object */
            var json = JsonSerializer.Serialize(result.AdditionalData);
            using var doc = JsonDocument.Parse(json);
            return doc.RootElement.TryGetProperty("apiKey", out var k) ? k.GetString() : null;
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
        /// the app offers to add each one, with the odometer filled in.
        /// </summary>
        private List<object> FillUps(int vehicleId, string unit)
        {
            var result = new List<object>();
            if (!_canary.Enabled || _canary.GetDevice(vehicleId) == null)
            {
                return result;
            }
            var clock = _reports.ClockFor(vehicleId);
            List<GasRecord>? gas = null;
            foreach (var t in _canary.TripsSnapshot(vehicleId).Where(t => t.FillUp != null && t.Start > 0).OrderByDescending(t => t.Start).Take(10))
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
                result.Add(new { tripId = t.Id, date = D(when), odometer, from = Math.Round(t.FillUp.From), to = Math.Round(t.FillUp.To) });
            }
            return result;
        }

        private static string D(DateTime d) => d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

        /// <summary>
        /// Everything the app keeps for offline use, in one call: the garage, what's due, notes, and the list of
        /// documents attached to records (downloaded separately from /documents with the same token).
        /// `version` changes whenever any of it changes, so the app can skip the rest when it hasn't.
        /// </summary>
        [HttpGet]
        [Route("/api/app/sync")]
        public IActionResult Sync(string? version = null)
        {
            var vehicles = MyVehicles();
            var garage = new List<object>();
            foreach (var v in vehicles)
            {
                int odometer = _vehicleLogic.GetMaxMileage(v.Id);
                var due = _reminderHelper.GetReminderRecordViewModels(_reminders.GetReminderRecordsByVehicleId(v.Id), odometer, DateTime.Now)
                    .OrderByDescending(x => x.Urgency).ThenBy(x => x.DueDays)
                    .Select(x => new
                    {
                        id = x.Id,
                        description = x.Description,
                        urgency = x.Urgency.ToString(),
                        metric = x.Metric.ToString(),
                        dueDate = x.Metric == ReminderMetric.Odometer ? null : D(x.Date),
                        dueOdometer = x.Metric == ReminderMetric.Date ? (int?)null : x.Mileage,
                        dueDays = x.DueDays,
                        dueDistance = x.DueMileage,
                        notes = x.Notes,
                        tags = x.Tags
                    }).ToList();
                var notes = _notes.GetNotesByVehicleId(v.Id).OrderByDescending(x => x.Pinned).ThenBy(x => x.Description)
                    .Select(x => new { id = x.Id, title = x.Description, text = x.NoteText, pinned = x.Pinned, tags = x.Tags, files = Files(x.Files) }).ToList();
                var documents = new List<object>();
                void Add(string kind, IEnumerable<GenericRecord> records)
                {
                    foreach (var r in records.Where(r => r.Files.Count > 0))
                    {
                        documents.Add(new { kind, recordId = r.Id, date = D(r.Date), odometer = r.Mileage, description = r.Description, files = Files(r.Files) });
                    }
                }
                Add("service", _service.GetServiceRecordsByVehicleId(v.Id));
                Add("repair", _repairs.GetCollisionRecordsByVehicleId(v.Id));
                Add("upgrade", _upgrades.GetUpgradeRecordsByVehicleId(v.Id));
                foreach (var t in _taxes.GetTaxRecordsByVehicleId(v.Id).Where(t => t.Files.Count > 0))
                {
                    documents.Add(new { kind = "tax", recordId = t.Id, date = D(t.Date), odometer = 0, description = t.Description, files = Files(t.Files) });
                }
                bool canEdit = IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Edit);
                string unit = _canaryLogic.OdometerUnit(v.Id, User);
                garage.Add(new
                {
                    id = v.Id,
                    year = v.Year,
                    make = v.Make,
                    model = v.Model,
                    plate = v.LicensePlate,
                    image = string.IsNullOrWhiteSpace(v.ImageLocation) || v.ImageLocation.StartsWith("/defaults/") ? null : v.ImageLocation,
                    odometer,
                    odometerUnit = unit,
                    usesHours = v.UseHours,
                    electric = v.IsElectric,
                    canEdit,
                    canary = _canary.Enabled && _canary.GetDevice(v.Id) != null,
                    /* the car's CANary device, so the phone can pair with it over Bluetooth without typing its code;
                       only for people who can edit the vehicle */
                    canaryDevice = _canary.Enabled && canEdit && _canary.GetDevice(v.Id) is { } dev
                        ? new { id = dev.Device, name = dev.Name, linkCode = dev.LinkCode, firmware = dev.Fw }
                        : null,
                    due,
                    notes,
                    documents,
                    fillUps = canEdit ? FillUps(v.Id, unit) : new List<object>(),
                    /* safety recalls from the last monthly check (CANary cars only) */
                    recalls = (_canary.Enabled ? _recalls.Get(v.Id)?.Recalls : null)?.Select(r => new { campaign = r.Campaign, component = r.Component, summary = r.Summary, remedy = r.Remedy, date = r.Date, parkIt = r.ParkIt }).ToList()
                });
            }
            var body = new { server = ServerInfo(), vehicles = garage };
            var json = JsonSerializer.Serialize(body);
            string hash = StaticHelper.GetHash(json)[..16];
            if (version == hash)
            {
                return Json(new { version = hash, unchanged = true });
            }
            return Content(json.Insert(1, $"\"version\":\"{hash}\","), "application/json");
        }

        private static List<object> Files(List<UploadedFiles> files) => files.Where(f => !f.IsPending && !string.IsNullOrWhiteSpace(f.Location))
            .Select(f => (object)new { name = f.Name, url = f.Location.StartsWith('/') ? f.Location : "/" + f.Location }).ToList();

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
                selfTests = w.SelfTests.Select(t => new { name = t.Name, value = t.Value, min = t.Min, max = t.Max, unit = t.Unit, passed = t.Passed, close = t.Close }).ToList(),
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
