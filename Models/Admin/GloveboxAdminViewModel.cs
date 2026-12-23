namespace CarCareTracker.Models
{
    /// <summary>Everything Glovebox's admin page (/Admin) shows. Built by ServerAdminController.</summary>
    public class GloveboxAdminViewModel
    {
        public bool IsRoot { get; set; }
        public bool AuthEnabled { get; set; }
        public string CurrentUserName { get; set; } = string.Empty;
        public int CurrentUserId { get; set; }
        public List<AdminUser> Users { get; set; } = new();
        public List<AdminInvite> Invites { get; set; } = new();
        public List<AdminKey> Keys { get; set; } = new();
        /// <summary>Unix seconds since when key use is kept (<see cref="CarCareTracker.Middleware.KeyActivity.Since"/>).</summary>
        public long KeysSince { get; set; }
        public List<AdminDevice> Devices { get; set; } = new();
        public List<AdminVehicle> Vehicles { get; set; } = new();
        /// <summary>Cars CANary found that aren't in the garage yet.</summary>
        public List<AdminNewCar> NewCars { get; set; } = new();
        /// <summary>Cars someone said aren't theirs: the VIN (or the device, for a car without one).</summary>
        public List<AdminNotMine> NotMine { get; set; } = new();
        /// <summary>The phones that had CANary for a drive, and the driver's name for each.</summary>
        public List<AdminCarrier> Carriers { get; set; } = new();
        public bool CanaryEnabled { get; set; }
        /// <summary>The address in Glovebox's own settings (LUBELOGGER_DOMAIN in serverConfig.json); empty if not set there.</summary>
        public string ServerAddressSetting { get; set; } = string.Empty;
        /// <summary>The address phones and CANary get: the setting, the container's variable, or this page's own address.</summary>
        public string ServerAddress { get; set; } = string.Empty;
        /// <summary>"setting", "container" or "page".</summary>
        public string ServerAddressSource { get; set; } = "page";
        /// <summary>What's wrong with that address for a phone away from home, if anything.</summary>
        public string? ServerAddressProblem { get; set; }
        public bool EmailReady { get; set; }
        public string Database { get; set; } = "LiteDB";
        public string GloveboxVersion { get; set; } = string.Empty;
        public string LubeLoggerVersion { get; set; } = string.Empty;
        public string TimeZone { get; set; } = string.Empty;
        /// <summary>"invite" (people you add or invite), "open" (anyone may ask for an invite by email) or "closed" (only people you add).</summary>
        public string Registration { get; set; } = "invite";
        public bool OidcConfigured { get; set; }
        public string OidcName { get; set; } = string.Empty;
        public bool OidcOnly { get; set; }
        public int CookieDays { get; set; }
        public bool CustomWidgets { get; set; }
        public List<AdminNotice> Notices { get; set; } = new();
    }

    public class AdminUser
    {
        public int Id { get; set; }
        public string UserName { get; set; } = string.Empty;
        public string Email { get; set; } = string.Empty;
        public bool IsAdmin { get; set; }
        /// <summary>False for someone who signs in only through single sign-on.</summary>
        public bool HasPassword { get; set; }
        /// <summary>The cars given to them directly.</summary>
        public List<int> VehicleIds { get; set; } = new();
        /// <summary>The cars they can see, theirs and their household's.</summary>
        public int VisibleCount { get; set; }
        public int Phones { get; set; }
        /// <summary>Unix seconds: the last time one of their keys was used.</summary>
        public long? LastActive { get; set; }
        public bool IsYou { get; set; }
    }

    public class AdminInvite
    {
        public int Id { get; set; }
        public string Email { get; set; } = string.Empty;
        public string Code { get; set; } = string.Empty;
        public string Link { get; set; } = string.Empty;
        /// <summary>The email belongs to someone who already has an account: this is a password reset waiting to be used.</summary>
        public bool ForExistingUser { get; set; }
    }

    public class AdminKey
    {
        public int Id { get; set; }
        public int UserId { get; set; }
        public string Owner { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Display { get; set; } = string.Empty;
        /// <summary>"phone", "canary" or "other".</summary>
        public string Kind { get; set; } = "other";
        public string Access { get; set; } = "Viewer";
        public long? LastUsed { get; set; }
        /// <summary>When Glovebox made it, if it did (0.8 on).</summary>
        public long? MadeAt { get; set; }
        public int? VehicleId { get; set; }
        public string? VehicleName { get; set; }
        public bool CanRevoke { get; set; }
    }

    public class AdminNewCar
    {
        public string Name { get; set; } = string.Empty;
        public string Vin { get; set; } = string.Empty;
        public string DeviceName { get; set; } = string.Empty;
        public int Drives { get; set; }
        public long SeenAt { get; set; }
    }

    public class AdminNotMine
    {
        public string Key { get; set; } = string.Empty;
        public string Car { get; set; } = string.Empty;
        public string By { get; set; } = string.Empty;
        public long At { get; set; }
    }

    public class AdminCarrier
    {
        /// <summary>Its name towards CANary, different for every phone.</summary>
        public string Phone { get; set; } = string.Empty;
        /// <summary>What Glovebox lists it as.</summary>
        public string Shown { get; set; } = string.Empty;
        public string User { get; set; } = string.Empty;
        /// <summary>The name drives with it get.</summary>
        public string Driver { get; set; } = string.Empty;
        public long SeenAt { get; set; }
    }

    public class AdminDevice
    {
        /// <summary>The cars it has been in; null for an OBD dongle.</summary>
        public CanaryStaysViewModel? Stays { get; set; }
        public int VehicleId { get; set; }
        public string VehicleName { get; set; } = string.Empty;
        /// <summary>It was unplugged and hasn't read a VIN since.</summary>
        public bool Unsure { get; set; }
        public string DeviceName { get; set; } = string.Empty;
        /// <summary>An OBD dongle read by a phone app, rather than a CANary device.</summary>
        public bool OnPhone { get; set; }
        public string DongleId { get; set; } = string.Empty;
        public int? DongleMs { get; set; }
        public string Firmware { get; set; } = string.Empty;
        public string Vin { get; set; } = string.Empty;
        public long SeenAt { get; set; }
        public long FirstSeenAt { get; set; }
        public int Checkins { get; set; }
        public int PendingTrips { get; set; }
        /// <summary>The phone that brought its last check-in; empty when it came over Wi-Fi.</summary>
        public string SeenThrough { get; set; } = string.Empty;
        /// <summary>Unix seconds of when the last drive came in; 0 for none yet.</summary>
        public long LastDriveArrived { get; set; }
        public int Drives { get; set; }
        public long RawBytes { get; set; }
        public string? LinkCode { get; set; }
        public int? KeyId { get; set; }
        public string? KeyName { get; set; }
        public string? KeyOwner { get; set; }
        /// <summary>Where the key was made: the phone's name, or "web page".</summary>
        public string? KeyVia { get; set; }
        public long? KeyUsedAt { get; set; }
        public bool KeyInUse { get; set; }
        /// <summary>The device checks in without a key: fine without sign-in, broken with it.</summary>
        public bool Keyless { get; set; }
        /// <summary>A sentence about what needs doing, if anything.</summary>
        public string? Problem { get; set; }
    }

    public class AdminVehicle
    {
        public int Id { get; set; }
        public string Name { get; set; } = string.Empty;
        public bool HasDevice { get; set; }
        public bool Sold { get; set; }
    }

    public class AdminNotice
    {
        /// <summary>"bad", "warn" or "info".</summary>
        public string Level { get; set; } = "info";
        public string Text { get; set; } = string.Empty;
        /// <summary>The section of the admin page that fixes it.</summary>
        public string Section { get; set; } = string.Empty;
        public string Action { get; set; } = string.Empty;
    }
}
