using System.Text.Json;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Logic;
using CarCareTracker.Models;

namespace CarCareTracker.Helper
{
    /// <summary>
    /// Glovebox's own kinds of API key, told apart by their names so they stay ordinary upstream keys: a phone's
    /// token ("Glovebox app · Adam's Pixel"), a CANary device's key ("CANary · 2016 BMW 435i"), or any other key
    /// someone made for an integration. Switching back to LubeLogger keeps every one of them working.
    /// </summary>
    public static class AppTokens
    {
        public const string PhonePrefix = "Glovebox app · ";
        public const string CanaryPrefix = "CANary · ";
        /// <summary>How CANary keys were named before 0.8 (the web page's "Create a key for the device" and the 0.7.1 phone setup).</summary>
        public const string LegacyCanaryPrefix = "CANary vehicle ";

        public static readonly List<HouseholdPermission> PhonePermissions = new() { HouseholdPermission.View, HouseholdPermission.Edit };

        public enum Kind { Phone, Canary, Other }

        public static Kind KindOf(string? name)
        {
            name ??= string.Empty;
            if (name.StartsWith(PhonePrefix, StringComparison.Ordinal)) return Kind.Phone;
            if (name.StartsWith(CanaryPrefix, StringComparison.Ordinal) || name.StartsWith(LegacyCanaryPrefix, StringComparison.Ordinal)) return Kind.Canary;
            return Kind.Other;
        }

        /// <summary>The name without its prefix: "Adam's Pixel", "2016 BMW 435i".</summary>
        public static string DisplayName(string? name)
        {
            name ??= string.Empty;
            if (name.StartsWith(PhonePrefix, StringComparison.Ordinal)) return name[PhonePrefix.Length..];
            if (name.StartsWith(CanaryPrefix, StringComparison.Ordinal)) return name[CanaryPrefix.Length..];
            return name;
        }

        /// <summary>"Viewer", "Editor" or "Manager", the way the web page names a key's permissions.</summary>
        public static string Access(List<HouseholdPermission>? permissions)
        {
            permissions ??= new();
            if (permissions.Contains(HouseholdPermission.Delete)) return "Manager";
            if (permissions.Contains(HouseholdPermission.Edit)) return "Editor";
            return "Viewer";
        }

        /// <summary>Keeps a name printable and short enough for the key list.</summary>
        public static string Clean(string? name, string fallback, int max = 40)
        {
            string s = new string((name ?? string.Empty).Where(c => !char.IsControl(c)).ToArray()).Trim();
            if (s.Length == 0) s = fallback;
            return s.Length > max ? s[..max].Trim() : s;
        }

        /// <summary>
        /// Makes a key for <paramref name="userId"/> (-1 is the owner account) under a name that is unique among that
        /// user's keys ("name", "name (2)", ...). Returns the key itself, shown once, and its record; null if it
        /// couldn't be stored.
        /// </summary>
        public static (string Key, APIKey Record)? Create(IUserLogic userLogic, IApiKeyRecordDataAccess keys, int userId, string name, List<HouseholdPermission> permissions)
        {
            var existing = keys.GetAPIKeyRecordsByUserId(userId).Select(x => x.Name.ToLowerInvariant()).ToHashSet();
            string keyName = name;
            for (int n = 2; existing.Contains(keyName.ToLowerInvariant()) && n < 200; n++)
            {
                keyName = $"{name} ({n})";
            }
            var result = userLogic.CreateAPIKey(userId, keyName, permissions);
            if (!result.Success)
            {
                return null;
            }
            /* OperationResponse carries the key in an anonymous object */
            using var doc = JsonDocument.Parse(JsonSerializer.Serialize(result.AdditionalData));
            string? plain = doc.RootElement.TryGetProperty("apiKey", out var k) ? k.GetString() : null;
            if (string.IsNullOrEmpty(plain))
            {
                return null;
            }
            var record = keys.GetAPIKeyByKey(StaticHelper.GetHash(plain));
            return record.Id != default ? (plain, record) : null;
        }

        /// <summary>A phone's own token: View + Edit, named after the phone.</summary>
        public static (string Key, APIKey Record)? CreatePhoneToken(IUserLogic userLogic, IApiKeyRecordDataAccess keys, int userId, string? device)
            => Create(userLogic, keys, userId, PhonePrefix + Clean(device, "phone"), PhonePermissions);

        /// <summary>Every key on the server with its owner's id: the owner account's (-1) and each user's.</summary>
        public static List<APIKey> All(IApiKeyRecordDataAccess keys, IEnumerable<int> userIds)
        {
            var result = new List<APIKey>();
            foreach (int id in userIds.Append(-1).Distinct())
            {
                result.AddRange(keys.GetAPIKeyRecordsByUserId(id));
            }
            return result;
        }
    }
}
