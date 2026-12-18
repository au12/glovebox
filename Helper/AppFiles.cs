using CarCareTracker.Models;

namespace CarCareTracker.Helper
{
    /// <summary>
    /// A record's attachments as /api/app gives them to the phone apps and takes them back.
    ///
    /// LubeLogger keeps three different things in a record's Files list: a file the server stored
    /// (/documents/..., /images/...), a link to a web page (https://...), and a link to another record
    /// (::ServiceRecord:12, added when one record creates another). Before 0.7 the apps were given all three
    /// with a "/" in front, so a web link became an address that didn't exist, and a change through /api/app
    /// dropped everything that wasn't a stored file.
    /// </summary>
    public static class AppFiles
    {
        public static bool IsLink(string location) =>
            location.StartsWith("https://", StringComparison.OrdinalIgnoreCase) || location.StartsWith("http://", StringComparison.OrdinalIgnoreCase);

        /// <summary>A link to another record, e.g. the service record an odometer reading came from.</summary>
        public static bool IsRecordLink(string location) => location.StartsWith("::", StringComparison.Ordinal);

        /// <summary>The address the apps use: a stored file's path on this server, or the link itself.</summary>
        public static string Url(string location) =>
            IsLink(location) || location.StartsWith('/') ? location : "/" + location;

        /// <summary>
        /// The attachments an app can open: stored files and web links, each with what the web page's viewer
        /// would treat it as (image, pdf, video, audio, text, markdown, csv, link or other).
        /// </summary>
        public static List<object> List(List<UploadedFiles>? files, bool includePending = true) => (files ?? new List<UploadedFiles>())
            .Where(f => !string.IsNullOrWhiteSpace(f.Location) && !IsRecordLink(f.Location) && (includePending || !f.IsPending))
            .Select(f => (object)new
            {
                name = string.IsNullOrWhiteSpace(f.Name) ? Path.GetFileName(f.Location.Split('?')[0]) : f.Name,
                url = Url(f.Location),
                kind = GloveboxFormat.FileKind(Url(f.Location))
            }).ToList();

        /// <summary>The links to other records a record carries; the apps never see them, so a change must keep them.</summary>
        public static List<UploadedFiles> RecordLinks(object? record) =>
            record?.GetType().GetProperty("Files")?.GetValue(record) is List<UploadedFiles> files
                ? files.Where(f => !string.IsNullOrWhiteSpace(f.Location) && IsRecordLink(f.Location)).ToList()
                : new List<UploadedFiles>();
    }
}
