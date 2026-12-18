using LiteDB;

namespace CarCareTracker.Helper
{
    /// <summary>
    /// Glovebox: indexes for the lookups the data layer makes on every page. Upstream stores records as
    /// documents and finds "the records of this car" by reading the whole collection. An index is kept
    /// inside the database file by LiteDB itself and changes nothing about the records, so LubeLogger
    /// opens the same file as before.
    /// </summary>
    public static class StorageTuning
    {
        public static readonly string[] VehicleCollections =
        {
            "collisionrecords", "equipmentrecords", "gasrecords", "inspectionrecords", "inspectionrecordtemplates",
            "notes", "odometerrecords", "planrecords", "planrecordtemplates", "reminderrecords", "servicerecords",
            "supplyrecords", "taxrecords", "upgraderecords"
        };

        public static void Apply(LiteDatabase db, ILogger? logger = null)
        {
            try
            {
                foreach (var name in VehicleCollections)
                {
                    db.GetCollection(name).EnsureIndex("VehicleId");
                }
                db.GetCollection("apikeyrecords").EnsureIndex("Key");
                db.GetCollection("apikeyrecords").EnsureIndex("UserId");
            }
            catch (Exception ex)
            {
                // An index is an optimisation; a read-only or damaged file must still open.
                logger?.LogWarning(ex, "Could not create the lookup indexes");
            }
        }
    }
}
