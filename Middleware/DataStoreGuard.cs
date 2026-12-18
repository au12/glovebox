using System.Net;
using System.Text.Json;
using CarCareTracker.Helper;

namespace CarCareTracker.Middleware
{
    /// <summary>
    /// Glovebox: when the database can't be read, say so. Without this a PostgreSQL outage showed an
    /// empty garage, and a signed-in user was sent back to the login page as if their account were gone.
    /// Answers 503 with a short page for browsers and JSON for the API and for pages loading a part of
    /// themselves, so nothing is mistaken for "no records".
    /// </summary>
    public class DataStoreGuard
    {
        public const string Header = "X-Glovebox-Error";
        public const string Message = "The database can't be reached right now. Try again in a moment.";
        public const string WriteMessage = "The database can't be reached right now, so this was not saved. Try again in a moment.";
        private readonly RequestDelegate _next;
        private readonly ILogger<DataStoreGuard> _logger;

        public DataStoreGuard(RequestDelegate next, ILogger<DataStoreGuard> logger)
        {
            _next = next;
            _logger = logger;
        }

        private static bool IsWrite(Exception? ex)
        {
            for (var depth = 0; ex != null && depth < 8; ex = ex.InnerException, depth++)
            {
                if (ex is DataStoreException store)
                {
                    return store.Write;
                }
            }
            return false;
        }

        public static bool IsDataStoreFailure(Exception? ex)
        {
            for (var depth = 0; ex != null && depth < 8; ex = ex.InnerException, depth++)
            {
                if (ex is DataStoreException || ex is Npgsql.NpgsqlException || ex is LiteDB.LiteException)
                {
                    return true;
                }
            }
            return false;
        }

        public async Task InvokeAsync(HttpContext context)
        {
            try
            {
                await _next(context);
            }
            catch (Exception ex) when (IsDataStoreFailure(ex) && !context.Response.HasStarted)
            {
                _logger.LogError(ex, "Database failure on {Method} {Path}", context.Request.Method, context.Request.Path);
                context.Response.Clear();
                context.Response.StatusCode = (int)HttpStatusCode.ServiceUnavailable;
                context.Response.Headers[Header] = "database";
                context.Response.Headers["Retry-After"] = "10";
                context.Response.Headers["Cache-Control"] = "no-store";
                var request = context.Request;
                var wantsJson = request.Path.StartsWithSegments("/api")
                    || request.Headers["X-Requested-With"] == "XMLHttpRequest"
                    || request.Headers.Accept.ToString().Contains("application/json", StringComparison.OrdinalIgnoreCase)
                    || !HttpMethods.IsGet(request.Method);
                if (wantsJson)
                {
                    context.Response.ContentType = "application/json; charset=utf-8";
                    await context.Response.WriteAsync(JsonSerializer.Serialize(new { success = false, message = IsWrite(ex) ? WriteMessage : Message }));
                }
                else
                {
                    context.Response.ContentType = "text/html; charset=utf-8";
                    await context.Response.WriteAsync(Page);
                }
            }
        }

        // No layout, no translation, no settings: every one of those reads the database.
        private const string Page = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Glovebox: database unavailable</title>
<style>
:root { color-scheme: light dark; }
body { font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center; background: Canvas; color: CanvasText; }
main { max-width: 28rem; padding: 2rem; }
h1 { font-size: 1.35rem; margin: 0 0 .5rem; }
p { line-height: 1.5; margin: 0 0 1rem; opacity: .85; }
button { font: inherit; padding: .6rem 1.1rem; border-radius: .5rem; border: 1px solid currentColor; background: transparent; color: inherit; cursor: pointer; }
</style>
</head>
<body>
<main>
<h1>The database can't be reached</h1>
<p>Glovebox is running, but it couldn't read its database just now. Your records have not been changed. This page tries again on its own.</p>
<button type="button" onclick="location.reload()">Try again</button>
</main>
<script>setTimeout(function () { location.reload(); }, 15000);</script>
</body>
</html>
""";
    }
}
