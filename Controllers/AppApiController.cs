using System.Globalization;
using System.Security.Claims;
using System.Text.Json;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Filter;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace CarCareTracker.Controllers
{
    /// <summary>
    /// The rest of /api/app: every record type, vehicles and attachments, for the phone apps and anything
    /// else that wants Glovebox's data without scraping its pages. Glovebox's own; upstream has no /api/app.
    ///
    /// Two rules shape it.
    ///
    /// Typed, and the same on every server. Upstream's /api/vehicle answers and accepts strings in the
    /// server's culture ("12/01/2026", "89,50"). Here a date is "2026-12-01", a number is a number, a flag
    /// is true or false and tags are a list, whatever the server's language.
    ///
    /// One way to write. Adds, changes and deletes are handed to upstream's own API actions, so everything
    /// that goes with a write (the automatic odometer entry, supplies returned on delete, webhooks, the
    /// permission checks) is the same code the web pages and /api/vehicle run. Nothing is stored from here.
    /// </summary>
    [Authorize]
    [AppApiAnswers]
    public partial class AppApiController : Controller
    {
        private const string IsoDate = "yyyy-MM-dd";
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

        private readonly IVehicleDataAccess _vehicles;
        private readonly IServiceRecordDataAccess _service;
        private readonly ICollisionRecordDataAccess _repairs;
        private readonly IUpgradeRecordDataAccess _upgrades;
        private readonly IGasRecordDataAccess _gas;
        private readonly IOdometerRecordDataAccess _odometer;
        private readonly ITaxRecordDataAccess _taxes;
        private readonly INoteDataAccess _notes;
        private readonly IReminderRecordDataAccess _reminders;
        private readonly IPlanRecordDataAccess _plans;
        private readonly ISupplyRecordDataAccess _supplies;
        private readonly IEquipmentRecordDataAccess _equipment;
        private readonly IInspectionRecordDataAccess _inspections;
        private readonly IExtraFieldDataAccess _extraFields;
        private readonly IGasHelper _gasHelper;
        private readonly IReminderHelper _reminderHelper;
        private readonly IVehicleLogic _vehicleLogic;
        private readonly IUserLogic _userLogic;
        private readonly IConfigHelper _config;
        private readonly IGloveboxHelper _glovebox;

        public AppApiController(IVehicleDataAccess vehicles, IServiceRecordDataAccess service, ICollisionRecordDataAccess repairs,
            IUpgradeRecordDataAccess upgrades, IGasRecordDataAccess gas, IOdometerRecordDataAccess odometer, ITaxRecordDataAccess taxes,
            INoteDataAccess notes, IReminderRecordDataAccess reminders, IPlanRecordDataAccess plans, ISupplyRecordDataAccess supplies,
            IEquipmentRecordDataAccess equipment, IInspectionRecordDataAccess inspections, IExtraFieldDataAccess extraFields,
            IGasHelper gasHelper, IReminderHelper reminderHelper, IVehicleLogic vehicleLogic, IUserLogic userLogic, IConfigHelper config,
            IGloveboxHelper glovebox)
        {
            _vehicles = vehicles;
            _service = service;
            _repairs = repairs;
            _upgrades = upgrades;
            _gas = gas;
            _odometer = odometer;
            _taxes = taxes;
            _notes = notes;
            _reminders = reminders;
            _plans = plans;
            _supplies = supplies;
            _equipment = equipment;
            _inspections = inspections;
            _extraFields = extraFields;
            _gasHelper = gasHelper;
            _reminderHelper = reminderHelper;
            _vehicleLogic = vehicleLogic;
            _userLogic = userLogic;
            _config = config;
            _glovebox = glovebox;
        }

        private int UserId => int.Parse(User.FindFirstValue(ClaimTypes.NameIdentifier) ?? "-1");
        private bool IsRoot => User.IsInRole(nameof(UserData.IsRootUser));

        // ---------------------------------------------------------------------------------------------
        // What a record looks like, per kind
        // ---------------------------------------------------------------------------------------------

        /// <summary>One field of a record. <c>Write</c> names the property of upstream's input model; null means read-only.</summary>
        private sealed record Field(string Name, string Type, Func<object, object?> Read, string? Write = null, bool Required = false);

        private sealed class Kind
        {
            public string Name = "";
            public ImportMode Section;
            public Field[] Fields = Array.Empty<Field>();
            public Func<int, IEnumerable<object>> List = _ => Array.Empty<object>();
            public Func<int, object?> Find = _ => null;
            public Func<object, int> Id = _ => 0;
            public Func<object, int> VehicleId = _ => 0;
            public Func<object, DateTime?> Date = _ => null;
            public Func<object, IEnumerable<string>> Tags = _ => Array.Empty<string>();
            /// <summary>Upstream's input model, and the three actions that take it. Null: read-only kind.</summary>
            public Type? Input;
            public Func<APIController, int, object, IActionResult>? Add;
            public Func<APIController, object, IActionResult>? Update;
            public Func<APIController, int, IActionResult>? Delete;
            /// <summary>Values worked out from a car's whole history (fuel economy, how soon a reminder is due).</summary>
            public Func<int, Dictionary<int, Dictionary<string, object?>>>? Computed;
        }

        private static string D(DateTime d) => d.ToString(IsoDate, CultureInfo.InvariantCulture);
        // Stored files and web links, each with the kind of viewer it opens in; links to other records stay on the server.
        private static object Files(List<UploadedFiles>? files) => AppFiles.List(files);
        private static object Extras(List<ExtraField>? fields) => (fields ?? new())
            .Select(f => new { name = f.Name, value = f.Value, required = f.IsRequired, type = f.FieldType.ToString() }).ToList();

        private static Field[] Common<T>(Func<T, List<string>> tags, Func<T, List<ExtraField>> extras, Func<T, List<UploadedFiles>> files) => new[]
        {
            new Field("tags", "tags", r => tags((T)r), "Tags"),
            new Field("extraFields", "extraFields", r => Extras(extras((T)r)), "ExtraFields"),
            new Field("files", "files", r => Files(files((T)r)), "Files"),
        };

        private Kind Generic<T>(string name, ImportMode section, Func<int, List<T>> list, Func<int, T> find,
            Func<APIController, int, GenericRecordExportModel, IActionResult> add,
            Func<APIController, GenericRecordExportModel, IActionResult> update,
            Func<APIController, int, IActionResult> delete) where T : GenericRecord => new Kind
        {
            Name = name,
            Section = section,
            Fields = new[]
            {
                new Field("date", "date", r => D(((T)r).Date), "Date", true),
                new Field("odometer", "integer", r => ((T)r).Mileage, "Odometer", true),
                new Field("description", "text", r => ((T)r).Description, "Description", true),
                new Field("cost", "number", r => ((T)r).Cost, "Cost", true),
                new Field("notes", "text", r => ((T)r).Notes, "Notes"),
            }.Concat(Common<T>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
            List = v => list(v).Cast<object>(),
            Find = id => find(id),
            Id = r => ((T)r).Id,
            VehicleId = r => ((T)r).VehicleId,
            Date = r => ((T)r).Date,
            Tags = r => ((T)r).Tags,
            Input = typeof(GenericRecordExportModel),
            Add = (api, v, input) => add(api, v, (GenericRecordExportModel)input),
            Update = (api, input) => update(api, (GenericRecordExportModel)input),
            Delete = delete
        };

        private List<Kind> Kinds() => new()
        {
            Generic("service", ImportMode.ServiceRecord, _service.GetServiceRecordsByVehicleId, _service.GetServiceRecordById,
                (api, v, i) => api.AddServiceRecord(v, i), (api, i) => api.UpdateServiceRecord(i), (api, id) => api.DeleteServiceRecord(id)),
            Generic("repair", ImportMode.RepairRecord, _repairs.GetCollisionRecordsByVehicleId, _repairs.GetCollisionRecordById,
                (api, v, i) => api.AddRepairRecord(v, i), (api, i) => api.UpdateRepairRecord(i), (api, id) => api.DeleteRepairRecord(id)),
            Generic("upgrade", ImportMode.UpgradeRecord, _upgrades.GetUpgradeRecordsByVehicleId, _upgrades.GetUpgradeRecordById,
                (api, v, i) => api.AddUpgradeRecord(v, i), (api, i) => api.UpdateUpgradeRecord(i), (api, id) => api.DeleteUpgradeRecord(id)),
            new Kind
            {
                Name = "fuel",
                Section = ImportMode.GasRecord,
                Fields = new[]
                {
                    new Field("date", "date", r => D(((GasRecord)r).Date), "Date", true),
                    new Field("odometer", "integer", r => ((GasRecord)r).Mileage, "Odometer", true),
                    new Field("fuelConsumed", "number", r => ((GasRecord)r).Gallons, "FuelConsumed", true),
                    new Field("cost", "number", r => ((GasRecord)r).Cost, "Cost", true),
                    new Field("isFillToFull", "boolean", r => ((GasRecord)r).IsFillToFull, "IsFillToFull", true),
                    new Field("missedFuelUp", "boolean", r => ((GasRecord)r).MissedFuelUp, "MissedFuelUp", true),
                    new Field("startingSoc", "integer", r => ((GasRecord)r).StartingSoc, "StartingSoc"),
                    new Field("endingSoc", "integer", r => ((GasRecord)r).EndingSoc, "EndingSoc"),
                    new Field("notes", "text", r => ((GasRecord)r).Notes, "Notes"),
                    new Field("fuelEconomy", "number", _ => null),
                    new Field("unitCost", "number", _ => null),
                    new Field("distance", "integer", _ => null),
                }.Concat(Common<GasRecord>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _gas.GetGasRecordsByVehicleId(v),
                Find = id => _gas.GetGasRecordById(id),
                Id = r => ((GasRecord)r).Id,
                VehicleId = r => ((GasRecord)r).VehicleId,
                Date = r => ((GasRecord)r).Date,
                Tags = r => ((GasRecord)r).Tags,
                Input = typeof(GasRecordExportModel),
                Add = (api, v, i) => api.AddGasRecord(v, (GasRecordExportModel)i),
                Update = (api, i) => api.UpdateGasRecord((GasRecordExportModel)i),
                Delete = (api, id) => api.DeleteGasRecord(id),
                Computed = FuelFigures
            },
            new Kind
            {
                Name = "odometer",
                Section = ImportMode.OdometerRecord,
                Fields = new[]
                {
                    new Field("date", "date", r => D(((OdometerRecord)r).Date), "Date", true),
                    new Field("initialOdometer", "integer", r => ((OdometerRecord)r).InitialMileage, "InitialOdometer"),
                    new Field("odometer", "integer", r => ((OdometerRecord)r).Mileage, "Odometer", true),
                    new Field("distance", "integer", r => ((OdometerRecord)r).DistanceTraveled),
                    new Field("notes", "text", r => ((OdometerRecord)r).Notes, "Notes"),
                }.Concat(Common<OdometerRecord>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _odometer.GetOdometerRecordsByVehicleId(v),
                Find = id => _odometer.GetOdometerRecordById(id),
                Id = r => ((OdometerRecord)r).Id,
                VehicleId = r => ((OdometerRecord)r).VehicleId,
                Date = r => ((OdometerRecord)r).Date,
                Tags = r => ((OdometerRecord)r).Tags,
                Input = typeof(OdometerRecordExportModel),
                Add = (api, v, i) => api.AddOdometerRecord(v, (OdometerRecordExportModel)i),
                Update = (api, i) => api.UpdateOdometerRecord((OdometerRecordExportModel)i),
                Delete = (api, id) => api.DeleteOdometerRecord(id)
            },
            new Kind
            {
                Name = "tax",
                Section = ImportMode.TaxRecord,
                Fields = new[]
                {
                    new Field("date", "date", r => D(((TaxRecord)r).Date), "Date", true),
                    new Field("description", "text", r => ((TaxRecord)r).Description, "Description", true),
                    new Field("cost", "number", r => ((TaxRecord)r).Cost, "Cost", true),
                    new Field("notes", "text", r => ((TaxRecord)r).Notes, "Notes"),
                    new Field("isRecurring", "boolean", r => ((TaxRecord)r).IsRecurring),
                }.Concat(Common<TaxRecord>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _taxes.GetTaxRecordsByVehicleId(v),
                Find = id => _taxes.GetTaxRecordById(id),
                Id = r => ((TaxRecord)r).Id,
                VehicleId = r => ((TaxRecord)r).VehicleId,
                Date = r => ((TaxRecord)r).Date,
                Tags = r => ((TaxRecord)r).Tags,
                Input = typeof(TaxRecordExportModel),
                Add = (api, v, i) => api.AddTaxRecord(v, (TaxRecordExportModel)i),
                Update = (api, i) => api.UpdateTaxRecord((TaxRecordExportModel)i),
                Delete = (api, id) => api.DeleteTaxRecord(id)
            },
            new Kind
            {
                Name = "note",
                Section = ImportMode.NoteRecord,
                Fields = new[]
                {
                    new Field("description", "text", r => ((Note)r).Description, "Description", true),
                    new Field("noteText", "text", r => ((Note)r).NoteText, "NoteText", true),
                    new Field("pinned", "boolean", r => ((Note)r).Pinned, "Pinned"),
                }.Concat(Common<Note>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _notes.GetNotesByVehicleId(v),
                Find = id => _notes.GetNoteById(id),
                Id = r => ((Note)r).Id,
                VehicleId = r => ((Note)r).VehicleId,
                Tags = r => ((Note)r).Tags,
                Input = typeof(NoteRecordExportModel),
                Add = (api, v, i) => api.AddNote(v, (NoteRecordExportModel)i),
                Update = (api, i) => api.UpdateNote((NoteRecordExportModel)i),
                Delete = (api, id) => api.DeleteNote(id)
            },
            new Kind
            {
                Name = "reminder",
                Section = ImportMode.ReminderRecord,
                Fields = new[]
                {
                    new Field("description", "text", r => ((ReminderRecord)r).Description, "Description", true),
                    new Field("metric", "Date|Odometer|Both", r => ((ReminderRecord)r).Metric.ToString(), "Metric", true),
                    new Field("dueDate", "date", r => ((ReminderRecord)r).Metric == ReminderMetric.Odometer ? null : D(((ReminderRecord)r).Date), "DueDate"),
                    new Field("dueOdometer", "integer", r => ((ReminderRecord)r).Metric == ReminderMetric.Date ? null : ((ReminderRecord)r).Mileage, "DueOdometer"),
                    new Field("notes", "text", r => ((ReminderRecord)r).Notes, "Notes"),
                    new Field("tags", "tags", r => ((ReminderRecord)r).Tags, "Tags"),
                    new Field("isRecurring", "boolean", r => ((ReminderRecord)r).IsRecurring),
                    new Field("urgency", "NotUrgent|Urgent|VeryUrgent|PastDue", _ => null),
                    new Field("status", "overdue|urgent|soon|info|ok", _ => null),
                    new Field("dueDays", "integer", _ => null),
                    new Field("dueDistance", "integer", _ => null),
                    new Field("estimatedDays", "integer", _ => null),
                    new Field("progress", "number", _ => null),
                    new Field("headsUpMark", "number", _ => null),
                    new Field("muted", "boolean", r => ((ReminderRecord)r).MuteNotifications),
                    new Field("goalId", "text", _ => null),
                    new Field("goalParentId", "integer", _ => null),
                },
                List = v => _reminders.GetReminderRecordsByVehicleId(v),
                Find = id => _reminders.GetReminderRecordById(id),
                Id = r => ((ReminderRecord)r).Id,
                VehicleId = r => ((ReminderRecord)r).VehicleId,
                Tags = r => ((ReminderRecord)r).Tags,
                Input = typeof(ReminderExportModel),
                Add = (api, v, i) => api.AddReminderRecord(v, (ReminderExportModel)i),
                Update = (api, i) => api.UpdateReminderRecord((ReminderExportModel)i),
                Delete = (api, id) => api.DeleteReminderRecord(id),
                Computed = ReminderFigures
            },
            new Kind
            {
                Name = "plan",
                Section = ImportMode.PlanRecord,
                Fields = new[]
                {
                    new Field("description", "text", r => ((PlanRecord)r).Description, "Description", true),
                    new Field("type", "ServiceRecord|RepairRecord|UpgradeRecord", r => ((PlanRecord)r).ImportMode.ToString(), "Type", true),
                    new Field("priority", "Critical|Normal|Low", r => ((PlanRecord)r).Priority.ToString(), "Priority", true),
                    new Field("progress", "Backlog|InProgress|Testing|Done", r => ((PlanRecord)r).Progress.ToString(), "Progress", true),
                    new Field("cost", "number", r => ((PlanRecord)r).Cost, "Cost", true),
                    new Field("notes", "text", r => ((PlanRecord)r).Notes, "Notes"),
                    new Field("dateCreated", "date", r => D(((PlanRecord)r).DateCreated)),
                    new Field("dateModified", "date", r => D(((PlanRecord)r).DateModified)),
                    new Field("extraFields", "extraFields", r => Extras(((PlanRecord)r).ExtraFields), "ExtraFields"),
                    new Field("files", "files", r => Files(((PlanRecord)r).Files), "Files"),
                },
                List = v => _plans.GetPlanRecordsByVehicleId(v),
                Find = id => _plans.GetPlanRecordById(id),
                Id = r => ((PlanRecord)r).Id,
                VehicleId = r => ((PlanRecord)r).VehicleId,
                Date = r => ((PlanRecord)r).DateModified,
                Input = typeof(PlanRecordExportModel),
                Add = (api, v, i) => api.AddPlanRecord(v, (PlanRecordExportModel)i),
                Update = (api, i) => api.UpdatePlanRecord((PlanRecordExportModel)i),
                Delete = (api, id) => api.DeletePlanRecord(id)
            },
            new Kind
            {
                Name = "supply",
                Section = ImportMode.SupplyRecord,
                Fields = new[]
                {
                    new Field("date", "date", r => D(((SupplyRecord)r).Date), "Date", true),
                    new Field("description", "text", r => ((SupplyRecord)r).Description, "Description", true),
                    new Field("partNumber", "text", r => ((SupplyRecord)r).PartNumber, "PartNumber"),
                    new Field("partSupplier", "text", r => ((SupplyRecord)r).PartSupplier, "PartSupplier"),
                    new Field("partQuantity", "number", r => ((SupplyRecord)r).Quantity, "PartQuantity", true),
                    new Field("cost", "number", r => ((SupplyRecord)r).Cost, "Cost", true),
                    new Field("notes", "text", r => ((SupplyRecord)r).Notes, "Notes"),
                }.Concat(Common<SupplyRecord>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _supplies.GetSupplyRecordsByVehicleId(v),
                Find = id => _supplies.GetSupplyRecordById(id),
                Id = r => ((SupplyRecord)r).Id,
                VehicleId = r => ((SupplyRecord)r).VehicleId,
                Date = r => ((SupplyRecord)r).Date,
                Tags = r => ((SupplyRecord)r).Tags,
                Input = typeof(SupplyRecordExportModel),
                Add = (api, v, i) => api.AddSupplyRecord(v, (SupplyRecordExportModel)i),
                Update = (api, i) => api.UpdateSupplyRecord((SupplyRecordExportModel)i),
                Delete = (api, id) => api.DeleteSupplyRecord(id)
            },
            new Kind
            {
                Name = "equipment",
                Section = ImportMode.EquipmentRecord,
                Fields = new[]
                {
                    new Field("description", "text", r => ((EquipmentRecord)r).Description, "Description", true),
                    new Field("isEquipped", "boolean", r => ((EquipmentRecord)r).IsEquipped, "IsEquipped", true),
                    new Field("notes", "text", r => ((EquipmentRecord)r).Notes, "Notes"),
                }.Concat(Common<EquipmentRecord>(r => r.Tags, r => r.ExtraFields, r => r.Files)).ToArray(),
                List = v => _equipment.GetEquipmentRecordsByVehicleId(v),
                Find = id => _equipment.GetEquipmentRecordById(id),
                Id = r => ((EquipmentRecord)r).Id,
                VehicleId = r => ((EquipmentRecord)r).VehicleId,
                Tags = r => ((EquipmentRecord)r).Tags,
                Input = typeof(EquipmentRecordExportModel),
                Add = (api, v, i) => api.AddEquipmentRecord(v, (EquipmentRecordExportModel)i),
                Update = (api, i) => api.UpdateEquipmentRecord((EquipmentRecordExportModel)i),
                Delete = (api, id) => api.DeleteEquipmentRecord(id)
            },
            // Upstream's API has no way to write an inspection, so neither has this one yet.
            new Kind
            {
                Name = "inspection",
                Section = ImportMode.InspectionRecord,
                Fields = new[]
                {
                    new Field("date", "date", r => D(((InspectionRecord)r).Date)),
                    new Field("odometer", "integer", r => ((InspectionRecord)r).Mileage),
                    new Field("description", "text", r => ((InspectionRecord)r).Description),
                    new Field("cost", "number", r => ((InspectionRecord)r).Cost),
                    new Field("failed", "boolean", r => ((InspectionRecord)r).Failed),
                    new Field("tags", "tags", r => ((InspectionRecord)r).Tags),
                    new Field("files", "files", r => Files(((InspectionRecord)r).Files)),
                },
                List = v => _inspections.GetInspectionRecordsByVehicleId(v),
                Find = id => _inspections.GetInspectionRecordById(id),
                Id = r => ((InspectionRecord)r).Id,
                VehicleId = r => ((InspectionRecord)r).VehicleId,
                Date = r => ((InspectionRecord)r).Date,
                Tags = r => ((InspectionRecord)r).Tags
            }
        };

        private Dictionary<int, Dictionary<string, object?>> FuelFigures(int vehicleId)
        {
            var config = _config.GetUserConfig(User);
            var vehicle = _vehicles.GetVehicleById(vehicleId);
            var rows = _gasHelper.GetGasRecordViewModels(_gas.GetGasRecordsByVehicleId(vehicleId), config.UseMPG, config.UseUKMPG, vehicle?.IsElectric ?? false);
            return rows.ToDictionary(x => x.Id, x => new Dictionary<string, object?>
            {
                ["fuelEconomy"] = x.MilesPerGallon > 0 ? x.MilesPerGallon : null,
                ["unitCost"] = x.CostPerGallon > 0 ? x.CostPerGallon : null,
                ["distance"] = x.DeltaMileage > 0 ? x.DeltaMileage : null
            });
        }

        private Dictionary<int, Dictionary<string, object?>> ReminderFigures(int vehicleId)
        {
            // The same figures, by the same code, as the web pages and /api/app/sync.
            var records = _vehicleLogic.GetVehicleRecords(vehicleId);
            var rows = _glovebox.GetDueItems(_reminders.GetReminderRecordsByVehicleId(vehicleId), _glovebox.GetLatestOdometer(records).Mileage,
                _glovebox.GetAverageDailyDistance(records), _config.GetUserConfig(User).Ntfy, DateTime.Now, nestGoals: false);
            return rows.ToDictionary(x => x.Id, x => new Dictionary<string, object?>
            {
                /* the service goal this reminder belongs to (0.9): null, or its id with the main reminder's id (0 for the main reminder itself) */
                ["goalId"] = x.GoalId,
                ["goalParentId"] = x.GoalId == null ? null : x.GoalParentId,
                ["urgency"] = x.Urgency.ToString(),
                ["status"] = GloveboxFormat.StatusClass(x),
                ["dueDays"] = x.HasDate ? x.DueDays : null,
                ["dueDistance"] = x.HasOdometer ? x.DueMileage : null,
                ["estimatedDays"] = x.EstimatedDays,
                ["progress"] = x.Progress.HasValue ? Math.Round(x.Progress.Value, 3) : null,
                ["headsUpMark"] = x.HeadsUpMark.HasValue ? Math.Round(x.HeadsUpMark.Value, 3) : null
            });
        }

        private static Dictionary<string, object?> Shape(Kind kind, object record, Dictionary<int, Dictionary<string, object?>>? computed)
        {
            var result = new Dictionary<string, object?> { ["id"] = kind.Id(record), ["vehicleId"] = kind.VehicleId(record) };
            foreach (var field in kind.Fields)
            {
                var value = field.Read(record);
                result[field.Name] = value == null && field.Type == "text" ? string.Empty : value;
            }
            if (computed != null && computed.TryGetValue(kind.Id(record), out var extra))
            {
                foreach (var pair in extra)
                {
                    result[pair.Key] = pair.Value;
                }
            }
            return result;
        }

        private IActionResult Fail(int status, string error)
        {
            Response.StatusCode = status;
            return Json(new { ok = false, error });
        }

        private bool TryKind(string name, out Kind kind)
        {
            kind = Kinds().FirstOrDefault(k => string.Equals(k.Name, name, StringComparison.OrdinalIgnoreCase))!;
            return kind != null;
        }

        // ---------------------------------------------------------------------------------------------
        // What this server offers
        // ---------------------------------------------------------------------------------------------

        /// <summary>The record kinds and their fields, the units and sections in use, and what this token may do.</summary>
        [HttpGet]
        [Route("/api/app/meta")]
        public IActionResult Meta()
        {
            var config = _config.GetUserConfig(User);
            var permissions = new List<string> { "View", "Edit", "Delete" };
            if (User.IsInRole("APIKeyAuth"))
            {
                string key = Request.Headers["x-api-key"].ToString() is { Length: > 0 } h ? h : Request.Query["apiKey"].ToString();
                permissions = _userLogic.GetAPIKeyPermissions(key).Select(p => p.ToString()).ToList();
            }
            var custom = _extraFields.GetExtraFields().ToDictionary(x => x.Id, x => x.ExtraFields);
            return Json(new
            {
                ok = true,
                glovebox = StaticHelper.GloveboxVersion,
                permissions,
                units = new
                {
                    fuelEconomy = config.UseMPG ? (config.UseUKMPG ? "mpg (UK)" : "mpg") : "l/100km",
                    currency = CultureInfo.CurrentCulture.NumberFormat.CurrencySymbol,
                    locale = CultureInfo.CurrentCulture.Name,
                    hideCosts = config.HideCostTracking
                },
                kinds = Kinds().Select(k => new
                {
                    name = k.Name,
                    section = k.Section.ToString(),
                    visible = config.VisibleTabs.Contains(k.Section),
                    writable = k.Input != null,
                    fields = k.Fields.Select(f => new { name = f.Name, type = f.Type, required = f.Required, readOnly = f.Write == null }),
                    customFields = Extras(custom.TryGetValue((int)k.Section, out var list) ? list : null)
                })
            }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // Records
        // ---------------------------------------------------------------------------------------------

        /// <summary>
        /// A car's records of one kind, newest first. Optional: from and to (dates), tag, limit and offset.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/records/{kindName}")]
        public IActionResult Records(int vehicleId, string kindName, string? from = null, string? to = null, string? tag = null, int limit = 0, int offset = 0)
        {
            if (!TryKind(kindName, out var kind))
            {
                return Fail(404, $"There is no record kind '{kindName}'. See /api/app/meta.");
            }
            var records = kind.List(vehicleId).ToList();
            if (TryDate(from, out var start))
            {
                records = records.Where(r => kind.Date(r) is { } d && d.Date >= start).ToList();
            }
            else if (!string.IsNullOrWhiteSpace(from))
            {
                return Fail(400, "from must be a date like 2026-12-01");
            }
            if (TryDate(to, out var end))
            {
                records = records.Where(r => kind.Date(r) is { } d && d.Date <= end).ToList();
            }
            else if (!string.IsNullOrWhiteSpace(to))
            {
                return Fail(400, "to must be a date like 2026-12-01");
            }
            if (!string.IsNullOrWhiteSpace(tag))
            {
                records = records.Where(r => kind.Tags(r).Contains(tag, StringComparer.OrdinalIgnoreCase)).ToList();
            }
            var computed = kind.Computed?.Invoke(vehicleId);
            var shaped = records
                .OrderByDescending(r => kind.Date(r) ?? DateTime.MinValue)
                .ThenByDescending(r => kind.Id(r))
                .Select(r => Shape(kind, r, computed)).ToList();
            int total = shaped.Count;
            if (offset > 0)
            {
                shaped = shaped.Skip(offset).ToList();
            }
            if (limit > 0)
            {
                shaped = shaped.Take(limit).ToList();
            }
            return Json(new { ok = true, kind = kind.Name, total, records = shaped }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/records/{kindName}/{id:int}")]
        public IActionResult Record(int vehicleId, string kindName, int id)
        {
            if (!TryKind(kindName, out var kind))
            {
                return Fail(404, $"There is no record kind '{kindName}'. See /api/app/meta.");
            }
            var record = Existing(kind, vehicleId, id);
            if (record == null)
            {
                return Fail(404, "This vehicle has no such record.");
            }
            return Json(new { ok = true, kind = kind.Name, record = Shape(kind, record, kind.Computed?.Invoke(vehicleId)) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/records/{kindName}")]
        public IActionResult AddRecord(int vehicleId, string kindName, [FromBody] JsonElement body)
        {
            if (!TryKind(kindName, out var kind))
            {
                return Fail(404, $"There is no record kind '{kindName}'. See /api/app/meta.");
            }
            if (kind.Input == null || kind.Add == null)
            {
                return Fail(405, $"{kind.Name} records can't be written through the API yet.");
            }
            if (_vehicles.GetVehicleById(vehicleId) is not { Id: > 0 })
            {
                return Fail(404, "There is no such vehicle.");
            }
            if (!TryInput(kind, body, null, out var input, out var error))
            {
                return Fail(400, error);
            }
            var before = kind.List(vehicleId).Select(kind.Id).ToHashSet();
            var outcome = Upstream(api => kind.Add(api, vehicleId, input!));
            if (!outcome.Success)
            {
                return Fail(outcome.Status, outcome.Message);
            }
            // Upstream answers with the new id for most kinds; where it doesn't, the new record is the one that wasn't there.
            int newId = outcome.RecordId ?? kind.List(vehicleId).Select(kind.Id).Where(x => !before.Contains(x)).DefaultIfEmpty(0).Max();
            var saved = newId > 0 ? kind.Find(newId) : null;
            Response.StatusCode = 201;
            return Json(new { ok = true, kind = kind.Name, record = saved == null ? null : Shape(kind, saved, kind.Computed?.Invoke(vehicleId)) }, Web);
        }

        /// <summary>Changes a record. Send only the fields that change; the rest keep their values.</summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPut]
        [Route("/api/app/vehicles/{vehicleId:int}/records/{kindName}/{id:int}")]
        public IActionResult UpdateRecord(int vehicleId, string kindName, int id, [FromBody] JsonElement body)
        {
            if (!TryKind(kindName, out var kind))
            {
                return Fail(404, $"There is no record kind '{kindName}'. See /api/app/meta.");
            }
            if (kind.Input == null || kind.Update == null)
            {
                return Fail(405, $"{kind.Name} records can't be written through the API yet.");
            }
            var existing = Existing(kind, vehicleId, id);
            if (existing == null)
            {
                return Fail(404, "This vehicle has no such record.");
            }
            if (!TryInput(kind, body, existing, out var input, out var error))
            {
                return Fail(400, error);
            }
            var outcome = Upstream(api => kind.Update(api, input!));
            if (!outcome.Success)
            {
                return Fail(outcome.Status, outcome.Message);
            }
            var saved = kind.Find(id);
            return Json(new { ok = true, kind = kind.Name, record = saved == null ? null : Shape(kind, saved, kind.Computed?.Invoke(vehicleId)) }, Web);
        }

        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Delete })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Delete })]
        [HttpDelete]
        [Route("/api/app/vehicles/{vehicleId:int}/records/{kindName}/{id:int}")]
        public IActionResult DeleteRecord(int vehicleId, string kindName, int id)
        {
            if (!TryKind(kindName, out var kind))
            {
                return Fail(404, $"There is no record kind '{kindName}'. See /api/app/meta.");
            }
            if (kind.Delete == null)
            {
                return Fail(405, $"{kind.Name} records can't be written through the API yet.");
            }
            if (Existing(kind, vehicleId, id) == null)
            {
                return Fail(404, "This vehicle has no such record.");
            }
            var outcome = Upstream(api => kind.Delete(api, id));
            return outcome.Success ? Json(new { ok = true }) : Fail(outcome.Status, outcome.Message);
        }

        /// <summary>
        /// Marks a repeating reminder as done: it moves on to its next interval, exactly as the web page's
        /// "Done" and "Log it" do. Send the date and odometer of the work that was just logged and a reminder
        /// that counts from when the work was done starts from there; without them it starts from when it was due.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/vehicles/{vehicleId:int}/reminders/{id:int}/done")]
        public IActionResult ReminderDone(int vehicleId, int id, [FromBody(EmptyBodyBehavior = Microsoft.AspNetCore.Mvc.ModelBinding.EmptyBodyBehavior.Allow)] JsonElement body)
        {
            TryKind("reminder", out var kind);
            if (Existing(kind, vehicleId, id) is not ReminderRecord reminder)
            {
                return Fail(404, "This vehicle has no such reminder.");
            }
            if (!reminder.IsRecurring)
            {
                return Fail(409, "This reminder doesn't repeat, so there is nothing to move on. Delete it when the work is done.");
            }
            DateTime? date = null;
            int? odometer = null;
            if (body.ValueKind == JsonValueKind.Object)
            {
                if (body.TryGetProperty("date", out var d) && d.ValueKind != JsonValueKind.Null)
                {
                    if (d.ValueKind != JsonValueKind.String || !TryDate(d.GetString(), out var parsed))
                    {
                        return Fail(400, "date must be a date like 2026-12-01.");
                    }
                    date = parsed;
                }
                if (body.TryGetProperty("odometer", out var o) && o.ValueKind != JsonValueKind.Null)
                {
                    if (o.ValueKind != JsonValueKind.Number || !o.TryGetDecimal(out var km) || km < 0 || km > int.MaxValue)
                    {
                        return Fail(400, "odometer isn't a valid integer.");
                    }
                    odometer = (int)Math.Round(km);
                }
            }
            // The web page's own code path (Controllers/Vehicle/ReminderController.cs), run as this request.
            var web = ActivatorUtilities.CreateInstance<VehicleController>(HttpContext.RequestServices);
            web.ControllerContext = ControllerContext;
            var answer = web.PushbackRecurringReminderRecordWithChecks(id, date, odometer);
            if (!answer.Success)
            {
                return Fail(answer.Message == "Access Denied" ? 403 : 400, string.IsNullOrWhiteSpace(answer.Message) ? "The reminder could not be moved on." : answer.Message);
            }
            var saved = kind.Find(id);
            return Json(new { ok = true, kind = kind.Name, record = saved == null ? null : Shape(kind, saved, kind.Computed?.Invoke(vehicleId)) }, Web);
        }

        private static object? Existing(Kind kind, int vehicleId, int id)
        {
            var record = id > 0 ? kind.Find(id) : null;
            return record != null && kind.Id(record) == id && kind.VehicleId(record) == vehicleId ? record : null;
        }

        private static bool TryDate(string? text, out DateTime date) =>
            DateTime.TryParseExact(text ?? string.Empty, IsoDate, CultureInfo.InvariantCulture, DateTimeStyles.None, out date);

        /// <summary>
        /// Turns the typed body into upstream's input model. Upstream parses numbers with the server's
        /// culture, so they are written that way here; the caller never has to know which culture that is.
        /// For a change, fields the body leaves out keep the record's current value.
        /// </summary>
        private static bool TryInput(Kind kind, JsonElement body, object? existing, out object? input, out string error)
        {
            input = null;
            error = string.Empty;
            if (body.ValueKind != JsonValueKind.Object)
            {
                error = "Send a JSON object.";
                return false;
            }
            var sent = new Dictionary<string, JsonElement>(StringComparer.OrdinalIgnoreCase);
            foreach (var property in body.EnumerateObject())
            {
                sent[property.Name] = property.Value;
            }
            var culture = CultureInfo.CurrentCulture;
            input = Activator.CreateInstance(kind.Input!)!;
            foreach (var field in kind.Fields.Where(f => f.Write != null))
            {
                var target = kind.Input!.GetProperty(field.Write!)!;
                bool given = sent.TryGetValue(field.Name, out var value) && value.ValueKind != JsonValueKind.Undefined;
                if (!given)
                {
                    if (existing == null)
                    {
                        if (field.Required)
                        {
                            error = $"{field.Name} is required.";
                            return false;
                        }
                        continue;
                    }
                    // keep what the record has: read it the way the API shows it, then write it like any other value
                    value = JsonSerializer.SerializeToElement(field.Read(existing), Web);
                }
                if (value.ValueKind == JsonValueKind.Null)
                {
                    if (field.Required)
                    {
                        error = $"{field.Name} is required.";
                        return false;
                    }
                    continue;
                }
                try
                {
                    switch (field.Type)
                    {
                        case "date":
                            if (value.ValueKind != JsonValueKind.String || !TryDate(value.GetString(), out _))
                            {
                                error = $"{field.Name} must be a date like 2026-12-01.";
                                return false;
                            }
                            target.SetValue(input, value.GetString());
                            break;
                        case "integer":
                            long whole = value.ValueKind == JsonValueKind.Number ? (long)Math.Round(value.GetDecimal()) : long.Parse(value.GetString() ?? "", CultureInfo.InvariantCulture);
                            target.SetValue(input, whole.ToString(culture));
                            break;
                        case "number":
                            decimal number = value.ValueKind == JsonValueKind.Number ? value.GetDecimal() : decimal.Parse(value.GetString() ?? "", NumberStyles.Number, CultureInfo.InvariantCulture);
                            target.SetValue(input, number.ToString(culture));
                            break;
                        case "boolean":
                            if (value.ValueKind != JsonValueKind.True && value.ValueKind != JsonValueKind.False)
                            {
                                error = $"{field.Name} must be true or false.";
                                return false;
                            }
                            target.SetValue(input, value.GetBoolean().ToString());
                            break;
                        case "tags":
                            var tags = value.ValueKind == JsonValueKind.Array
                                ? value.EnumerateArray().Select(x => x.GetString() ?? "")
                                : (value.GetString() ?? "").Split(' ');
                            target.SetValue(input, string.Join(' ', tags.Select(t => t.Trim().Replace(' ', '-')).Where(t => t.Length > 0).Distinct()));
                            break;
                        case "extraFields":
                            target.SetValue(input, value.EnumerateArray().Select(x => new ExtraField
                            {
                                Name = Text(x, "name"),
                                Value = Text(x, "value"),
                                IsRequired = x.TryGetProperty("required", out var req) && req.ValueKind == JsonValueKind.True,
                                FieldType = Enum.TryParse<ExtraFieldType>(Text(x, "type"), true, out var type) ? type : ExtraFieldType.Text
                            }).Where(x => x.Name.Length > 0).ToList());
                            break;
                        case "files":
                            var attached = value.EnumerateArray().Select(x => new UploadedFiles
                            {
                                Name = Text(x, "name"),
                                Location = Text(x, "url") is { Length: > 0 } url ? url : Text(x, "location")
                            }).Where(x => IsStoredFile(x.Location)).ToList();
                            // Links to other records aren't shown to callers, so they can't send them back: the record keeps its own.
                            attached.InsertRange(0, AppFiles.RecordLinks(existing));
                            target.SetValue(input, attached);
                            break;
                        default:
                            target.SetValue(input, value.ValueKind == JsonValueKind.String ? value.GetString() : value.ToString());
                            break;
                    }
                }
                catch (Exception ex) when (ex is FormatException || ex is InvalidOperationException || ex is OverflowException)
                {
                    error = $"{field.Name} isn't a valid {field.Type}.";
                    return false;
                }
            }
            if (existing != null)
            {
                kind.Input!.GetProperty("Id")!.SetValue(input, kind.Id(existing).ToString(CultureInfo.InvariantCulture));
            }
            return true;
        }

        private static string Text(JsonElement element, string name) =>
            element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() ?? "" : "";

        // An attachment is a file this server stored (uploaded through /api/app/files or the web page) or a web link; nothing else.
        private static bool IsStoredFile(string location) =>
            location.StartsWith("/documents/", StringComparison.Ordinal) || location.StartsWith("/images/", StringComparison.Ordinal) ||
            location.StartsWith("/temp/", StringComparison.Ordinal) ||
            location.StartsWith("https://", StringComparison.OrdinalIgnoreCase) || location.StartsWith("http://", StringComparison.OrdinalIgnoreCase);

        private sealed record Outcome(bool Success, string Message, int Status, int? RecordId);

        /// <summary>Runs one of upstream's API actions as this request and reads its answer.</summary>
        private Outcome Upstream(Func<APIController, IActionResult> call)
        {
            var api = ActivatorUtilities.CreateInstance<APIController>(HttpContext.RequestServices);
            api.ControllerContext = ControllerContext;
            Response.StatusCode = 200;
            var result = call(api);
            int status = Response.StatusCode;
            Response.StatusCode = 200;
            if (result is JsonResult { Value: OperationResponseBase answer })
            {
                int? recordId = null;
                var added = answer.AdditionalData?.GetType();
                if ((added?.GetProperty("recordId") ?? added?.GetProperty("vehicleId"))?.GetValue(answer.AdditionalData) is int id && id > 0)
                {
                    recordId = id;
                }
                if (answer.Success)
                {
                    return new Outcome(true, answer.Message, 200, recordId);
                }
                return new Outcome(false, answer.Message, status is >= 400 and < 600 ? status : 400, null);
            }
            return new Outcome(false, "The server didn't confirm the change.", status is >= 400 and < 600 ? status : 500, null);
        }

        // ---------------------------------------------------------------------------------------------
        // Vehicles
        // ---------------------------------------------------------------------------------------------

        private object ShapeVehicle(Vehicle v) => new
        {
            id = v.Id,
            year = v.Year,
            make = v.Make,
            model = v.Model,
            licensePlate = v.LicensePlate ?? string.Empty,
            vin = Vin.Of(v),
            identifier = string.IsNullOrWhiteSpace(v.VehicleIdentifier) ? "LicensePlate" : v.VehicleIdentifier,
            fuelType = v.IsElectric ? "Electric" : v.IsDiesel ? "Diesel" : "Gasoline",
            usesHours = v.UseHours,
            odometerOptional = v.OdometerOptional,
            purchaseDate = string.IsNullOrWhiteSpace(v.PurchaseDate) || !DateTime.TryParse(v.PurchaseDate, out var bought) ? null : D(bought),
            soldDate = string.IsNullOrWhiteSpace(v.SoldDate) || !DateTime.TryParse(v.SoldDate, out var sold) ? null : D(sold),
            image = string.IsNullOrWhiteSpace(v.ImageLocation) || v.ImageLocation.StartsWith("/defaults/") ? null : v.ImageLocation,
            tags = v.Tags,
            extraFields = Extras(v.ExtraFields),
            odometer = _vehicleLogic.GetMaxMileage(v.Id),
            canEdit = IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Edit),
            canDelete = IsRoot || _userLogic.UserCanEditVehicle(UserId, v.Id, HouseholdPermission.Delete)
        };

        /// <summary>Every vehicle this user can see, sold ones included (the sync call leaves those out).</summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [HttpGet]
        [Route("/api/app/vehicles")]
        public IActionResult Vehicles()
        {
            var vehicles = _vehicles.GetVehicles();
            if (!IsRoot)
            {
                vehicles = _userLogic.FilterUserVehicles(vehicles, UserId);
            }
            return Json(new { ok = true, vehicles = vehicles.OrderBy(x => x.Year).ThenBy(x => x.Make).Select(ShapeVehicle) }, Web);
        }

        /// <summary>
        /// A car at a glance: its odometer, how many records of each kind, what each kind has cost, and its fuel economy.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter))]
        [TypeFilter(typeof(CollaboratorFilter), Arguments = new object[] { false, true, HouseholdPermission.View })]
        [HttpGet]
        [Route("/api/app/vehicles/{vehicleId:int}/summary")]
        public IActionResult Summary(int vehicleId)
        {
            var vehicle = _vehicles.GetVehicleById(vehicleId);
            if (vehicle is not { Id: > 0 })
            {
                return Fail(404, "There is no such vehicle.");
            }
            var config = _config.GetUserConfig(User);
            var counts = new Dictionary<string, int>();
            var costs = new Dictionary<string, decimal>();
            DateTime? first = null, last = null;
            void Count(string name, IEnumerable<(DateTime? Date, decimal Cost)> rows, bool costed)
            {
                var list = rows.ToList();
                counts[name] = list.Count;
                if (costed)
                {
                    costs[name] = list.Sum(x => x.Cost);
                }
                foreach (var date in list.Where(x => x.Date.HasValue && x.Date.Value > DateTime.MinValue).Select(x => x.Date!.Value))
                {
                    first = first == null || date < first ? date : first;
                    last = last == null || date > last ? date : last;
                }
            }
            var fuel = _gas.GetGasRecordsByVehicleId(vehicleId);
            Count("service", _service.GetServiceRecordsByVehicleId(vehicleId).Select(x => ((DateTime?)x.Date, x.Cost)), true);
            Count("repair", _repairs.GetCollisionRecordsByVehicleId(vehicleId).Select(x => ((DateTime?)x.Date, x.Cost)), true);
            Count("upgrade", _upgrades.GetUpgradeRecordsByVehicleId(vehicleId).Select(x => ((DateTime?)x.Date, x.Cost)), true);
            Count("fuel", fuel.Select(x => ((DateTime?)x.Date, x.Cost)), true);
            Count("tax", _taxes.GetTaxRecordsByVehicleId(vehicleId).Select(x => ((DateTime?)x.Date, x.Cost)), true);
            Count("odometer", _odometer.GetOdometerRecordsByVehicleId(vehicleId).Select(x => ((DateTime?)x.Date, 0m)), false);
            Count("note", _notes.GetNotesByVehicleId(vehicleId).Select(_ => ((DateTime?)null, 0m)), false);
            Count("reminder", _reminders.GetReminderRecordsByVehicleId(vehicleId).Select(_ => ((DateTime?)null, 0m)), false);
            var rows = _gasHelper.GetGasRecordViewModels(fuel, config.UseMPG, config.UseUKMPG, vehicle.IsElectric);
            decimal.TryParse(_gasHelper.GetAverageGasMileage(rows, config.UseMPG), NumberStyles.Number, CultureInfo.CurrentCulture, out var average);
            return Json(new
            {
                ok = true,
                vehicle = ShapeVehicle(vehicle),
                firstRecord = first.HasValue ? D(first.Value) : null,
                lastRecord = last.HasValue ? D(last.Value) : null,
                counts,
                costs = config.HideCostTracking ? null : costs,
                totalCost = config.HideCostTracking ? (decimal?)null : costs.Values.Sum(),
                fuel = new
                {
                    volume = fuel.Sum(x => x.Gallons),
                    averageEconomy = average > 0 ? average : (decimal?)null,
                    unit = config.UseMPG ? (config.UseUKMPG ? "mpg (UK)" : "mpg") : "l/100km"
                }
            }, Web);
        }

        // ---------------------------------------------------------------------------------------------
        // Attachments
        // ---------------------------------------------------------------------------------------------

        /// <summary>
        /// Stores files (multipart form, field "documents") and answers with what to put in a record's
        /// "files" list. Stored the same way and with the same allowed extensions as the web page's uploads.
        /// </summary>
        [TypeFilter(typeof(APIKeyFilter), Arguments = new object[] { HouseholdPermission.Edit })]
        [HttpPost]
        [Route("/api/app/files")]
        public IActionResult Upload(List<IFormFile> documents)
        {
            if (documents == null || documents.Count == 0)
            {
                return Fail(400, "Send at least one file in the form field 'documents'.");
            }
            var api = ActivatorUtilities.CreateInstance<APIController>(HttpContext.RequestServices);
            api.ControllerContext = ControllerContext;
            Response.StatusCode = 200;
            var result = api.UploadDocument(documents);
            int status = Response.StatusCode;
            if (result is JsonResult { Value: List<UploadedFiles> stored })
            {
                Response.StatusCode = 201;
                return Json(new { ok = true, files = Files(stored) }, Web);
            }
            string message = result is JsonResult { Value: OperationResponseBase answer } ? answer.Message : "The files could not be stored.";
            return Fail(status is >= 400 and < 600 ? status : 400, message);
        }
    }
}
