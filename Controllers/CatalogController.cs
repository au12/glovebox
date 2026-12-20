using CarCareTracker.Filter;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// The shared list of service names for description dropdowns. Custom entries are stored under
    /// data/catalog; built-ins come with Glovebox. Glovebox's own; upstream has no /api/app/catalog.
    /// </summary>
    [Authorize]
    [AppApiAnswers]
    public class CatalogController : Controller
    {
        private readonly IServiceCatalog _catalog;

        public CatalogController(IServiceCatalog catalog)
        {
            _catalog = catalog;
        }

        [HttpGet]
        [Route("/api/app/catalog/services")]
        public IActionResult List()
        {
            return Json(new
            {
                ok = true,
                items = _catalog.List().Select(e => new { name = e.Name, builtIn = e.BuiltIn })
            });
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/catalog/services")]
        public IActionResult Add([FromBody] CatalogNameBody? body)
        {
            var name = body?.Name?.Trim() ?? string.Empty;
            if (name.Length == 0)
            {
                return Fail(400, "A name is required.");
            }
            if (name.Length > 120)
            {
                return Fail(400, "That name is too long.");
            }
            if (!_catalog.Add(name))
            {
                return Fail(409, "That name is already on the list.");
            }
            Response.StatusCode = 201;
            return Json(new { ok = true, items = _catalog.List().Select(e => new { name = e.Name, builtIn = e.BuiltIn }) });
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpDelete]
        [Route("/api/app/catalog/services")]
        public IActionResult Remove([FromQuery] string? name)
        {
            name = name?.Trim() ?? string.Empty;
            if (name.Length == 0)
            {
                return Fail(400, "A name is required.");
            }
            if (!_catalog.Remove(name))
            {
                return Fail(400, "Built-in names can't be removed, or that name wasn't on the list.");
            }
            return Json(new { ok = true, items = _catalog.List().Select(e => new { name = e.Name, builtIn = e.BuiltIn }) });
        }

        private IActionResult Fail(int status, string error)
        {
            Response.StatusCode = status;
            return Json(new { ok = false, error });
        }

        public class CatalogNameBody
        {
            public string? Name { get; set; }
        }
    }
}
