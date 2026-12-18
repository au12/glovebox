namespace CarCareTracker.Helper
{
    /// <summary>
    /// Glovebox: a read from or a write to the database failed. Upstream's PostgreSQL layer answers a failed read with
    /// an empty list, which is indistinguishable from "this car has no records" and makes an outage look
    /// like data loss. Reads throw this instead; <see cref="CarCareTracker.Middleware.DataStoreGuard"/>
    /// turns it into a plain "the database can't be reached" answer.
    /// </summary>
    public class DataStoreException : Exception
    {
        public string Table { get; }
        public bool Write { get; }
        public DataStoreException(string table, Exception inner, bool write = false)
            : base($"{(write ? "Writing" : "Reading")} {table} failed: {inner.Message}", inner)
        {
            Table = table;
            Write = write;
        }
    }
}
