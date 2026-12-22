using System.Security.Claims;
using System.Text.Json;
using CarCareTracker.Diagnostics;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// Debug mode and the report to send when something is wrong (docs/debug.md): Admin > Help and diagnostics for
    /// the web, /api/app/debug for the phones, and where a browser says what went wrong on a page while it is on.
    /// </summary>
    [Authorize]
    [AppApiAnswers]
    public class DiagnosticsController : Controller
    {
        private readonly DebugMode _debug;
        private readonly DebugReport _report;
        private readonly IApiKeyRecordDataAccess _keys;
        private readonly ILogger<DiagnosticsController> _logger;

        public DiagnosticsController(DebugMode debug, DebugReport report, IApiKeyRecordDataAccess keys, ILogger<DiagnosticsController> logger)
        {
            _debug = debug;
            _report = report;
            _keys = keys;
            _logger = logger;
        }

        private bool IsAdmin => User.IsInRole(nameof(UserData.IsRootUser)) || User.IsInRole(nameof(UserData.IsAdmin));

        private IActionResult Fail(string error, int status)
        {
            Response.StatusCode = status;
            return Json(new { ok = false, error });
        }

        private IActionResult AdminOnly() => Fail("Only an admin can do that.", 403);

        /// <summary>The name of the phone this request came from, by its token.</summary>
        private string From(string fallback)
        {
            string key = Request.Headers["x-api-key"].ToString();
            var record = string.IsNullOrWhiteSpace(key) ? null : _keys.GetAPIKeyByKey(StaticHelper.GetHash(key.Trim()));
            return record != null && record.Id != default ? AppTokens.DisplayName(record.Name) : fallback;
        }

        private IActionResult Switch(bool on, string by)
        {
            try
            {
                _debug.Set(on, by);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                _logger.LogError($"Debug mode could not be saved: {ex.Message}");
                return Fail("Glovebox couldn't save the setting. Is its data folder writable?", 500);
            }
            return Json(new { ok = true, on = _debug.On, until = _debug.Until });
        }

        /* ───────── the admin page ───────── */

        [HttpPost]
        [Route("/Admin/Debug/Set")]
        public IActionResult Set(bool on) => IsAdmin ? Switch(on, "the web page") : AdminOnly();

        [HttpGet]
        [Route("/Admin/Debug/Summary")]
        public async Task<IActionResult> Summary()
        {
            if (!IsAdmin)
            {
                return Forbid();
            }
            await _debug.FlushAsync();
            return Content(_report.Files(0, null, User.Identity?.Name)[0].Text, "text/plain; charset=utf-8");
        }

        [HttpGet]
        [Route("/Admin/Debug/Report")]
        public async Task<IActionResult> Report(bool phones = true)
        {
            if (!IsAdmin)
            {
                return Forbid();
            }
            await _debug.FlushAsync();
            var zip = new MemoryStream();
            _report.WriteZip(zip, phones, User.Identity?.Name);
            zip.Position = 0;
            return File(zip, "application/zip", $"glovebox-report-{DateTime.Now:yyyyMMdd-HHmm}.zip");
        }

        [HttpGet]
        [Route("/Admin/Debug/PhoneReport")]
        public IActionResult PhoneReport(string? id)
        {
            if (!IsAdmin)
            {
                return Forbid();
            }
            return _report.ReportPath(id) is { } path ? PhysicalFile(path, "application/zip", id) : NotFound();
        }

        [HttpPost]
        [Route("/Admin/Debug/DeletePhoneReport")]
        public IActionResult DeletePhoneReport(string? id) => !IsAdmin ? AdminOnly() : _report.DeletePhoneReport(id) ? Json(new { ok = true }) : Fail("That report is gone already.", 404);

        [HttpPost]
        [Route("/Admin/Debug/Clear")]
        public IActionResult Clear()
        {
            if (!IsAdmin)
            {
                return AdminOnly();
            }
            _debug.Clear();
            return Json(new { ok = true });
        }

        /* ───────── a browser with debug mode on ───────── */

        /// <summary>Errors, failed requests and slow pages from a browser (wwwroot/js/debug.js, loaded only while it is on).</summary>
        [HttpPost]
        [Route("/api/debug/client")]
        [RequestSizeLimit(128 * 1024)]
        public async Task<IActionResult> Client()
        {
            if (!_debug.On)
            {
                return Json(new { ok = true, on = false });
            }
            try
            {
                using var doc = await JsonDocument.ParseAsync(Request.Body);
                if (doc.RootElement.ValueKind == JsonValueKind.Array)
                {
                    foreach (var e in doc.RootElement.EnumerateArray().Take(100))
                    {
                        _debug.Log("web", e.ValueKind == JsonValueKind.String ? e.GetString() ?? string.Empty : e.GetRawText());
                    }
                }
            }
            catch (JsonException)
            {
                return Fail("Not JSON.", 400);
            }
            return Json(new { ok = true, on = true });
        }

        /* ───────── the phones ───────── */

        /// <summary>Whether the server records in detail, and whether this person may change it.</summary>
        [HttpGet]
        [Route("/api/app/debug")]
        public IActionResult State() => Json(new { ok = true, on = _debug.On, since = _debug.Since, until = _debug.Until, canChange = IsAdmin, serverTime = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() });

        public sealed class SwitchRequest
        {
            public bool On { get; set; }
        }

        /// <summary>A phone's debug mode switches the server's on and off with it, for an admin.</summary>
        [HttpPost]
        [Route("/api/app/debug")]
        public IActionResult SetFromPhone([FromBody] SwitchRequest? request) => !IsAdmin ? AdminOnly() : request == null ? Fail("Say on or off.", 400) : Switch(request.On, From("a phone"));

        /// <summary>A phone's report, kept for the admin page ("Send to my Glovebox"). A zip file, up to 48 MB.</summary>
        [HttpPost]
        [Route("/api/app/debug/report")]
        [RequestSizeLimit(DebugReport.MaxPhoneReport + 1024)]
        public async Task<IActionResult> TakeReport()
        {
            string? id = await _report.SavePhoneReport(Request.Body, From("phone"), HttpContext.RequestAborted);
            if (id == null)
            {
                return Fail("That isn't a report, or it is bigger than 48 MB.", 400);
            }
            _logger.LogInformation($"A debug report arrived: {id}");
            return Json(new { ok = true, id });
        }

        /// <summary>The server's part of a phone's report, so an admin sends one file with both sides in it.</summary>
        [HttpGet]
        [Route("/api/app/debug/server")]
        public async Task<IActionResult> ServerPart(long since = 0)
        {
            if (!IsAdmin)
            {
                return AdminOnly();
            }
            await _debug.FlushAsync();
            var from = since > 0 && since < 253402300799 ? DateTimeOffset.FromUnixTimeSeconds(since) : (DateTimeOffset?)null;
            return Json(new { ok = true, files = _report.Files(6L * 1024 * 1024, from, User.Identity?.Name).Select(f => new { name = f.Name, text = f.Text }) });
        }
    }
}
