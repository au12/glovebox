using CarCareTracker.External.Interfaces;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.Extensions.Logging.Abstractions;
using System.Text.Json;

static OdometerRecord Reading(int day, int mileage, int initial = 0, int vehicle = 1) =>
    new() { VehicleId = vehicle, Date = new DateTime(2024, 1, day), Mileage = mileage, InitialMileage = initial };

static void Check(bool condition, string message)
{
    if (!condition) throw new InvalidOperationException(message);
}

static OdometerLogic Logic(MemoryOdometers store) =>
    new(store, new MemoryEquipment(), NullLogger<IOdometerLogic>.Instance);

static void CheckChain(MemoryOdometers store, params int[] expected)
{
    var records = store.GetOdometerRecordsByVehicleId(1)
        .OrderBy(x => x.Date).ThenBy(x => x.Mileage).ThenBy(x => x.Id).ToList();
    Check(records.Select(x => x.Mileage).SequenceEqual(expected), "Recorded mileage or ordering changed");
    for (var i = 0; i < records.Count; i++)
        Check(records[i].InitialMileage == expected[Math.Max(0, i - 1)], $"Incorrect initial mileage at row {i}");
    Check(records.Sum(x => x.DistanceTraveled) == expected[^1] - expected[0], "Total distance does not reconcile");
}

// Backfill visits in arbitrary order, including a new earliest visit and a same-day visit.
var store = new MemoryOdometers();
var logic = Logic(store);
foreach (var reading in new[] { Reading(5, 1500), Reading(2, 1200), Reading(4, 1400),
    Reading(1, 1100), Reading(3, 1300), Reading(3, 1350), Reading(3, 1350), Reading(6, 1600) })
    Check(logic.AutoInsertOdometerRecord(reading), "Automatic insert failed");
CheckChain(store, 1100, 1200, 1300, 1350, 1350, 1400, 1500, 1600);

// Preserve an explicit initial mileage override on the following interval.
store = new MemoryOdometers();
store.SaveOdometerRecordToVehicle(Reading(1, 1000, 1000));
var adjusted = Reading(3, 1300, 1250);
adjusted.Notes = "Intentional distance adjustment";
adjusted.Tags.Add("manual");
adjusted.Files.Add(new UploadedFiles { Name = "receipt", Location = "documents/receipt.pdf" });
store.SaveOdometerRecordToVehicle(adjusted);
logic = Logic(store);
var inserted = Reading(2, 1100);
Check(logic.AutoInsertOdometerRecord(inserted), "Insert before adjusted record failed");
var savedAdjusted = store.GetOdometerRecordById(adjusted.Id);
Check(inserted.InitialMileage == 1000, "Backfill used a future reading");
Check(savedAdjusted.InitialMileage == 1250 && savedAdjusted.Notes == adjusted.Notes &&
    savedAdjusted.Tags.SequenceEqual(adjusted.Tags) && savedAdjusted.Files[0].Location == adjusted.Files[0].Location,
    "Manual adjustment or metadata was changed");

// A previous chronological reading is not necessarily the highest (e.g. an odometer replacement).
store = new MemoryOdometers();
store.SaveOdometerRecordToVehicle(Reading(1, 9000, 9000));
store.SaveOdometerRecordToVehicle(Reading(2, 200, 200));
logic = Logic(store);
inserted = Reading(3, 300);
Check(logic.AutoInsertOdometerRecord(inserted) && inserted.InitialMileage == 200 &&
    inserted.DistanceTraveled == 100, "Append used the previous maximum rather than previous date");

