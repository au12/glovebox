using CarCareTracker.External.Implementations;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Middleware;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.AspNetCore.StaticFiles;
using Microsoft.Extensions.FileProviders;
using System.Globalization;

//Glovebox: calendar dates read as the day that was entered, whatever zone the server is in today.
CarCareTracker.Helper.CalendarDateMapper.Install();

var builder = WebApplication.CreateBuilder(args);

//Additional JsonFile
builder.Configuration.AddJsonFile(StaticHelper.UserConfigPath, optional: true, reloadOnChange: true);
builder.Configuration.AddJsonFile(StaticHelper.ServerConfigPath, optional: true, reloadOnChange: true);
if (!string.IsNullOrWhiteSpace(builder.Configuration["LUBELOGGER_SECRETS_PATH"]))
{
    builder.Configuration.AddKeyPerFile(builder.Configuration["LUBELOGGER_SECRETS_PATH"] ?? string.Empty, optional: true);
}

if (!string.IsNullOrWhiteSpace(builder.Configuration["LUBELOGGER_LOCALE_OVERRIDE"]))
{
    var overrideCulture = new CultureInfo(builder.Configuration["LUBELOGGER_LOCALE_OVERRIDE"] ?? string.Empty);
    if (!string.IsNullOrWhiteSpace(builder.Configuration["LUBELOGGER_LOCALE_DT_OVERRIDE"]))
    {
        var overrideDTFormat = new CultureInfo(builder.Configuration["LUBELOGGER_LOCALE_DT_OVERRIDE"] ?? string.Empty);
        overrideCulture.DateTimeFormat = overrideDTFormat.DateTimeFormat;
    }
    CultureInfo.DefaultThreadCurrentCulture = overrideCulture;
    CultureInfo.DefaultThreadCurrentUICulture = overrideCulture;
}

//Glovebox: debug mode (off by default) and the newest warnings, for Admin > Help and diagnostics
var debugMode = new CarCareTracker.Diagnostics.DebugMode(Path.Combine(builder.Environment.ContentRootPath, "data"));
builder.Services.AddSingleton(debugMode);
builder.Services.AddSingleton<CarCareTracker.Diagnostics.DebugReport>();
builder.Logging.AddProvider(new CarCareTracker.Diagnostics.DebugLoggerProvider(debugMode));

//Print Messages
StaticHelper.InitMessage(builder.Configuration);
//Check Migration
StaticHelper.CheckMigration(builder.Environment.WebRootPath, builder.Environment.ContentRootPath);

// Add services to the container.
builder.Services.AddControllersWithViews();

//LiteDB is always injected even if user uses Postgres.
builder.Services.AddSingleton<ILiteDBHelper, LiteDBHelper>();

