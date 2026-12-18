using CarCareTracker.Models;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.Filters;

namespace CarCareTracker.Filter
{
    /// <summary>
    /// Glovebox: /api/app answers { ok, error } everywhere. The permission filters it shares with
    /// upstream's API answer in upstream's shape ({ success, message }) or with a bare "forbidden";
    /// this turns those into the same shape, with 403.
    /// </summary>
    public class AppApiAnswers : ResultFilterAttribute
    {
        public override void OnResultExecuting(ResultExecutingContext context)
        {
            if (context.Result is JsonResult { Value: OperationResponseBase answer } && !answer.Success)
            {
                if (context.HttpContext.Response.StatusCode < 400)
                {
                    context.HttpContext.Response.StatusCode = 403;
                }
                context.Result = new JsonResult(new { ok = false, error = Reason(answer.Message) });
            }
            else if (context.Result is ForbidResult)
            {
                context.HttpContext.Response.StatusCode = 403;
                context.Result = new JsonResult(new { ok = false, error = Reason(null) });
            }
        }

        private static string Reason(string? message) =>
            string.IsNullOrWhiteSpace(message) || message == "Access Denied" ? "This sign-in isn't allowed to do that." : message;
    }
}
