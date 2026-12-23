using CarCareTracker.Canary;

namespace CarCareTracker.Models
{
    /// <summary>Everything the CANary section of a vehicle page shows.</summary>
    public class CanaryViewModel
    {
        public Vehicle Vehicle { get; set; } = new();
        public CanaryDevice? Device { get; set; }
        public CanarySettings Settings { get; set; } = new();
        public CanaryWeek Week { get; set; } = new();
        public CanaryFormat Format { get; set; } = new(true);
        public CanaryCodeBook CodeBook { get; set; } = new(string.Empty);
        public CanaryGuide Guide { get; set; } = new(string.Empty);
        public CanaryClock Clock { get; set; } = new(0);
        /// <summary>Whether this server asks for a login, and so whether the device needs an API key.</summary>
        public bool AuthEnabled { get; set; }
        /// <summary>The address this page was opened with: what to type into the device.</summary>
        public string ServerUrl { get; set; } = string.Empty;
        public bool CanEdit { get; set; }
        public string OdometerUnit { get; set; } = "mi";
        public int TripCount { get; set; }
        public long RawBytes { get; set; }
        /// <summary>Drives whose time of day is unknown because the device had not yet learned the time.</summary>
        public int UndatedTrips { get; set; }
        /// <summary>The last recall check, if there was one.</summary>
        public CanaryRecallCheck? Recalls { get; set; }
        /// <summary>The key the device uses (or was last given), for people who can edit the vehicle.</summary>
        public CarCareTracker.Logic.CanaryIssuedKey? CurrentKey { get; set; }
        public CarCareTracker.Logic.CanaryKeyState? KeyState { get; set; }
        /// <summary>The CANary that is in this car now and the cars it has been in; null for an OBD dongle, which has no home.</summary>
        public CanaryStaysViewModel? Stays { get; set; }
    }

    /// <summary>One CANary and where it has been.</summary>
    public class CanaryStaysViewModel
    {
        public string Device { get; set; } = string.Empty;
        public CanaryDeviceHome Home { get; set; } = new();
        /// <summary>What the vehicles are called now.</summary>
        public Dictionary<int, string> Names { get; set; } = new();
    }

    /// <summary>One drive opened from the raw-data section.</summary>
    public class CanaryMileageRow
    {
        public string TripId { get; set; } = string.Empty;
        public DateTime When { get; set; }
        public int Minutes { get; set; }
        public double? OdoStart { get; set; }
        public double? OdoEnd { get; set; }
        public double Distance { get; set; }
        public string Purpose { get; set; } = string.Empty;
        /// <summary>Who drove or rode along: said for this drive, or from the phone that had CANary for it.</summary>
        public string Driver { get; set; } = string.Empty;
    }

    public class CanaryMileageViewModel
    {
        public static readonly string[] Purposes = { "business", "personal", "commute", "medical", "charity" };
        public CanaryViewModel Shell { get; set; } = new();
        public DateTime From { get; set; }
        public DateTime To { get; set; }
        public string Unit { get; set; } = "mi";
        public List<CanaryMileageRow> Rows { get; set; } = new();
        /// <summary>The names in use, offered when someone changes one.</summary>
        public List<string> Drivers { get; set; } = new();
        /// <summary>The phones that had CANary for one of these drives: their name towards CANary, what Glovebox lists them as, and the driver's name.</summary>
        public List<(string Phone, string Shown, string Driver)> Phones { get; set; } = new();
    }

    public class CanaryHandoffViewModel
    {
        public CanaryViewModel Shell { get; set; } = new();
        /// <summary>This week first, then up to three before it.</summary>
        public List<CanaryWeek> Weeks { get; set; } = new();
        public List<(DateTime When, string Note, string Trip)> Marks { get; set; } = new();
        public List<(DateTime Date, int Mileage, string Description, string Kind)> History { get; set; } = new();
    }

    public class CanaryTripViewModel
    {
        public int VehicleId { get; set; }
        public CanaryTrip Trip { get; set; } = new();
        public CanaryProfile? Profile { get; set; }
        public CanaryFormat Format { get; set; } = new(true);
        public CanaryCodeBook CodeBook { get; set; } = new(string.Empty);
        public CanaryGuide Guide { get; set; } = new(string.Empty);
        public DateTime When { get; set; }
        public bool HasRaw { get; set; }
        public bool CanEdit { get; set; }
        /// <summary>A service reset on the dash that this drive shows (the counter since the service back to near 0).</summary>
        public List<CanaryServiceReset> ServiceResets { get; set; } = new();
        public string Driver { get; set; } = string.Empty;
        public bool TimeKnown => Trip.Start > 0;
    }
}
