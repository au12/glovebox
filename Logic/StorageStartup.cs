using CarCareTracker.External.Implementations;
using CarCareTracker.External.Interfaces;

namespace CarCareTracker.Logic
{
    /// <summary>
    /// Glovebox: with PostgreSQL, creates the per-vehicle indexes once the tables exist. Runs beside
    /// start-up, never in its way, and keeps trying for a while if the database comes up after the app
    /// (containers often start in that order).
    /// </summary>
    public class StorageStartup : BackgroundService
    {
        private readonly IServiceProvider _services;
        private readonly IConfiguration _config;
        private readonly ILogger<StorageStartup> _logger;

        public StorageStartup(IServiceProvider services, IConfiguration config, ILogger<StorageStartup> logger)
        {
            _services = services;
            _config = config;
            _logger = logger;
        }

        protected override async Task ExecuteAsync(CancellationToken stoppingToken)
        {
            if (string.IsNullOrWhiteSpace(_config["POSTGRES_CONNECTION"]))
            {
                return; // LiteDB gets its indexes when the file is opened (StorageTuning).
            }
            await Task.Yield();
            for (var attempt = 0; attempt < 20 && !stoppingToken.IsCancellationRequested; attempt++)
            {
                try
                {
                    // Each data access class creates its table when it is first built; build them all.
                    foreach (var type in typeof(IVehicleDataAccess).Assembly.GetTypes()
                        .Where(t => t.IsInterface && t.Namespace == typeof(IVehicleDataAccess).Namespace))
                    {
                        _services.GetService(type);
                    }
                    var made = PostgresShared.EnsureIndexes(PostgresShared.DataSource(_config), _logger);
                    _logger.LogInformation("PostgreSQL: {Count} per-vehicle indexes in place", made);
                    return;
                }
                catch (OperationCanceledException)
                {
                    return;
                }
                catch (Exception ex)
                {
                    _logger.LogWarning("PostgreSQL isn't answering yet ({Message}); the indexes will be tried again", ex.Message);
                }
                try { await Task.Delay(TimeSpan.FromSeconds(30), stoppingToken); } catch (OperationCanceledException) { return; }
            }
        }
    }
}