// Vehicle isolation and the existing skip-zero / equipped-equipment behavior.
store = new MemoryOdometers();
store.SaveOdometerRecordToVehicle(Reading(1, 90000, 90000, vehicle: 2));
logic = Logic(store);
inserted = Reading(2, 1000);
Check(logic.AutoInsertOdometerRecord(inserted) && inserted.InitialMileage == 1000, "Cross-vehicle reading used");
Check(inserted.EquipmentRecordId.SequenceEqual(new[] { 7 }), "Equipped equipment was not assigned");
Check(!logic.AutoInsertOdometerRecord(Reading(3, 0)) && store.GetOdometerRecordsByVehicleId(1).Count == 1,
    "Zero-mileage automatic insert was not skipped");
Check(store.GetOdometerRecordsByVehicleId(2).Single().Mileage == 90000, "Other vehicle was changed");

// When the original insert fails, the existing successor must remain untouched.
store = new MemoryOdometers();
store.SaveOdometerRecordToVehicle(Reading(1, 1000, 1000));
var following = Reading(3, 1300, 1000);
store.SaveOdometerRecordToVehicle(following);
store.FailNextSave = true;
logic = Logic(store);
Check(!logic.AutoInsertOdometerRecord(Reading(2, 1100)), "Failed insert was reported as success");
Check(store.GetOdometerRecordById(following.Id).InitialMileage == 1000 &&
    store.GetOdometerRecordsByVehicleId(1).Count == 2, "Successor changed after failed insert");

// Check that updating a contiguous successor preserves its metadata.
following.Notes = "Original visit";
following.EquipmentRecordId.Add(99);
store.SaveOdometerRecordToVehicle(following);
Check(logic.AutoInsertOdometerRecord(Reading(2, 1100)), "Insert into a contiguous interval failed");
CheckChain(store, 1000, 1100, 1300);
var savedFollowing = store.GetOdometerRecordById(following.Id);
Check(savedFollowing.Notes == following.Notes && savedFollowing.EquipmentRecordId.SequenceEqual(new[] { 99 }),
    "Successor metadata was changed");

Console.WriteLine("Odometer regression checks passed.");

sealed class MemoryOdometers : IOdometerRecordDataAccess
{
    private readonly Dictionary<int, OdometerRecord> records = new();
    private int nextId = 1;
    public bool FailNextSave { get; set; }
    private static OdometerRecord Copy(OdometerRecord value) =>
        JsonSerializer.Deserialize<OdometerRecord>(JsonSerializer.Serialize(value))!;

    public List<OdometerRecord> GetOdometerRecordsByVehicleId(int vehicleId) =>
        records.Values.Where(x => x.VehicleId == vehicleId).Select(Copy).ToList();
    public OdometerRecord GetOdometerRecordById(int id) => Copy(records[id]);
    public bool SaveOdometerRecordToVehicle(OdometerRecord record)
    {
        if (FailNextSave) { FailNextSave = false; return false; }
        if (record.Id == 0) record.Id = nextId++;
        records[record.Id] = Copy(record);
        return true;
    }
    public bool DeleteOdometerRecordById(int id) => records.Remove(id);
    public bool DeleteAllOdometerRecordsByVehicleId(int vehicleId)
    {
        foreach (var id in records.Values.Where(x => x.VehicleId == vehicleId).Select(x => x.Id).ToList())
            records.Remove(id);
        return true;
    }
}

sealed class MemoryEquipment : IEquipmentRecordDataAccess
{
    public List<EquipmentRecord> GetEquipmentRecordsByVehicleId(int vehicleId) =>
        new() { new EquipmentRecord { Id = 7, VehicleId = vehicleId, IsEquipped = true },
            new EquipmentRecord { Id = 8, VehicleId = vehicleId, IsEquipped = false } };
    public EquipmentRecord GetEquipmentRecordById(int serviceRecordId) => throw new NotSupportedException();
    public bool DeleteEquipmentRecordById(int equipmentRecordId) => throw new NotSupportedException();
    public bool SaveEquipmentRecordToVehicle(EquipmentRecord serviceRecord) => throw new NotSupportedException();
    public bool DeleteAllEquipmentRecordsByVehicleId(int vehicleId) => throw new NotSupportedException();
}