//data access method
if (!string.IsNullOrWhiteSpace(builder.Configuration["POSTGRES_CONNECTION"])){
    builder.Services.AddSingleton<IVehicleDataAccess, PGVehicleDataAccess>();
    builder.Services.AddSingleton<INoteDataAccess, PGNoteDataAccess>();
    builder.Services.AddSingleton<IServiceRecordDataAccess, PGServiceRecordDataAccess>();
    builder.Services.AddSingleton<IGasRecordDataAccess, PGGasRecordDataAccess>();
    builder.Services.AddSingleton<ICollisionRecordDataAccess, PGCollisionRecordDataAccess>();
    builder.Services.AddSingleton<ITaxRecordDataAccess, PGTaxRecordDataAccess>();
    builder.Services.AddSingleton<IReminderRecordDataAccess, PGReminderRecordDataAccess>();
    builder.Services.AddSingleton<IUpgradeRecordDataAccess, PGUpgradeRecordDataAccess>();
    builder.Services.AddSingleton<IOdometerRecordDataAccess, PGOdometerRecordDataAccess>();
    builder.Services.AddSingleton<ISupplyRecordDataAccess, PGSupplyRecordDataAccess>();
    builder.Services.AddSingleton<IPlanRecordDataAccess, PGPlanRecordDataAccess>();
    builder.Services.AddSingleton<IPlanRecordTemplateDataAccess, PGPlanRecordTemplateDataAccess>();
    builder.Services.AddSingleton<IUserConfigDataAccess, PGUserConfigDataAccess>();
    builder.Services.AddSingleton<IUserRecordDataAccess, PGUserRecordDataAccess>();
    builder.Services.AddSingleton<ITokenRecordDataAccess, PGTokenRecordDataAccess>();
    builder.Services.AddSingleton<IUserAccessDataAccess, PGUserAccessDataAccess>();
    builder.Services.AddSingleton<IExtraFieldDataAccess, PGExtraFieldDataAccess>();
    builder.Services.AddSingleton<IInspectionRecordDataAccess, PGInspectionRecordDataAccess>();
    builder.Services.AddSingleton<IInspectionRecordTemplateDataAccess, PGInspectionRecordTemplateDataAccess>();
    builder.Services.AddSingleton<IEquipmentRecordDataAccess, PGEquipmentRecordDataAccess>();
    builder.Services.AddSingleton<IUserHouseholdDataAccess, PGUserHouseholdDataAccess>();
    builder.Services.AddSingleton<IApiKeyRecordDataAccess, PGApiKeyRecordDataAccess>();
    builder.Services.AddSingleton<IDBHealthCheck, PGDBHealthCheck>();
}
else
{
    builder.Services.AddSingleton<IVehicleDataAccess, VehicleDataAccess>();
    builder.Services.AddSingleton<INoteDataAccess, NoteDataAccess>();
    builder.Services.AddSingleton<IServiceRecordDataAccess, ServiceRecordDataAccess>();
    builder.Services.AddSingleton<IGasRecordDataAccess, GasRecordDataAccess>();
    builder.Services.AddSingleton<ICollisionRecordDataAccess, CollisionRecordDataAccess>();
    builder.Services.AddSingleton<ITaxRecordDataAccess, TaxRecordDataAccess>();
    builder.Services.AddSingleton<IReminderRecordDataAccess, ReminderRecordDataAccess>();
    builder.Services.AddSingleton<IUpgradeRecordDataAccess, UpgradeRecordDataAccess>();
    builder.Services.AddSingleton<IOdometerRecordDataAccess, OdometerRecordDataAccess>();
    builder.Services.AddSingleton<ISupplyRecordDataAccess, SupplyRecordDataAccess>();
    builder.Services.AddSingleton<IPlanRecordDataAccess, PlanRecordDataAccess>();
    builder.Services.AddSingleton<IPlanRecordTemplateDataAccess, PlanRecordTemplateDataAccess>();
    builder.Services.AddSingleton<IUserConfigDataAccess, UserConfigDataAccess>();
    builder.Services.AddSingleton<IUserRecordDataAccess, UserRecordDataAccess>();
    builder.Services.AddSingleton<ITokenRecordDataAccess, TokenRecordDataAccess>();
    builder.Services.AddSingleton<IUserAccessDataAccess, UserAccessDataAccess>();
    builder.Services.AddSingleton<IExtraFieldDataAccess, ExtraFieldDataAccess>();
    builder.Services.AddSingleton<IInspectionRecordDataAccess, InspectionRecordDataAccess>();
    builder.Services.AddSingleton<IInspectionRecordTemplateDataAccess, InspectionRecordTemplateDataAccess>();
    builder.Services.AddSingleton<IEquipmentRecordDataAccess, EquipmentRecordDataAccess>();
    builder.Services.AddSingleton<IUserHouseholdDataAccess, UserHouseholdDataAccess>();
    builder.Services.AddSingleton<IApiKeyRecordDataAccess, ApiKeyRecordDataAccess>();
    builder.Services.AddSingleton<IDBHealthCheck, DBHealthCheck>();
}

//configure helpers
builder.Services.AddSingleton<IFileHelper, FileHelper>();
builder.Services.AddSingleton<IGasHelper, GasHelper>();
builder.Services.AddSingleton<IEquipmentHelper, EquipmentHelper>();
builder.Services.AddSingleton<IReminderHelper, ReminderHelper>();
builder.Services.AddSingleton<IReportHelper, ReportHelper>();
builder.Services.AddSingleton<IConfigHelper, ConfigHelper>();
builder.Services.AddSingleton<ITranslationHelper, TranslationHelper>();
builder.Services.AddSingleton<IMailHelper, MailHelper>();
builder.Services.AddSingleton<IGloveboxHelper, GloveboxHelper>();
//Glovebox: service goals (which reminders make one job; data/goals) and the shared list of service names (data/catalog)
builder.Services.AddSingleton(sp => new GoalStore(Path.Combine(builder.Environment.ContentRootPath, "data", "goals"), sp.GetRequiredService<ILogger<GoalStore>>()));
builder.Services.AddSingleton<IServiceCatalog>(sp => new ServiceCatalog(Path.Combine(builder.Environment.ContentRootPath, "data", "catalog"), sp.GetRequiredService<ILogger<ServiceCatalog>>()));

//configure logic
builder.Services.AddSingleton<ILoginLogic, LoginLogic>();
builder.Services.AddSingleton<IUserLogic, UserLogic>();
builder.Services.AddSingleton<IOdometerLogic, OdometerLogic>();
builder.Services.AddSingleton<IVehicleLogic, VehicleLogic>();
builder.Services.AddSingleton<INotificationLogic, NotificationLogic>();
//Glovebox: ntfy reminder notifications (always on; does nothing until a user enables ntfy in Settings)
builder.Services.AddSingleton<INtfyNotificationLogic, NtfyNotificationLogic>();
builder.Services.AddHostedService<NtfyNotificationService>();

