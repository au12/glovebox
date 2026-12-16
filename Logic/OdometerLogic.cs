using CarCareTracker.External.Interfaces;
using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    public interface IOdometerLogic
    {
        int GetLastOdometerRecordMileage(int vehicleId, List<OdometerRecord> odometerRecords);
        bool AutoInsertOdometerRecord(OdometerRecord odometer);
        List<OdometerRecord> AutoConvertOdometerRecord(List<OdometerRecord> odometerRecords);
    }
    public class OdometerLogic: IOdometerLogic
    {
        private readonly IOdometerRecordDataAccess _odometerRecordDataAccess;
        private readonly IEquipmentRecordDataAccess _equipmentRecordDataAccess;
        private readonly ILogger<IOdometerLogic> _logger;
        public OdometerLogic(IOdometerRecordDataAccess odometerRecordDataAccess, IEquipmentRecordDataAccess equipmentRecordDataAccess, ILogger<IOdometerLogic> logger)
        {
            _odometerRecordDataAccess = odometerRecordDataAccess;
            _equipmentRecordDataAccess = equipmentRecordDataAccess;
            _logger = logger;
        }
        public int GetLastOdometerRecordMileage(int vehicleId, List<OdometerRecord> odometerRecords)
        {
            if (!odometerRecords.Any())
            {
                odometerRecords = _odometerRecordDataAccess.GetOdometerRecordsByVehicleId(vehicleId);
            }
            if (!odometerRecords.Any())
            {
                //no existing odometer records for this vehicle.
                return 0;
            }
            return odometerRecords.Max(x => x.Mileage);
        }
        public bool AutoInsertOdometerRecord(OdometerRecord odometer)
        {
            if (odometer.Mileage == default)
            {
                return false;
            }
            // Match AutoConvertOdometerRecord's chronological ordering, not the highest
            // reading in the vehicle's history. Existing identical readings precede the new one.
            var records = _odometerRecordDataAccess.GetOdometerRecordsByVehicleId(odometer.VehicleId)
                .OrderBy(x => x.Date).ThenBy(x => x.Mileage).ThenBy(x => x.Id).ToList();
            var successorIndex = records.FindIndex(x => x.Date > odometer.Date ||
                (x.Date == odometer.Date && x.Mileage > odometer.Mileage));
            if (successorIndex == -1)
            {
                successorIndex = records.Count;
            }
            var predecessor = successorIndex > 0 ? records[successorIndex - 1] : null;
            var successor = successorIndex < records.Count ? records[successorIndex] : null;
            odometer.InitialMileage = predecessor?.Mileage ?? odometer.Mileage;

            // Split a contiguous interval only. A different initial reading may represent
            // an intentional manual distance adjustment, which must not be overwritten.
            var updateSuccessor = successor != null &&
                successor.InitialMileage == (predecessor?.Mileage ?? successor.Mileage) &&
                successor.InitialMileage != odometer.Mileage;
            //add equipment
            var equipmentRecords = _equipmentRecordDataAccess.GetEquipmentRecordsByVehicleId(odometer.VehicleId);
            var equippedEquipment = equipmentRecords.Where(x => x.IsEquipped);
            if (equippedEquipment.Any())
            {
                odometer.EquipmentRecordId = equippedEquipment.Select(x => x.Id).ToList();
            }
            if (!_odometerRecordDataAccess.SaveOdometerRecordToVehicle(odometer))
            {
                return false;
            }
            if (updateSuccessor && successor != null)
            {
                successor.InitialMileage = odometer.Mileage;
                if (!_odometerRecordDataAccess.SaveOdometerRecordToVehicle(successor))
                {
                    _logger.LogError("Unable to update the following odometer record {RecordId} after inserting record {InsertedId}.",
                        successor.Id, odometer.Id);
                    return false;
                }
            }
            return true;
        }
        public List<OdometerRecord> AutoConvertOdometerRecord(List<OdometerRecord> odometerRecords)
        {
            //perform ordering
            odometerRecords = odometerRecords.OrderBy(x => x.Date).ThenBy(x => x.Mileage).ToList();
            int previousMileage = 0;
            for (int i = 0; i < odometerRecords.Count; i++)
            {
                var currentObject = odometerRecords[i];
                if (previousMileage == default)
                {
                    //first record
                    currentObject.InitialMileage = currentObject.Mileage;
                }
                else
                {
                    //subsequent records
                    currentObject.InitialMileage = previousMileage;
                }
                //save to db.
                _odometerRecordDataAccess.SaveOdometerRecordToVehicle(currentObject);
                previousMileage = currentObject.Mileage;
            }
            return odometerRecords;
        }
    }
}
