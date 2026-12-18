using LiteDB;

namespace CarCareTracker.Helper;

public interface ILiteDBHelper
{
    LiteDatabase GetLiteDB();
    void DisposeLiteDB();
}
public class LiteDBHelper: ILiteDBHelper
{
    public LiteDatabase? db { get; set; }
    public LiteDBHelper()
    {
        if (db == null)
        {
            db = Open();
        }
    }
    public LiteDatabase GetLiteDB()
    {
        if (db == null)
        {
            db = Open();
        }
        return db;
    }
    //Glovebox: every open (start-up, and after a backup or restore replaces the file) gets the lookup indexes.
    private static LiteDatabase Open()
    {
        var opened = new LiteDatabase(StaticHelper.DbName);
        StorageTuning.Apply(opened);
        return opened;
    }
    public void DisposeLiteDB()
    {
        if (db != null)
        {
            db.Dispose();
            db = null;
        }
    }
}