//configure automated event logic
if (StaticHelper.CheckConfigBoolean(builder.Configuration, "LUBELOGGER_AUTO_EVENTS"))
{
    builder.Services.AddHostedService<AutomatedEventLogic>();
}

//configure signalr
builder.Services.AddSingleton<IEventLogic, EventLogic>();

//CANary: engine-health data uploaded by a device in the car
var canaryStore = new CarCareTracker.Canary.CanaryStore(Path.Combine(builder.Environment.ContentRootPath, "data", "canary"));
builder.Services.AddSingleton(canaryStore);
builder.Services.AddSingleton(new CarCareTracker.Canary.CanaryReportBuilder(canaryStore));
builder.Services.AddSingleton(new CarCareTracker.Canary.CanaryCodeBook(Path.Combine(builder.Environment.WebRootPath, "defaults", "canary_dtc.json")));
builder.Services.AddSingleton(new CarCareTracker.Canary.CanaryGuide(Path.Combine(builder.Environment.WebRootPath, "defaults", "canary_guide.json")));
builder.Services.AddSingleton(sp => new CarCareTracker.Canary.CanaryRecalls(Path.Combine(builder.Environment.ContentRootPath, "data", "canary"), sp.GetRequiredService<IHttpClientFactory>()));
builder.Services.AddSingleton<ICanaryLogic, CanaryLogic>();
//Glovebox: which car a CANary is in, by the VIN it reads, and what a VIN says about a car.
builder.Services.AddSingleton<CanaryRouter>();
builder.Services.AddSingleton<VinDecoder>();
//Glovebox: the keys CANary devices use, and when each API key was last used (both shown on the admin page).
builder.Services.AddSingleton<CanaryKeys>();
builder.Services.AddSingleton(sp => new CarCareTracker.Middleware.KeyActivity(Path.Combine(builder.Environment.ContentRootPath, "data"),
    sp.GetRequiredService<IApiKeyRecordDataAccess>(), sp.GetRequiredService<ILogger<CarCareTracker.Middleware.KeyActivity>>()));
builder.Services.AddHostedService<CanaryWorker>();
//Glovebox: per-vehicle indexes for PostgreSQL (LiteDB gets them when the file is opened).
builder.Services.AddHostedService<StorageStartup>();
builder.Services.AddSignalR();

//configure Auth
builder.Services.AddHttpClient();
builder.Services.AddDataProtection();
builder.Services.AddHttpContextAccessor();
builder.Services.AddAuthentication("AuthN").AddScheme<AuthenticationSchemeOptions, Authen>("AuthN", opts => { });
builder.Services.AddAuthorization(options =>
{
    options.DefaultPolicy = new AuthorizationPolicyBuilder().AddAuthenticationSchemes("AuthN").RequireAuthenticatedUser().Build();
});
//configure max file upload size
builder.Services.Configure<KestrelServerOptions>(options =>
{
    options.Limits.MaxRequestBodySize = int.MaxValue; // if don't set default value is: 30 MB
});
builder.Services.Configure<FormOptions>(options =>
{
    options.ValueLengthLimit = int.MaxValue;
    options.MultipartBodyLengthLimit = int.MaxValue; // if don't set default value is: 128 MB
    options.MultipartHeadersLengthLimit = int.MaxValue;
});

var app = builder.Build();

//Glovebox: with debug mode on, a line for every request.
app.UseMiddleware<CarCareTracker.Middleware.RequestTrace>();
//configure the HTTP request pipeline.
app.UseExceptionHandler("/Error");
app.UseStatusCodePagesWithReExecute("/Error/{0}");
//Glovebox: a database that can't be read is reported as such, never as an empty garage.
app.UseMiddleware<CarCareTracker.Middleware.DataStoreGuard>();

//static file security
//pdf.js ships ES modules, character maps and font programs that the default provider doesn't know about.
var staticContentTypes = new FileExtensionContentTypeProvider();
staticContentTypes.Mappings[".mjs"] = "text/javascript";
staticContentTypes.Mappings[".bcmap"] = "application/octet-stream";
staticContentTypes.Mappings[".pfb"] = "application/octet-stream";
staticContentTypes.Mappings[".webmanifest"] = "application/manifest+json";
app.UseStaticFiles(new StaticFileOptions { ContentTypeProvider = staticContentTypes });

//api middleware
app.UseWhen(
    ctx => ctx.Request.Path.StartsWithSegments("/api") && ctx.Request.ContentType == "application/json",
    ab => ab.UseMiddleware<BufferBody>()
);

app.UseRouting();
//Glovebox: notes when each API key was last used (Admin > Phones & keys).
app.UseMiddleware<CarCareTracker.Middleware.KeyActivityMiddleware>();

app.UseAuthorization();

app.MapControllerRoute(
    name: "default",
    pattern: "{controller=Home}/{action=Index}/{id?}");

//signalr
app.MapHub<EventHubLogic>("/api/ws");

app.Lifetime.ApplicationStopping.Register(debugMode.Dispose);
app.Run();
