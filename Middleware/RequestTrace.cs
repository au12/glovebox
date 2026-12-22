using System.Diagnostics;
using System.Security.Claims;
using System.Security.Cryptography;
using CarCareTracker.Diagnostics;

namespace CarCareTracker.Middleware
{
    /// <summary>
    /// With debug mode on, notes every request: what was asked, by whom, the answer, sizes and how long it took. The
    /// phones send a number with each request (X-Request-Id), which ties a line here to the same request in the phone's
    /// own record. Off, it is one check and straight on.
    /// </summary>
    public sealed class RequestTrace
    {
        public const string NoteKey = "glovebox.note";
        private readonly RequestDelegate _next;
        private readonly DebugMode _debug;

        public RequestTrace(RequestDelegate next, DebugMode debug)
        {
            _next = next;
            _debug = debug;
        }

        /// <summary>Adds what became of a request to its line ("received=65536 complete=False").</summary>
        public static void Note(HttpContext context, string text) =>
            context.Items[NoteKey] = context.Items[NoteKey] is string before ? before + " " + text : text;

        public Task InvokeAsync(HttpContext context) => _debug.On ? Traced(context) : _next(context);

        private async Task Traced(HttpContext context)
        {
            var request = context.Request;
            string path = request.Path.Value ?? "/";
            string id = request.Headers["X-Request-Id"].ToString();
            if (id.Length is 0 or > 40 || id.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-'))
            {
                id = "s-" + Convert.ToHexString(RandomNumberGenerator.GetBytes(3)).ToLowerInvariant();
            }
            long started = Stopwatch.GetTimestamp();
            Exception? thrown = null;
            try
            {
                await _next(context);
            }
            catch (Exception ex)
            {
                thrown = ex;
                throw;
            }
            finally
            {
                double ms = Stopwatch.GetElapsedTime(started).TotalMilliseconds;
                int status = thrown != null ? 500 : context.Response.StatusCode;
                bool page = Path.HasExtension(path) && !path.StartsWith("/api", StringComparison.OrdinalIgnoreCase);
                if (!page || status >= 400 || ms > 1000) /* a page's pictures and styles only when something is off */
                {
                    string who = context.User.Identity?.IsAuthenticated == true ? context.User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "?" : "-";
                    string how = !string.IsNullOrEmpty(request.Headers["x-api-key"].ToString()) ? "key" : request.Cookies.Count > 0 ? "cookie" : "none";
                    string agent = request.Headers.UserAgent.ToString();
                    _debug.Log("http", $"id={id} {request.Method} {path}{request.QueryString} {status} ms={ms:0} in={request.ContentLength ?? 0} out={context.Response.ContentLength ?? 0} user={who} auth={how}"
                        + $" from={(context.Request.Headers.ContainsKey("X-Forwarded-For") ? "proxy" : "direct")} agent=\"{(agent.Length > 90 ? agent[..90] : agent)}\""
                        + (context.Items[NoteKey] is string note ? $" | {note}" : string.Empty)
                        + (context.RequestAborted.IsCancellationRequested ? " | the other side hung up" : string.Empty)
                        + (thrown != null ? $" | {thrown.GetType().Name}: {thrown.Message}" : string.Empty));
                }
            }
        }
    }
}
