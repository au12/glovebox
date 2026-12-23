using System.Net;
using System.Net.Sockets;
using System.Security.Claims;
using System.Text.Json;
using System.Text.Json.Nodes;
using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Middleware;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.Filters;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// Glovebox's admin page (/Admin): the people who use this server, their phones and keys, the CANary devices in
    /// the cars, sign-in, and the server itself, in one place. Everything here is Glovebox's own: upstream's
    /// AdminController keeps answering its /Admin/&lt;action&gt; addresses (household, admin flag, delete user, invite
    /// codes), and this page calls some of them. Its own addresses are attribute routes, which win over upstream's
    /// conventional /Admin and /Admin/Index, so no upstream file changes.
    ///
    /// Admins see people, phones and keys and the CANary devices; the owner account also sees sign-in, the server's
    /// settings and the owner account's own keys. These addresses take a signed-in browser (or basic auth, like
    /// upstream's), never an API key: /Admin is not an API path.
    /// </summary>
    [Authorize]
    public class ServerAdminController : Controller
    {
        private readonly ILoginLogic _loginLogic;
        private readonly IUserLogic _userLogic;
        private readonly IUserRecordDataAccess _users;
        private readonly ITokenRecordDataAccess _tokens;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly IUserAccessDataAccess _access;
        private readonly IVehicleDataAccess _vehicles;
        private readonly IConfigHelper _config;
        private readonly IMailHelper _mail;
        private readonly CanaryStore _canary;
        private readonly CanaryKeys _canaryKeys;
        private readonly CanaryRouter _canaryRouter;
        private readonly KeyActivity _activity;
        private readonly ILogger<ServerAdminController> _logger;
        private readonly IConfiguration _configuration;

        public ServerAdminController(ILoginLogic loginLogic, IUserLogic userLogic, IUserRecordDataAccess users, ITokenRecordDataAccess tokens,
            IApiKeyRecordDataAccess keys, IUserAccessDataAccess access, IVehicleDataAccess vehicles, IConfigHelper config, IMailHelper mail,
            CanaryStore canary, CanaryKeys canaryKeys, CanaryRouter canaryRouter, KeyActivity activity, ILogger<ServerAdminController> logger, IConfiguration configuration)
        {
            _configuration = configuration;
            _loginLogic = loginLogic;
            _userLogic = userLogic;
            _users = users;
            _tokens = tokens;
            _keys = keys;
            _access = access;
            _vehicles = vehicles;
            _config = config;
            _mail = mail;
            _canary = canary;
            _canaryKeys = canaryKeys;
            _canaryRouter = canaryRouter;
            _activity = activity;
            _logger = logger;
        }

        private int UserId => int.Parse(User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1");
        private bool IsRoot => User.IsInRole(nameof(UserData.IsRootUser));
        private bool IsAdmin => IsRoot || User.IsInRole(nameof(UserData.IsAdmin));

        public override void OnActionExecuting(ActionExecutingContext context)
        {
            if (!IsAdmin)
            {
                context.Result = context.HttpContext.Request.Method == "GET" ? Forbid() : Json(new { ok = false, error = "Only an admin can do that." });
                if (context.HttpContext.Request.Method != "GET") context.HttpContext.Response.StatusCode = 403;
                return;
            }
            base.OnActionExecuting(context);
        }

        private JsonResult Fail(string error, int status = 400)
        {
            Response.StatusCode = status;
            return Json(new { ok = false, error });
        }

        private JsonResult RootOnly() => Fail("Only the owner account can change that.", 403);

        /* ───────────── the page ───────────── */

        [HttpGet]
        [Route("/Admin")]
        [Route("/Admin/Index")]
        public IActionResult Index()
        {
            return View("~/Views/ServerAdmin/Index.cshtml", Build());
        }

        private string PageAddress() => $"{Request.Scheme}://{Request.Host}{Request.PathBase}";

        /// <summary>The address phones and CANary get: Glovebox's setting (or the container's variable), else this page's.</summary>
        private string PublicUrl()
        {
            string domain = _config.GetServerDomain();
            return !string.IsNullOrWhiteSpace(domain) ? domain.TrimEnd('/') : PageAddress();
        }

        private bool EmailReady() => !string.IsNullOrWhiteSpace(_config.GetMailConfig()?.EmailServer);

        private string InviteLink(Token t, bool forExistingUser)
        {
            string page = forExistingUser ? "ResetPassword" : "Registration";
            return $"{PublicUrl()}/Login/{page}?token={Uri.EscapeDataString(t.Body)}&email={Uri.EscapeDataString(t.EmailAddress)}";
        }

        private static string VehicleName(Vehicle v) => CanaryKeys.VehicleName(v);

        private GloveboxAdminViewModel Build()
        {
            var m = new GloveboxAdminViewModel
            {
                IsRoot = IsRoot,
                AuthEnabled = _config.GetServerAuthEnabled(),
                CurrentUserName = User.Identity?.Name ?? string.Empty,
                CurrentUserId = UserId,
                CanaryEnabled = _canary.Enabled,
                EmailReady = EmailReady(),
                Database = string.IsNullOrWhiteSpace(_config.GetServerPostgresConnection()) ? "LiteDB" : "PostgreSQL",
                GloveboxVersion = StaticHelper.GloveboxVersion,
                LubeLoggerVersion = StaticHelper.VersionNumber,
                TimeZone = TimeZoneInfo.Local.Id,
                CookieDays = _config.GetAuthCookieLifeSpan(),
                CustomWidgets = _config.GetCustomWidgetsEnabled(),
                Registration = _config.GetServerDisabledRegistration() ? "closed" : _config.GetServerOpenRegistration() ? "open" : "invite"
            };
            var oidc = _config.GetOpenIDConfig();
            m.OidcConfigured = !string.IsNullOrWhiteSpace(oidc?.Name) && !string.IsNullOrWhiteSpace(oidc?.ClientId);
            m.OidcName = oidc?.Name ?? string.Empty;
            m.OidcOnly = m.OidcConfigured && oidc!.DisableRegularLogin;

            var users = _loginLogic.GetAllUsers().OrderBy(u => u.UserName, StringComparer.OrdinalIgnoreCase).ToList();
            var vehicles = _vehicles.GetVehicles().OrderBy(v => !string.IsNullOrWhiteSpace(v.SoldDate)).ThenBy(v => v.Year).ThenBy(v => v.Make).ThenBy(v => v.Model).ToList();
            m.Vehicles = vehicles.Select(v => new AdminVehicle
            {
                Id = v.Id,
                Name = VehicleName(v),
                HasDevice = _canary.Enabled && _canary.HasDevice(v.Id),
                Sold = !string.IsNullOrWhiteSpace(v.SoldDate)
            }).ToList();

            var allKeys = AppTokens.All(_keys, users.Select(u => u.Id));
            m.KeysSince = _activity.Since;
            var vehicleByKey = _canaryKeys.VehicleByKey();
            string Owner(int id) => id == -1 ? "Owner account" : users.FirstOrDefault(u => u.Id == id)?.UserName ?? "a deleted user";
            m.Keys = allKeys.Where(k => IsRoot || k.UserId != -1).Select(k =>
            {
                var kind = AppTokens.KindOf(k.Name);
                int? vid = vehicleByKey.TryGetValue(k.Id, out int v) ? v : null;
                return new AdminKey
                {
                    Id = k.Id,
                    UserId = k.UserId,
                    Owner = Owner(k.UserId),
                    Name = k.Name,
                    Display = AppTokens.DisplayName(k.Name),
                    Kind = kind == AppTokens.Kind.Phone ? "phone" : kind == AppTokens.Kind.Canary ? "canary" : "other",
                    Access = AppTokens.Access(k.Permissions),
                    LastUsed = _activity.LastSeen(k.Id),
                    MadeAt = _activity.MadeAt(k.Id),
                    VehicleId = vid,
                    VehicleName = vid.HasValue ? m.Vehicles.FirstOrDefault(x => x.Id == vid.Value)?.Name : null,
                    CanRevoke = IsRoot || k.UserId != -1
                };
            }).OrderByDescending(k => k.LastUsed ?? 0).ThenBy(k => k.Display, StringComparer.OrdinalIgnoreCase).ToList();

            m.Users = users.Select(u =>
            {
                var mine = allKeys.Where(k => k.UserId == u.Id).ToList();
                var seen = mine.Select(k => _activity.LastSeen(k.Id)).Where(x => x.HasValue).Select(x => x!.Value).ToList();
                return new AdminUser
                {
                    Id = u.Id,
                    UserName = u.UserName,
                    Email = u.EmailAddress ?? string.Empty,
                    IsAdmin = u.IsAdmin,
                    HasPassword = !string.IsNullOrWhiteSpace(u.Password),
                    VehicleIds = _access.GetUserAccessByUserId(u.Id).Select(a => a.Id.VehicleId).Distinct().ToList(),
                    VisibleCount = _userLogic.FilterUserVehicles(vehicles, u.Id).Count,
                    Phones = mine.Count(k => AppTokens.KindOf(k.Name) == AppTokens.Kind.Phone),
                    LastActive = seen.Count > 0 ? seen.Max() : null,
                    IsYou = u.Id == UserId
                };
            }).ToList();

            var emails = users.Where(u => !string.IsNullOrWhiteSpace(u.EmailAddress)).Select(u => u.EmailAddress.Trim().ToLowerInvariant()).ToHashSet();
            m.Invites = _loginLogic.GetAllTokens().Select(t =>
            {
                bool existing = emails.Contains((t.EmailAddress ?? string.Empty).Trim().ToLowerInvariant());
                return new AdminInvite { Id = t.Id, Email = t.EmailAddress ?? string.Empty, Code = t.Body, Link = InviteLink(t, existing), ForExistingUser = existing };
            }).ToList();

            long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (_canary.Enabled)
            {
                var names = vehicles.ToDictionary(v => v.Id, CanaryRouter.NameOf);
                foreach (var v in vehicles)
                {
                    var device = _canary.GetDevice(v.Id);
                    if (device == null || device.LeftAt > 0)
                    {
                        continue; /* one that left is shown in the car it is in now */
                    }
                    var home = _canary.Cars.DeviceIn(v.Id);
                    var state = _canaryKeys.State(v.Id);
                    var current = _canaryKeys.Current(v.Id);
                    var row = new AdminDevice
                    {
                        VehicleId = v.Id,
                        VehicleName = VehicleName(v),
                        DeviceName = device.Name,
                        OnPhone = device.OnPhone,
                        DongleId = device.DongleId,
                        DongleMs = device.DongleMs,
                        Firmware = device.Fw,
                        Stays = home is { } h ? new CanaryStaysViewModel { Device = h.Key, Home = h.Value, Names = names } : null,
                        Unsure = device.Unsure,
                        Vin = Vin.Of(v) is { Length: > 0 } own ? own : device.Vin,
                        SeenAt = device.SeenAt,
                        FirstSeenAt = device.FirstSeenAt,
                        Checkins = device.Checkins,
                        PendingTrips = device.PendingTrips,
                        SeenThrough = device.SeenThrough,
                        LastDriveArrived = _canary.TripsSnapshot(v.Id).Select(t => t.ReceivedAt).DefaultIfEmpty(0).Max(),
                        Drives = _canary.TripsSnapshot(v.Id).Count,
                        RawBytes = _canary.RawBytesOnDisk(v.Id),
                        LinkCode = device.LinkCode,
                        KeyId = current?.KeyId,
                        KeyName = current == null ? null : AppTokens.DisplayName(current.Name),
                        KeyOwner = current == null ? null : Owner(current.UserId),
                        KeyVia = current?.Via,
                        KeyUsedAt = current == null ? null : _activity.LastSeen(current.KeyId) ?? (state.InUse == current.KeyId && state.UsedAt > 0 ? state.UsedAt : null),
                        KeyInUse = current != null && state.InUse == current.KeyId,
                        Keyless = state.Keyless
                    };
                    if (m.AuthEnabled && row.Keyless)
                    {
                        row.Problem = "It checks in without a key, which stopped working when sign-in was turned on. Set it up again from the Glovebox app (Settings > Car device).";
                    }
                    else if (device.SeenAt > 0 && now - device.SeenAt > 14 * 86400)
                    {
                        row.Problem = $"Glovebox hasn't heard from it in {(now - device.SeenAt) / 86400} days. {(device.OnPhone ? "It checks in when the car is driven with the phone in it." : "It checks in when the car is driven and it has Wi-Fi or a phone with the Glovebox app.")}";
                    }
                    if (row.Problem == null && Diagnostics.DebugReport.DrivesNotArriving(device, row.LastDriveArrived) is { } stuck)
                    {
                        row.Problem = stuck;
                    }
                    m.Devices.Add(row);
                }
                m.NewCars = _canaryRouter.NewCars(CanaryCaller.From(User)).Select(c => new AdminNewCar
                {
                    Name = c.Name, Vin = c.Vin, Drives = _canary.TripsSnapshot(c.Id).Count, SeenAt = c.SeenAt, DeviceName = _canary.GetDevice(c.Id)?.Name ?? string.Empty
                }).ToList();
                m.NotMine = _canary.Cars.NotMine().OrderByDescending(x => x.Value.At)
                    .Select(x => new AdminNotMine { Key = x.Key, Car = x.Value.Car, By = x.Value.By, At = x.Value.At }).ToList();
                m.Carriers = _canary.Cars.Phones().OrderByDescending(x => x.Value.SeenAt).Select(x => new AdminCarrier
                {
                    Phone = x.Key, Shown = x.Value.Phone.Length > 0 ? x.Value.Phone : x.Key, User = x.Value.User, Driver = _canary.Cars.DriverOf(x.Key), SeenAt = x.Value.SeenAt
                }).ToList();
            }

            /* the address phones and CANary get */
            string setting = ReadServerSetting("LUBELOGGER_DOMAIN");
            string effective = _config.GetServerDomain();
            m.ServerAddressSetting = setting;
            m.ServerAddress = !string.IsNullOrWhiteSpace(effective) ? effective.TrimEnd('/') : PageAddress();
            m.ServerAddressSource = !string.IsNullOrWhiteSpace(setting) ? "setting" : !string.IsNullOrWhiteSpace(effective) ? "container" : "page";
            m.ServerAddressProblem = AddressProblem(m.ServerAddress);

            /* what needs doing, most important first */
            foreach (var c in m.NewCars)
            {
                m.Notices.Add(new AdminNotice { Level = "info", Section = "canary", Action = "Open CANary",
                    Text = $"CANary is in a car that isn't in the garage{(c.Name.Length > 0 ? $": {c.Name}" : "")}. Add it from the garage page." });
            }
            if (!m.AuthEnabled)
            {
                m.Notices.Add(new AdminNotice { Level = "warn", Section = "signin", Action = "Turn on sign-in",
                    Text = "Sign-in is off: anyone who can open this server can see and change everything, and there's no way to add people." });
            }
            foreach (var d in m.Devices.Where(d => d.Problem != null))
            {
                m.Notices.Add(new AdminNotice { Level = d.Keyless ? "bad" : "warn", Section = "canary", Action = "Open CANary", Text = $"CANary in the {d.VehicleName}: {d.Problem}" });
            }
            if (m.ServerAddressProblem != null && m.IsRoot)
            {
                m.Notices.Add(new AdminNotice { Level = "warn", Section = "server", Action = "Set the address", Text = m.ServerAddressProblem });
            }
            if (m.AuthEnabled)
            {
                foreach (var u in m.Users.Where(u => u.VisibleCount == 0 && m.Vehicles.Count > 0))
                {
                    m.Notices.Add(new AdminNotice { Level = "info", Section = "people", Action = "Choose cars", Text = $"{u.UserName} can't see any cars yet." });
                }
            }
            if (m.Invites.Any(i => !i.ForExistingUser) && !m.EmailReady)
            {
                m.Notices.Add(new AdminNotice { Level = "info", Section = "people", Action = "See invites",
                    Text = "Email isn't set up on this server, so invites go out by link: copy it and send it yourself." });
            }
            return m;
        }

        /// <summary>Why a phone away from home couldn't use this address, or null if it looks fine.</summary>
        public static string? AddressProblem(string address)
        {
            if (!Uri.TryCreate(address, UriKind.Absolute, out var uri))
            {
                return "The server address isn't a full web address. Phones and CANary need one like https://glovebox.example.com.";
            }
            string host = uri.Host.Trim('[', ']');
            if (host.Equals("localhost", StringComparison.OrdinalIgnoreCase) || (IPAddress.TryParse(host, out var lo) && IPAddress.IsLoopback(lo)))
            {
                return $"Phones get the address {address}, but \"{host}\" means the phone itself. Set the address you reach Glovebox at from other devices.";
            }
            bool local = host.EndsWith(".local", StringComparison.OrdinalIgnoreCase) || host.EndsWith(".lan", StringComparison.OrdinalIgnoreCase)
                || host.EndsWith(".home", StringComparison.OrdinalIgnoreCase) || !host.Contains('.');
            if (IPAddress.TryParse(host, out var ip))
            {
                local = IsPrivate(ip);
            }
            if (local)
            {
                return $"Phones and CANary get {address}, which only works on your home network: away from home, drives wait until the car is back. If you reach Glovebox from outside (a domain, a reverse proxy, Tailscale), set that address instead.";
            }
            return null;
        }

        private static bool IsPrivate(IPAddress ip)
        {
            if (ip.AddressFamily == AddressFamily.InterNetworkV6)
            {
                return ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal || ip.IsIPv6UniqueLocal;
            }
            byte[] b = ip.GetAddressBytes();
            return b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254);
        }

        /* ───────────── people ───────────── */

        private static string CleanName(string? s) => new string((s ?? string.Empty).Where(c => !char.IsControl(c)).ToArray()).Trim();

        private string? CheckEmail(string email, int exceptUserId)
        {
            if (email.Length == 0)
            {
                return null;
            }
            if (email.Length > 254 || !email.Contains('@') || email.Contains(' ') || email.StartsWith('@') || email.EndsWith('@'))
            {
                return "That email address doesn't look right.";
            }
            var other = _users.GetUserRecordByEmailAddress(email);
            return other.Id != default && other.Id != exceptUserId ? $"{other.UserName} already has that email address." : null;
        }

        /// <summary>Adds a person who can sign in straight away, with the password the admin chose (or had made up) and the cars they can see.</summary>
        [HttpPost]
        [Route("/Admin/AddUser")]
        public IActionResult AddUser(string? userName, string? email, string? password, bool isAdmin, List<int>? vehicleIds)
        {
            if (!_config.GetServerAuthEnabled())
            {
                return Fail("Turn on sign-in first (Admin > Sign-in). Without it everyone uses the owner account.");
            }
            string name = CleanName(userName);
            if (name.Length == 0)
            {
                return Fail("Give them a user name to sign in with.");
            }
            if (name.Length > 64)
            {
                return Fail("Keep the user name under 64 characters.");
            }
            if (_users.GetUserRecordByUserName(name).Id != default)
            {
                return Fail($"Someone already signs in as {name}.");
            }
            string mail = (email ?? string.Empty).Trim();
            if (CheckEmail(mail, 0) is { } bad)
            {
                return Fail(bad);
            }
            if ((password ?? string.Empty).Length < 8)
            {
                return Fail("Use a password of at least 8 characters, or tap Make one up.");
            }
            var user = new UserData { UserName = name, EmailAddress = mail, Password = StaticHelper.GetHash(password!), IsAdmin = isAdmin };
            if (!_users.SaveUserRecord(user))
            {
                return Fail("Glovebox couldn't save the new person.", 500);
            }
            var saved = _users.GetUserRecordByUserName(name);
            int added = SetVehicles(saved.Id, vehicleIds ?? new());
            _logger.LogInformation($"Admin: {User.Identity?.Name} added {name}{(isAdmin ? " (admin)" : "")} with {added} car(s)");
            return Json(new { ok = true, user = new { id = saved.Id, name = saved.UserName }, server = PublicUrl() });
        }

        /// <summary>Changes a person's user name and email address.</summary>
        [HttpPost]
        [Route("/Admin/EditUser")]
        public IActionResult EditUser(int userId, string? userName, string? email)
        {
            var user = _users.GetUserRecordById(userId);
            if (user == null || user.Id == default)
            {
                return Fail("That person isn't on this server any more.", 404);
            }
            string name = CleanName(userName);
            if (name.Length == 0 || name.Length > 64)
            {
                return Fail("Give them a user name of 1 to 64 characters.");
            }
            var other = _users.GetUserRecordByUserName(name);
            if (other.Id != default && other.Id != userId)
            {
                return Fail($"Someone already signs in as {name}.");
            }
            string mail = (email ?? string.Empty).Trim();
            if (CheckEmail(mail, userId) is { } bad)
            {
                return Fail(bad);
            }
            user.UserName = name;
            user.EmailAddress = mail;
            return _users.SaveUserRecord(user) ? Json(new { ok = true }) : Fail("Glovebox couldn't save the change.", 500);
        }

        /// <summary>Sets a new password for someone. They can sign in with it at once; their phones stay signed in.</summary>
        [HttpPost]
        [Route("/Admin/SetUserPassword")]
        public IActionResult SetUserPassword(int userId, string? password)
        {
            var user = _users.GetUserRecordById(userId);
            if (user == null || user.Id == default)
            {
                return Fail("That person isn't on this server any more.", 404);
            }
            if ((password ?? string.Empty).Length < 8)
            {
                return Fail("Use a password of at least 8 characters.");
            }
            user.Password = StaticHelper.GetHash(password!);
            return _users.SaveUserRecord(user) ? Json(new { ok = true }) : Fail("Glovebox couldn't save the password.", 500);
        }

        /// <summary>Which cars someone can see and edit: exactly the ones given.</summary>
        [HttpPost]
        [Route("/Admin/SetUserVehicles")]
        public IActionResult SetUserVehicles(int userId, List<int>? vehicleIds)
        {
            var user = _users.GetUserRecordById(userId);
            if (user == null || user.Id == default)
            {
                return Fail("That person isn't on this server any more.", 404);
            }
            SetVehicles(userId, vehicleIds ?? new(), removeOthers: true);
            return Json(new { ok = true });
        }

        private int SetVehicles(int userId, List<int> wanted, bool removeOthers = false)
        {
            var existing = _access.GetUserAccessByUserId(userId).Select(a => a.Id.VehicleId).ToHashSet();
            var real = _vehicles.GetVehicles().Select(v => v.Id).ToHashSet();
            int added = 0;
            foreach (int id in wanted.Distinct().Where(real.Contains))
            {
                if (!existing.Contains(id) && _userLogic.AddUserAccessToVehicle(userId, id))
                {
                    added++;
                }
            }
            if (removeOthers)
            {
                foreach (int id in existing.Where(id => !wanted.Contains(id)))
                {
                    _userLogic.DeleteCollaboratorFromVehicle(userId, id);
                }
            }
            return added;
        }

        /// <summary>
        /// A sign-in code for someone's phone, shown as a QR code: the app scans it and is signed in as them, with a
        /// token of their own. Handy for setting up a family member's phone without their password.
        /// </summary>
        [HttpPost]
        [Route("/Admin/LinkPhoneFor")]
        public IActionResult LinkPhoneFor(int userId, string? device)
        {
            if (userId == -1 && !IsRoot)
            {
                return RootOnly();
            }
            if (userId != -1)
            {
                var user = _users.GetUserRecordById(userId);
                if (user == null || user.Id == default)
                {
                    return Fail("That person isn't on this server any more.", 404);
                }
            }
            var made = AppTokens.CreatePhoneToken(_userLogic, _keys, userId, device);
            if (made == null)
            {
                return Fail("Glovebox couldn't make a sign-in code.", 500);
            }
            _activity.Made(made.Value.Record.Id);
            string server = PublicUrl();
            return Json(new { ok = true, server, link = $"glovebox://link?server={Uri.EscapeDataString(server)}&token={made.Value.Key}" });
        }

        /// <summary>Signs every phone of someone out: their app tokens are deleted. Other keys stay.</summary>
        [HttpPost]
        [Route("/Admin/SignOutPhones")]
        public IActionResult SignOutPhones(int userId)
        {
            if (userId == -1 && !IsRoot)
            {
                return RootOnly();
            }
            int count = 0;
            foreach (var key in _keys.GetAPIKeyRecordsByUserId(userId).Where(k => AppTokens.KindOf(k.Name) == AppTokens.Kind.Phone))
            {
                if (_keys.DeleteAPIKeyById(key.Id))
                {
                    _activity.Forget(key.Id);
                    count++;
                }
            }
            return Json(new { ok = true, count });
        }

        /// <summary>
        /// An invite: a one-time code tied to an email address, and the link that opens the sign-up page with both filled
        /// in. Emailed too when the server can send email. An address that already has a code gets the same one back.
        /// </summary>
        [HttpPost]
        [Route("/Admin/Invite")]
        public async Task<IActionResult> Invite(string? email, bool send)
        {
            if (!_config.GetServerAuthEnabled())
            {
                return Fail("Turn on sign-in first (Admin > Sign-in).");
            }
            if (_config.GetServerDisabledRegistration())
            {
                return Fail("Sign-up is closed on this server (Admin > Sign-in > Who can join), so an invite link wouldn't open. Add the person yourself instead.");
            }
            string mail = (email ?? string.Empty).Trim();
            if (mail.Length == 0)
            {
                return Fail("Enter their email address: the invite is tied to it.");
            }
            if (CheckEmail(mail, 0) is { } bad)
            {
                return Fail(bad.Contains("already has") ? $"{mail} already has an account." : bad);
            }
            bool canSend = send && EmailReady();
            bool emailed = false;
            string? warning = null;
            var token = _tokens.GetTokenRecordByEmailAddress(mail);
            if (token == null || token.Id == default)
            {
                var result = await _loginLogic.GenerateUserToken(mail, canSend);
                token = _tokens.GetTokenRecordByEmailAddress(mail);
                if (token == null || token.Id == default)
                {
                    return Fail(string.IsNullOrWhiteSpace(result.Message) ? "Glovebox couldn't make the invite." : result.Message, 500);
                }
                emailed = canSend && result.Success;
                if (canSend && !result.Success) warning = "The email didn't go out. Check the email settings, or send the link yourself.";
            }
            else if (canSend)
            {
                var sent = await _mail.NotifyUserForRegistration(mail, token.Body);
                emailed = sent.Success;
                if (!sent.Success) warning = "The email didn't go out. Check the email settings, or send the link yourself.";
            }
            return Json(new { ok = true, email = mail, code = token.Body, link = InviteLink(token, false), emailed, warning });
        }

        /* ───────────── phones and keys ───────────── */

        /// <summary>Deletes a key: the phone, device or integration that used it is signed out.</summary>
        [HttpPost]
        [Route("/Admin/RevokeKey")]
        public IActionResult RevokeKey(int keyId)
        {
            var key = _keys.GetAPIKeyById(keyId);
            if (key == null || key.Id == default)
            {
                return Json(new { ok = true });
            }
            if (key.UserId == -1 && !IsRoot)
            {
                return Fail("Only the owner account can remove its own keys.", 403);
            }
            if (!_keys.DeleteAPIKeyById(keyId))
            {
                return Fail("Glovebox couldn't remove the key.", 500);
            }
            _activity.Forget(keyId);
            _logger.LogInformation($"Admin: {User.Identity?.Name} removed the key \"{key.Name}\"");
            return Json(new { ok = true });
        }

        /// <summary>A key of your own for an integration (Home Assistant, a script), shown once.</summary>
        [HttpPost]
        [Route("/Admin/AddKey")]
        public IActionResult AddKey(string? name, string? access)
        {
            string keyName = CleanName(name);
            if (keyName.Length == 0)
            {
                return Fail("Name the key after what will use it, like Home Assistant.");
            }
            if (keyName.Length > 60)
            {
                keyName = keyName[..60];
            }
            var permissions = new List<HouseholdPermission> { HouseholdPermission.View };
            if (access is "editor" or "manager") permissions.Add(HouseholdPermission.Edit);
            if (access == "manager") permissions.Add(HouseholdPermission.Delete);
            var made = AppTokens.Create(_userLogic, _keys, UserId, keyName, permissions);
            if (made == null)
            {
                return Fail("Glovebox couldn't make the key.", 500);
            }
            _activity.Made(made.Value.Record.Id);
            return Json(new { ok = true, key = made.Value.Key, name = made.Value.Record.Name });
        }

        /// <summary>Deletes the key a car's CANary device uses: it stops reaching Glovebox until it is set up again.</summary>
        [HttpPost]
        [Route("/Admin/RevokeCanaryKey")]
        public IActionResult RevokeCanaryKey(int vehicleId, int keyId)
        {
            var key = _keys.GetAPIKeyById(keyId);
            if (key != null && key.Id != default && key.UserId == -1 && !IsRoot)
            {
                return Fail("Only the owner account can remove its own keys.", 403);
            }
            _canaryKeys.Revoke(vehicleId, keyId);
            _activity.Forget(keyId);
            return Json(new { ok = true });
        }

        /* ───────────── sign-in and the server (owner account) ───────────── */

        /// <summary>
        /// The address phones and CANary devices get, and the one email links use (upstream's LUBELOGGER_DOMAIN),
        /// written to Glovebox's server settings file like Advanced server settings does. Empty goes back to the
        /// container's variable, or the address each page is opened with.
        /// </summary>
        [HttpPost]
        [Route("/Admin/ServerAddress")]
        public IActionResult ServerAddress(string? address)
        {
            if (!IsRoot)
            {
                return RootOnly();
            }
            string a = (address ?? string.Empty).Trim().TrimEnd('/');
            if (a.Length > 0)
            {
                if (!a.Contains("://")) a = "https://" + a;
                if (!Uri.TryCreate(a, UriKind.Absolute, out var u) || (u.Scheme != Uri.UriSchemeHttp && u.Scheme != Uri.UriSchemeHttps) || string.IsNullOrEmpty(u.Host)
                    || !string.IsNullOrEmpty(u.Query) || !string.IsNullOrEmpty(u.Fragment) || !string.IsNullOrEmpty(u.UserInfo))
                {
                    return Fail("Enter the address you open Glovebox with, like https://glovebox.example.com.");
                }
            }
            if (!WriteServerSettings(o => { if (a.Length == 0) o.Remove("LUBELOGGER_DOMAIN"); else o["LUBELOGGER_DOMAIN"] = a; }))
            {
                return Fail("Glovebox's server settings file couldn't be read, so it wasn't changed. Check it under Advanced server settings.", 500);
            }
            string container = Environment.GetEnvironmentVariable("LUBELOGGER_DOMAIN") ?? string.Empty;
            string effective = a.Length > 0 ? a : !string.IsNullOrWhiteSpace(container) ? container.TrimEnd('/') : PageAddress();
            return Json(new { ok = true, address = effective, source = a.Length > 0 ? "setting" : !string.IsNullOrWhiteSpace(container) ? "container" : "page", problem = AddressProblem(effective) });
        }

        /// <summary>Who can join: people you add or invite, anyone who asks for an invite by email, or only people you add.</summary>
        [HttpPost]
        [Route("/Admin/Registration")]
        public IActionResult Registration(string? mode)
        {
            if (!IsRoot)
            {
                return RootOnly();
            }
            if (mode is not ("invite" or "open" or "closed"))
            {
                return Fail("Choose who can join.");
            }
            if (mode == "open" && !EmailReady())
            {
                return Fail("Set up email first (Advanced server settings): people asking to join get their invite code by email.");
            }
            bool written = WriteServerSettings(o =>
            {
                o.Remove("LUBELOGGER_OPEN_REGISTRATION");
                o.Remove("DisableRegistration");
                if (mode == "open") o["LUBELOGGER_OPEN_REGISTRATION"] = true;
                if (mode == "closed") o["DisableRegistration"] = true;
            });
            return written ? Json(new { ok = true, mode }) : Fail("Glovebox's server settings file couldn't be read, so it wasn't changed.", 500);
        }

        /// <summary>One value from data/config/serverConfig.json, as Glovebox's own settings hold it (not the container's variables).</summary>
        private static string ReadServerSetting(string name)
        {
            try
            {
                if (System.IO.File.Exists(StaticHelper.ServerConfigPath) && JsonNode.Parse(System.IO.File.ReadAllText(StaticHelper.ServerConfigPath)) is JsonObject o
                    && o[name] is JsonValue v && v.TryGetValue(out string? s))
                {
                    return s ?? string.Empty;
                }
            }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
            {
            }
            return string.Empty;
        }

        /// <summary>
        /// Changes values in data/config/serverConfig.json and leaves every other value as it was (Advanced server
        /// settings writes the whole file; this only touches what it was asked to). The app reads the file again on change.
        /// </summary>
        private bool WriteServerSettings(Action<JsonObject> change)
        {
            string path = StaticHelper.ServerConfigPath;
            try
            {
                JsonObject o = new();
                if (System.IO.File.Exists(path))
                {
                    string text = System.IO.File.ReadAllText(path);
                    if (!string.IsNullOrWhiteSpace(text))
                    {
                        if (JsonNode.Parse(text) is not JsonObject parsed)
                        {
                            return false;
                        }
                        o = parsed;
                    }
                }
                change(o);
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                string tmp = path + ".tmp";
                System.IO.File.WriteAllText(tmp, o.ToJsonString());
                System.IO.File.Move(tmp, path, true);
                /* read it again now, not when the file watcher gets to it, so the next request already sees the change */
                (_configuration as IConfigurationRoot)?.Reload();
                _logger.LogInformation($"Admin: {User.Identity?.Name} changed the server settings");
                return true;
            }
            catch (Exception ex) when (ex is IOException or JsonException or UnauthorizedAccessException)
            {
                _logger.LogError($"Admin: the server settings could not be written: {ex.Message}");
                return false;
            }
        }
    }
}
