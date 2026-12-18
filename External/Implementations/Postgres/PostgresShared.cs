using System.Collections.Concurrent;
using Npgsql;

namespace CarCareTracker.External.Implementations
{
    /// <summary>
    /// Glovebox: one connection pool for the whole data layer. Upstream opens a pool per record type
    /// (23 of them), each of which keeps its own idle connections to the same database.
    /// </summary>
    public static class PostgresShared
    {
        private static readonly ConcurrentDictionary<string, NpgsqlDataSource> _sources = new();

        public static NpgsqlDataSource DataSource(IConfiguration config)
            => DataSource(config["POSTGRES_CONNECTION"] ?? string.Empty);

        public static NpgsqlDataSource DataSource(string connectionString)
            => _sources.GetOrAdd(connectionString ?? string.Empty, c => NpgsqlDataSource.Create(c));

        /// <summary>
        /// A write failed. Upstream answers false, and most callers never look: with the database down an
        /// "add" still reported success and the record was gone. So a failed write is an error, except for
        /// a row that already exists (a constraint), which upstream treats as "nothing to do".
        /// </summary>
        public static bool WriteFailed(string table, Exception ex)
        {
            if (ex is PostgresException pg && pg.SqlState.StartsWith("23"))
            {
                return false;
            }
            throw new CarCareTracker.Helper.DataStoreException(table, ex, write: true);
        }

        /// <summary>
        /// Tables the data layer filters by vehicle. Without an index every "records of this car" read
        /// walks the whole table. An index changes nothing about the rows, so LubeLogger reads them as before.
        /// </summary>
        public static int EnsureIndexes(NpgsqlDataSource dataSource, ILogger logger)
        {
            var tables = new List<string>();
            using (var find = dataSource.CreateCommand(
                "SELECT table_name FROM information_schema.columns WHERE table_schema = 'app' AND column_name = 'vehicleid' AND table_name <> 'useraccessrecords'"))
            using (var reader = find.ExecuteReader())
            {
                while (reader.Read())
                {
                    tables.Add(reader.GetString(0));
                }
            }
            var made = 0;
            foreach (var table in tables.Where(t => t.All(c => char.IsLetterOrDigit(c) || c == '_')))
            {
                try
                {
                    using var create = dataSource.CreateCommand($"CREATE INDEX IF NOT EXISTS ix_{table}_vehicleid ON app.{table} (vehicleId)");
                    create.ExecuteNonQuery();
                    made++;
                }
                catch (Exception ex)
                {
                    logger.LogWarning(ex, "Could not index app.{Table} by vehicle", table);
                }
            }
            return made;
        }
    }
}
