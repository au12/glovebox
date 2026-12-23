// VINs, and which car a CANary's check-ins and drives go to (0.14).
//   dotnet run --project tools/cars-regression/CarsRegression.csproj -c Release
// The VIN CANary reads decides, never the phone that brings it. This plays a garage, a few people and a few devices
// against the router and the file store: a moved device, a new car, a car that gives no VIN, two phones at once, and
// senders from before 0.14.
using System.Globalization;
using System.Reflection;
using System.Text;
using System.Text.Json;
using CarCareTracker.Canary;
using CarCareTracker.External.Interfaces;
using CarCareTracker.Helper;
using CarCareTracker.Logic;
using CarCareTracker.Models;
using Microsoft.Extensions.Logging.Abstractions;

int failures = 0;
void Check(string name, bool ok, string detail = "")
{
    Console.WriteLine((ok ? "  ok    " : "  FAIL  ") + name + (!ok && detail.Length > 0 ? $"  ({detail})" : ""));
    if (!ok) failures++;
}

const string Tiguan = "3VV2B7AX5JM012345", Bmw = "WBA4B3C56GG123456", Accord = "1HGCM82633A004352", Tesla = "5YJ3E1EA7KF000316";

/* ───────── VINs ───────── */
Console.WriteLine("VINs");
Check("spaces, dashes and small letters are tidied", Vin.Clean(" 3vv2b7ax5-jm 012345 ") == Tiguan);
Check("the extra I of an import label's barcode goes", Vin.Clean("I" + Tiguan) == Tiguan);
Check("an older chassis number is kept as it is", Vin.Clean("113-857-204 5") == "1138572045" && !Vin.IsFull("1138572045"));
Check("17 characters without I, O and Q", Vin.IsFull(Tiguan) && Vin.IsFull(Bmw) && !Vin.IsFull("3VV2B7AX5JMO12345") && !Vin.IsFull(Tiguan[..16]) && !Vin.IsFull(null));
Check("a control unit's filler is no VIN", !Vin.IsFull("11111111111111111") && !Vin.IsFull("00000000000000000"));
Check("the check digit: right, wrong, and where there is none", Vin.CheckDigit("1M8GDM9AXKP042788") == true && Vin.CheckDigit(Tiguan) == true && Vin.CheckDigit("3VV2B7AX5JM012346") == false && Vin.CheckDigit(Bmw) == null);
Check("the maker", Vin.Maker(Tiguan) == "Volkswagen" && Vin.Maker(Bmw) == "BMW" && Vin.Maker("ZZZ2B7AX5JM012345") == null);
var today = new DateTime(2026, 12, 23);
Check("the year: the letter repeats every 30 years", Vin.Year(Tiguan, today) == 2018 && Vin.Year(Accord, today) == 2003 && Vin.Year(Bmw, today) == 2016 && Vin.Year("1M8GDM9AXKP042788", today) == 1989);
Check("a VIN fits a car unless maker or year say otherwise", Vin.Fits(Tiguan, 2018, "VW") && Vin.Fits(Tiguan, 2017, "Volkswagen") && Vin.Fits(Tiguan, 0, "") && !Vin.Fits(Tiguan, 2018, "BMW") && !Vin.Fits(Tiguan, 2012, "Volkswagen"));
var three = new[] { new Vehicle { Id = 1, Year = 2018, Make = "Volkswagen" }, new Vehicle { Id = 2, Year = 2016, Make = "BMW" }, new Vehicle { Id = 3, Year = 2021, Make = "VW" } };
Check("the one car it can be, by maker and year", Vin.Guess(Tiguan, three, v => (v.Year, v.Make))?.Id == 1 && Vin.Guess(Bmw, three, v => (v.Year, v.Make))?.Id == 2 && Vin.Guess(Accord, three, v => (v.Year, v.Make)) == null);
Check("never one of two", Vin.Guess(Tiguan, three.Append(new Vehicle { Id = 4, Year = 2018, Make = "Volkswagen" }), v => (v.Year, v.Make)) == null);
{
    var v = new Vehicle { ExtraFields = { new ExtraField { Name = "VIN #", Value = "3vv2b7ax5jm012345" } } };
    Check("a VIN kept in an extra field, LubeLogger's way, counts", Vin.Of(v) == Tiguan);
    Vin.Set(v, Bmw);
    Check("and is kept in step", v.Vin == Bmw && v.ExtraFields[0].Value == Bmw && Vin.Of(v) == Bmw);
}
{
    var bars = Vin.Barcode(Tiguan, out double width);
    Check("the label's barcode: five bars a character, start and stop with them", bars.Count == 5 * 19 && Math.Abs(width - (19 * 6 + 19 * 3 * 2.5 + 18)) < 1e-9 && bars[0].X == 0);
}
VinDetails Read(string file) => VinDecoder.Read(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "fixtures", file + ".json")))!;
{
    var vw = Read("3VV2B7AX5JM");
    Check("the lookup's answer, tidied", vw is { Year: 2018, Make: "Volkswagen", Model: "Tiguan", Fuel: "Gasoline", Body: "SUV", Trim: "" } && vw.Summary == "SUV, 2.0 L, 4 cylinders, all-wheel drive", vw.Summary);
    var b = Read("WBA4B3C50GG");
    Check("a BMW keeps its capitals and its trim", b is { Make: "BMW", Model: "435i", Trim: "xDrive GC", Body: "Sedan" });
    Check("an electric car, a diesel", Read("5YJ3E1EA7KF") is { Make: "Tesla", Model: "Model 3", Fuel: "Electric", Engine: "" } && Read("3C6UR5FL5KG") is { Make: "Ram", Model: "2500", Fuel: "Diesel" });
    Check("a car it hardly knows: maker and year", Read("WVWZZZAUZJW") is { Year: 2018, Make: "Volkswagen", Model: "" });
    Check("a list of trims is no trim", Read("JTDKARFU0G3") is { Model: "Prius", Trim: "" });
}

/* ───────── a garage to play with ───────── */
var world = new World();
CanaryCaller adam = new(1, false, "adam"), sam = new(2, false, "sam"), owner = new(-1, true, "admin"), stranger = new(9, false, "eve");
const string A = "canary-aaaaaa", B = "canary-bbbbbb";
int drive = 0;
string Drive(World w, CanaryCaller who, string device, string vin, int hint, double? odoKm, out CanaryRoute route, bool unsure = false, int storedAt = 0)
{
    string id = $"20261222T{++drive:000000}Z-{drive:x4}";
    var log = new StringBuilder($"#CNL 1\n#device {device}\n#fw 0.10.0\n#vin {(vin.Length > 0 ? vin : "-")}\n#profile generic-obd2 00000000\n#trip {id}\n#start 1795500000\n#sig 0 speed km/h fast Speed\n#sig 1 odometer km rare Odometer\n");
    for (int i = 0; i < 200; i++) log.Append(CultureInfo.InvariantCulture, $"{i * 1000} 0 {40 + i % 3}\n");
    if (odoKm is { } km) log.Append(CultureInfo.InvariantCulture, $"200000 1 {km}\n");
    log.Append($"!201000 end {{\"reason\":\"engine off\"{(unsure ? ",\"unsure\":true" : "")}}}\n");
    var bytes = Encoding.UTF8.GetBytes(log.ToString());
    /* the way the controller does it */
    var first = storedAt != 0 ? new CanaryRoute { VehicleId = storedAt } : w.Router.Find(who, device, unsure ? "?" : vin.Length > 0 ? vin : "-", unsure, hint, null, true);
    if (first.VehicleId == 0) { route = first; return id; }
    var r = w.Store.AppendChunk(first.VehicleId, id, 0, bytes.Length, CanaryStore.Crc32(bytes), bytes, 0);
    if (r.Trip == null) throw new Exception("the drive didn't arrive: " + r.Error);
    route = w.Router.Find(who, r.Trip.Device, r.Trip.Vin, r.Trip.Unsure, hint, r.Trip.OdoStartKm, true);
    if (route.VehicleId != 0 && route.VehicleId != first.VehicleId) w.Store.MoveTrip(first.VehicleId, route.VehicleId, id);
    if (route.VehicleId == 0) route = first;
    return id;
}
long clock = DateTimeOffset.UtcNow.ToUnixTimeSeconds() - 86400;
CanaryRoute CheckIn(World w, CanaryCaller who, string device, string vin, int hint = 0, bool unsure = false, double? odo = null, long at = 0)
{
    clock += 600;
    if (at == 0) at = clock;
    var route = w.Router.Find(who, device, vin, unsure, hint, odo, false);
    w.Router.CheckedIn(route, device, vin, unsure, "CANary", "0.10.0", who, at);
    if (route.VehicleId == 0) return route;
    using var doc = JsonDocument.Parse(JsonSerializer.Serialize(new { device, name = "CANary", fw = "0.10.0", vin, unsure, odometer_km = odo ?? 0 }));
    w.Logic.Checkin(route.VehicleId, doc.RootElement, new System.Security.Claims.ClaimsPrincipal(), who.UserId, "phone", at);
    return route;
}

Console.WriteLine("Coming from 0.13");
{
    var w = new World();
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC123");
    w.Add(2, 2016, "BMW", "435i xDrive Gran Coupe", "XYZ789");
    w.Store.SetEnabled(true);
    w.Store.SaveDevice(1, new CanaryDevice { Device = A, HomeVin = Tiguan, Vin = Tiguan, SeenAt = clock, FirstSeenAt = clock - 9 * 86400 });
    w.Store.SaveDevice(2, new CanaryDevice { Device = "phone-1234", Vin = Bmw, SeenAt = clock });
    w.Router.Prepare();
    Check("the VIN a CANary read is saved to its car", w.Vin(1) == Tiguan && w.Vin(2) == Bmw);
    var home = w.Store.Cars.Home(A);
    Check("the device is known to be in it, since the first time", home is { VehicleId: 1, Vin: Tiguan } && home.Stays.Count == 1 && home.Stays[0].From == clock - 9 * 86400);
    Check("a phone with a dongle has no home", w.Store.Cars.Home("phone-1234") == null);
}

Console.WriteLine("The first time in a car");
{
    var w = world;
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC123", Tiguan, adam, sam);
    w.Add(2, 2016, "BMW", "435i xDrive Gran Coupe", "XYZ789", "", adam, sam);
    w.Store.SetEnabled(true);
    Check("a check-in before the car said anything goes nowhere", CheckIn(w, adam, A, "") is { VehicleId: 0, How: CanaryRoute.Unknown });
    Check("the car with that VIN", CheckIn(w, adam, A, Tiguan) is { VehicleId: 1, How: CanaryRoute.ByVin });
    var guessed = CheckIn(w, sam, B, Bmw);
    Check("the only BMW of that year, which had no VIN: it has now", guessed is { VehicleId: 2, How: CanaryRoute.Guess } && w.Vin(2) == Bmw);
    Check("the phone that brings it doesn't matter, nor what it believes", CheckIn(w, sam, A, Tiguan, hint: 2).VehicleId == 1 && CheckIn(w, adam, B, Bmw, hint: 1).VehicleId == 2);
    Check("both devices are where they are", w.Store.Cars.DeviceIn(1)?.Key == A && w.Store.Cars.DeviceIn(2)?.Key == B);
    Drive(w, sam, B, Bmw, 1, 140000, out var to);
    Check("a drive goes to the car it was recorded in", to.VehicleId == 2 && w.Store.TripsSnapshot(2).Count == 1 && w.Store.TripsSnapshot(1).Count == 0);
}

Console.WriteLine("Moved to another car in the garage");
{
    var w = world;
    w.Alerts.Clear();
    var r = CheckIn(w, adam, A, Bmw);
    Check("the VIN decides, and the device is there now", r is { VehicleId: 2, How: CanaryRoute.ByVin } && w.Store.Cars.Home(A)!.VehicleId == 2);
    Check("the move is noted with where it came from", r.Left is { VehicleId: 1 } && w.Store.Cars.Home(A)!.Stays is { Count: 2 } stays && stays[0].VehicleId == 2 && stays[1].To > 0);
    Check("the car it left knows", w.Store.GetDevice(1) is { LeftAt: > 0, LeftTo: "2016 BMW 435i xDrive Gran Coupe" });
    w.Settle();
    Check("and people are told, once", w.Alerts.Count == 1 && w.Alerts[0].Contains("CANary moved to the 2016 BMW 435i"), string.Join(" | ", w.Alerts));
    CheckIn(w, adam, A, Bmw);
    w.Settle();
    Check("not again with the next check-in", w.Alerts.Count == 1);
    Drive(w, adam, A, Tiguan, 2, 166000, out var late);
    Check("a drive from before the move still goes to the Tiguan", late.VehicleId == 1 && w.Store.TripsSnapshot(1).Count == 1);
    Check("and doesn't move the device back", w.Store.Cars.Home(A)!.VehicleId == 2);
    CheckIn(w, sam, A, Tiguan, at: clock - 7200);
    Check("nor does a check-in a phone brings hours late", w.Store.Cars.Home(A)!.VehicleId == 2 && w.Store.GetDevice(1)!.LeftAt > 0);
    CheckIn(w, sam, A, Tiguan);
    Check("back in the Tiguan: it is there again", w.Store.Cars.Home(A)!.VehicleId == 1 && w.Store.GetDevice(1)!.Here && w.Store.GetDevice(2)!.Device == A && w.Store.GetDevice(2)!.LeftAt > 0);
}

Console.WriteLine("Senders from before 0.14, which name a car themselves");
{
    var w = world;
    string id = Drive(w, adam, A, Bmw, 1, null, out var to, storedAt: 1);
    Check("a drive that came for the wrong car is put on the right one, not thrown away", to.VehicleId == 2 && w.Store.GetTrip(2, id) != null && w.Store.GetTrip(1, id) == null && w.Store.HasRaw(2, id) && !w.Store.HasRaw(1, id));
    Check("and is found there when someone asks for it again", w.Store.CarOfTrip(id, 1) == 2);
    w.Store.WriteState(2, CanaryStore.PurposesFile, new Dictionary<string, string> { [id] = "business" });
    w.Store.MoveTrip(2, 1, id);
    Check("what was noted about a drive goes with it", w.Store.ReadState<Dictionary<string, string>>(1, CanaryStore.PurposesFile)?[id] == "business" && w.Store.ReadState<Dictionary<string, string>>(2, CanaryStore.PurposesFile)!.Count == 0);
    w.Store.MoveTrip(1, 2, id);
}

Console.WriteLine("A car that isn't in the garage");
{
    var w = world;
    w.Alerts.Clear();
    var r = CheckIn(w, sam, B, Tesla, hint: 2, odo: 50000);
    Check("it is kept apart, not put on the car the phone believes in", r is { VehicleId: < 0, How: CanaryRoute.New } && r.NewCar is { Vin: Tesla, Make: "Tesla", Year: 2019 });
    Drive(w, sam, B, Tesla, 2, 50001, out var to);
    Check("its drives too", to.VehicleId == r.VehicleId && w.Store.TripsSnapshot(r.VehicleId).Count == 1);
    Check("the same car again is the same new car", CheckIn(w, sam, B, Tesla).VehicleId == r.VehicleId);
    Check("whoever brought it is asked, and the owner; nobody else", w.Router.NewCars(sam).Count == 1 && w.Router.NewCars(owner).Count == 1 && w.Router.NewCars(adam).Count == 0 && w.Router.NewCars(stranger).Count == 0);
    Check("someone who only knows the device's name learns nothing of the car", CheckIn(w, stranger, B, "") is { VehicleId: 0, NewCar: null } && CheckIn(w, sam, B, "").VehicleId == r.VehicleId);
    w.Settle();
    Check("people who follow the car it left are told", w.Alerts.Count == 1 && w.Alerts[0].Contains("isn't in your garage"), string.Join(" | ", w.Alerts));
    CheckIn(w, adam, B, Tesla);
    Check("the other phone brings something of it as well: asked too", w.Router.NewCars(adam).Count == 1);
    w.Add(3, 2019, "Tesla", "Model 3", "EV1", "", sam);
    int drives = w.Router.Claim(r.VehicleId, 3, "sam");
    Check("added: it has the VIN, the drives and the device", drives == 1 && w.Vin(3) == Tesla && w.Store.TripsSnapshot(3).Count == 1 && w.Store.Cars.Home(B)!.VehicleId == 3 && w.Store.GetDevice(3)!.Device == B);
    Check("nothing is left of the new car", w.Store.NewCars().Count == 0 && w.Router.NewCars(owner).Count == 0 && w.Store.Cars.Home(B)!.Stays.All(s => s.VehicleId >= 0));
    w.Logic.Joined(3, new System.Security.Claims.ClaimsPrincipal(), 2);
    Check("its odometer counts from then on", w.Odometer.GetValueOrDefault(3) == 31068, w.Odometer.GetValueOrDefault(3).ToString());
    int next = CheckIn(w, sam, B, Accord).VehicleId;
    Check("the next new car gets a number of its own", next < r.VehicleId);
    w.Add(4, 2003, "Honda", "Accord", "OLD", Accord, sam);
    Check("someone adds it by hand, with its VIN: the drives join it by themselves", w.Router.NewCars(sam).Count == 0 && w.Store.NewCars().Count == 0 && w.Store.Cars.Home(B)!.VehicleId == 4);
}

Console.WriteLine("Not my car");
{
    var w = world;
    const string rental = "KM8J3CA46JU000001";
    var r = CheckIn(w, adam, A, rental);
    Drive(w, adam, A, rental, 0, null, out _);
    w.Router.NotMine(r.VehicleId, "adam");
    Check("what was kept of it goes", w.Store.NewCars().Count == 0);
    Check("and nothing more is kept", CheckIn(w, adam, A, rental) is { VehicleId: 0, How: CanaryRoute.NotMine });
    Drive(w, adam, A, rental, 1, null, out var to);
    Check("nor put on another car", to.How == CanaryRoute.NotMine);
    w.Store.Cars.SetNotMine(rental, null, "");
    Check("until someone takes it back", CheckIn(w, adam, A, rental).How == CanaryRoute.New);
    w.Router.NotMine(w.Store.NewCars()[0], "adam");
    CheckIn(w, adam, A, Tiguan);
    Check("the device goes on in its own car", w.Store.Cars.Home(A)!.VehicleId == 1);
}

Console.WriteLine("Someone else's car on the same server");
{
    var w = world;
    w.Add(5, 2020, "Audi", "Q5", "EVE", "WA1BNAFY5L2000001", stranger);
    Check("it is refused, not offered as a new car", CheckIn(w, adam, A, "WA1BNAFY5L2000001") is { VehicleId: 0, How: CanaryRoute.Denied } && w.Store.NewCars().Count == 0);
}

Console.WriteLine("Fleets: several cars alike");
{
    var w = new World();
    w.Store.SetEnabled(true);
    string[] vans = { "1FTFW1E50MFA00001", "1FTFW1E52MFA00002", "1FTFW1E54MFA00003" };
    for (int i = 0; i < 3; i++) w.Add(i + 1, 2021, "Ford", "F-150", $"VAN{i + 1}", "", adam);
    var r = CheckIn(w, adam, A, vans[0]);
    Check("three alike and none has a VIN: asked, never guessed", r.How == CanaryRoute.New);
    w.Router.Claim(r.VehicleId, 2, "adam");
    Check("the answer is remembered as its VIN", w.Vin(2) == vans[0] && CheckIn(w, sam with { UserId = 1 }, A, vans[0]).VehicleId == 2);
    CheckIn(w, adam, B, vans[1], hint: 3);
    Check("set up for one of them: that one gets the VIN", w.Vin(3) == vans[1]);
    Check("the last one without a VIN is the last one", CheckIn(w, adam, "canary-cccccc", vans[2]) is { VehicleId: 1, How: CanaryRoute.Guess } && w.Vin(1) == vans[2]);
    for (int i = 0; i < 6; i++) CheckIn(w, adam, A, vans[i % 3]);
    Check("one device through the whole fleet, each time in the right van", w.Store.Cars.Home(A)!.VehicleId == 1 && w.Store.Cars.Home(A)!.Stays.Count == 6, w.Store.Cars.Home(A)!.Stays.Count.ToString());
}

Console.WriteLine("A VIN someone mistyped, and one that isn't the car's");
{
    var w = new World();
    w.Store.SetEnabled(true);
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC", "3VV2B7AX5JM012354", adam);
    var r = CheckIn(w, adam, A, Tiguan);
    Check("two characters swapped: asked, and told which car it probably is", r.How == CanaryRoute.New && w.Store.Cars.NewCar(r.VehicleId)!.Near == 1);
    w.Router.Claim(r.VehicleId, 1, "adam");
    Check("yes, that one: the VIN is put right", w.Vin(1) == Tiguan);
    w.Add(2, 2016, "BMW", "435i", "XYZ", Bmw, adam);
    const string donor = "WBA3B3C51DF000009";
    r = CheckIn(w, adam, B, donor);
    w.Router.Claim(r.VehicleId, 2, "adam");
    Check("an engine computer from another car: the BMW keeps its own VIN, and is recognised all the same", w.Vin(2) == Bmw && CheckIn(w, adam, B, donor) is { VehicleId: 2, How: CanaryRoute.Claimed });
}

Console.WriteLine("Cars that give no VIN");
{
    var w = new World();
    w.Store.SetEnabled(true);
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC", Tiguan, adam);
    w.Add(2, 1998, "Toyota", "Tacoma", "OLD", "", adam);
    w.Odometer[1] = 103000; w.Odometer[2] = 210000;
    w.Store.SaveSettings(1, new CanarySettings { OdometerUnit = "mi" });
    w.Store.SaveSettings(2, new CanarySettings { OdometerUnit = "mi" });
    CheckIn(w, adam, A, Tiguan);
    var r = CheckIn(w, adam, A, "", unsure: true);
    Check("unplugged, nothing read yet: still counted as in the Tiguan, but not sure", r is { VehicleId: 1, How: CanaryRoute.Unsure } && w.Store.Cars.Home(A) is { VehicleId: 1, Unsure: true } && w.Store.GetDevice(1) is { Unsure: true, Vin: Tiguan });
    Drive(w, adam, A, "", 0, 166000, out var same, unsure: true);
    Check("a drive whose odometer fits is the Tiguan's", same.VehicleId == 1);
    string id = Drive(w, adam, A, "", 0, 338500, out var other, unsure: true);
    Check("one whose odometer doesn't is another car's: asked", other.How == CanaryRoute.New && w.Store.GetTrip(1, id) == null && w.Store.TripsSnapshot(other.VehicleId).Count == 1);
    w.Router.Assign(A, 2, adam);
    Check("it is the pickup", w.Store.Cars.Home(A)!.VehicleId == 2);
    w.Router.Claim(other.VehicleId, 2, "adam");
    Check("the drive joins it", w.Store.GetTrip(2, id) != null && w.Vin(2) == "");
    CheckIn(w, adam, A, "");
    Drive(w, adam, A, "", 0, 338600, out var stays);
    Check("from then on it stays there", stays is { VehicleId: 2, How: CanaryRoute.Stayed });
    Check("until a VIN is read again", CheckIn(w, adam, A, Tiguan).VehicleId == 1);
    var lone = new World();
    lone.Store.SetEnabled(true);
    lone.Add(1, 1998, "Toyota", "Tacoma", "OLD", "", adam);
    Drive(lone, adam, A, "", 0, null, out var only);
    Check("the only car there is", only.VehicleId == 1 && lone.Store.Cars.Home(A) is { VehicleId: 1, Stays: [{ How: CanaryRoute.Only }] });
    Check("and its check-ins go there from then on", CheckIn(lone, adam, A, "") is { VehicleId: 1, How: CanaryRoute.Stayed });
}

Console.WriteLine("A first car that gives no VIN, with several in the garage");
{
    var w = new World();
    w.Store.SetEnabled(true);
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC", Tiguan, adam);
    w.Add(2, 1998, "Toyota", "Tacoma", "OLD", "", adam);
    w.Add(3, 2004, "Volvo", "V70", "WAG", "", adam);
    Check("a check-in alone may only be early: nothing is asked yet", CheckIn(w, adam, A, "") is { VehicleId: 0, How: CanaryRoute.Unknown } && w.Router.NewCars(adam).Count == 0 && w.Store.Cars.Home(A) is { VehicleId: 0, Fw: "0.10.0" });
    string id = Drive(w, adam, A, "", 0, null, out var kept);
    Check("a drive is kept, and it is asked which car it is", kept is { VehicleId: < 0, How: CanaryRoute.New } && w.Router.NewCars(adam).Count == 1 && w.Store.Cars.Home(A)!.VehicleId == kept.VehicleId);
    Check("the next check-in knows it is that one", CheckIn(w, adam, A, "") is { How: CanaryRoute.New } again && again.VehicleId == kept.VehicleId);
    int moved = w.Router.Assign(A, 3, adam);
    Check("the person says which: its drives join it, and the car it isn't goes", moved == 1 && w.Store.GetTrip(3, id) != null && w.Router.NewCars(adam).Count == 0);
    Check("and that holds", CheckIn(w, adam, A, "") is { VehicleId: 3, How: CanaryRoute.Stayed } && w.Store.Cars.Home(A)!.Stays.Count == 1);
    CheckIn(w, adam, B, "");
    Check("said before its first drive", w.Router.Assign(B, 2, adam) == 0 && CheckIn(w, adam, B, "") is { VehicleId: 2, How: CanaryRoute.Stayed });
}

Console.WriteLine("An odometer that can't be the car's");
{
    var w = new World();
    w.Store.SetEnabled(true);
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC", "", adam);
    w.Odometer[1] = 103000;
    w.Store.SaveSettings(1, new CanarySettings { OdometerUnit = "mi" });
    Check("same maker and year, but it reads far less: not this one", CheckIn(w, adam, A, Tiguan, odo: 40000).How == CanaryRoute.New && w.Vin(1) == "");
}

Console.WriteLine("Put in another car by hand");
{
    var w = new World();
    w.Store.SetEnabled(true);
    w.Add(1, 2018, "Volkswagen", "Tiguan", "ABC", Tiguan, adam);
    w.Add(2, 2018, "Volkswagen", "Tiguan", "DEF", "3VV2B7AX7JM099999", adam);
    CheckIn(w, adam, A, Tiguan);
    string mine = Drive(w, adam, A, Tiguan, 0, null, out _), theirs = Drive(w, adam, B, "", 1, null, out _);
    int moved = w.Router.Assign(A, 2, adam);
    Check("two alike whose VINs were mixed up: each gets the other's", w.Vin(2) == Tiguan && w.Vin(1) == "3VV2B7AX7JM099999");
    Check("the drives with that VIN come along, the others stay", moved == 1 && w.Store.GetTrip(2, mine) != null && w.Store.GetTrip(1, theirs) != null);
    Check("who said so is noted", w.Store.Cars.Home(A)!.Stays[0] is { VehicleId: 2, How: CanaryRoute.Claimed, By: "adam" });
}

Console.WriteLine("Two at once with the same drive");
{
    var store = world.Store;
    const string id = "20261223T120000Z-abcd";
    Check("the first one may send", store.UploadBusy(id, "Pixel 9 1a2b", true) == null);
    Check("the second is told who does, and when to ask again", store.UploadBusy(id, "iPhone 3c4d", true) is { By: "Pixel 9 1a2b", RetryS: > 60 and <= 90 });
    Check("asking alone holds nothing", store.UploadBusy("20261223T130000Z-abcd", "iPhone 3c4d", false) == null && store.UploadBusy("20261223T130000Z-abcd", "Pixel 9 1a2b", true) == null);
    Check("the first one goes on", store.UploadBusy(id, "Pixel 9 1a2b", true) == null);
    store.UploadDone(id);
    Check("and once it is here, nobody is held up", store.UploadBusy(id, "iPhone 3c4d", true) == null);
    var bytes = Encoding.UTF8.GetBytes("#CNL 1\n#vin -\n" + new string('x', 400));
    store.AppendChunk(1, "20261223T140000Z-0001", 0, 900, CanaryStore.Crc32(bytes), bytes, 0);
    var shorter = store.AppendChunk(1, "20261223T140000Z-0001", 0, 100, CanaryStore.Crc32(bytes.AsSpan(0, 50)), bytes[..50], 0);
    Check("a shorter copy of a drive starts it over instead of getting stuck", shorter is { Received: 50, Error: null }, $"{shorter.Received} {shorter.Error}");
}

Console.WriteLine("Who drove");
{
    var cars = world.Store.Cars;
    cars.PhoneSeen("Pixel 9 1a2b", 1, "adam", "Pixel 9");
    Check("one phone on a sign-in: its name", cars.DriverOf("Pixel 9 1a2b") == "adam");
    cars.PhoneSeen("iPhone 3c4d", 2, "sam", "iPhone");
    Check("each their own", cars.DriverOf("iPhone 3c4d") == "sam");
    cars.PhoneSeen("Galaxy 5e6f", 1, "adam", "Galaxy S24");
    Check("two phones that share a sign-in are told apart", cars.DriverOf("Pixel 9 1a2b") == "adam (Pixel 9)" && cars.DriverOf("Galaxy 5e6f") == "adam (Galaxy S24)");
    cars.SetDriver("Galaxy 5e6f", "Kim");
    Check("until one gets a name", cars.DriverOf("Galaxy 5e6f") == "Kim");
    Check("nobody's phone: nobody", cars.DriverOf("") == "" && cars.DriverOf("Nokia 0000") == "");
    var log = "#CNL 1\n#vin -\n#trip t\n#start 1795500000\n#sig 0 speed km/h fast Speed\n!0 phone {\"name\":\"Pixel 9 1a2b\"}\n0 0 10\n!3000 vin {\"vin\":\"" + Tiguan + "\"}\n60000 0 10\n!60000 phone {\"name\":\"iPhone 3c4d\"}\n300000 0 10\n!300000 end {\"reason\":\"engine off\"}\n";
    var trip = CanaryLog.Analyze(new MemoryStream(Encoding.UTF8.GetBytes(log)), _ => null);
    Check("the phone that was there longest, and a VIN the car said late", trip.Phone == "iPhone 3c4d" && trip.Vin == Tiguan);
}

Console.WriteLine("Files");
{
    var again = new CanaryStore(world.Root);
    Check("everything is still there after a restart", again.Cars.Home(A) is { VehicleId: 1 } && again.Cars.Home(A)!.Stays.Count > 4 && again.Cars.Phones().Count == 3);
    var off = new World();
    Check("switched off, nothing is written", off.Router.NewCars(owner).Count == 0 && !Directory.Exists(off.Root));
}

Console.WriteLine();
Console.WriteLine(failures == 0 ? "All good." : $"{failures} FAILED");
return failures == 0 ? 0 : 1;

/// <summary>A garage in memory, with the real store, router and logic on top.</summary>
sealed class World
{
    public readonly string Root = Path.Combine(Path.GetTempPath(), "cars-regression-" + Guid.NewGuid().ToString("N")[..8]);
    public readonly Dictionary<int, string> Garage = new(); /* as JSON, so nobody holds the same object by accident */
    public readonly Dictionary<int, HashSet<int>> Access = new();
    public readonly Dictionary<int, int> Odometer = new();
    public readonly List<string> Alerts = new();
    public readonly CanaryStore Store;
    public readonly CanaryRouter Router;
    public readonly CanaryLogic Logic;

    public World()
    {
        AppDomain.CurrentDomain.ProcessExit += (_, _) => { try { Directory.Delete(Root, true); } catch (IOException) { } };
        Store = new CanaryStore(Root);
        var vehicles = Fake<IVehicleDataAccess>((m, a) => m switch
        {
            "GetVehicles" => Garage.Values.Select(Load).ToList(),
            "GetVehicleById" => Garage.TryGetValue((int)a[0]!, out var v) ? Load(v) : new Vehicle(),
            "SaveVehicle" => Save((Vehicle)a[0]!),
            _ => null
        });
        var users = Fake<IUserLogic>((m, a) => m switch
        {
            "UserCanEditVehicle" => Access.TryGetValue((int)a[1]!, out var who) && who.Contains((int)a[0]!),
            _ => null
        });
        var logic = Fake<IVehicleLogic>((m, a) => m == "GetMaxMileage" ? Odometer.GetValueOrDefault((int)a[0]!) : null);
        var ntfy = Fake<INtfyNotificationLogic>((m, a) => { if (m == "SendVehicleAlertAsync") lock (Alerts) Alerts.Add($"{a[1]}: {a[2]}"); return Task.FromResult(1); });
        var records = Fake<IOdometerRecordDataAccess>((m, a) => m switch
        {
            "GetOdometerRecordsByVehicleId" => new List<OdometerRecord>(),
            "SaveOdometerRecordToVehicle" => Note((OdometerRecord)a[0]!),
            _ => null
        });
        var config = Fake<IConfigHelper>((m, a) => m == "GetUserConfig" ? new UserConfig { UseMPG = true } : null);
        Router = new CanaryRouter(Store, vehicles, users, logic, ntfy, new VinDecoder(new NoNet(), NullLogger<VinDecoder>.Instance), NullLogger<CanaryRouter>.Instance);
        Logic = new CanaryLogic(Store, new CanaryReportBuilder(Store), vehicles, records, logic, config, Fake<IEventLogic>((_, _) => null), ntfy, NullLogger<CanaryLogic>.Instance,
            Fake<IReminderRecordDataAccess>((_, _) => null), new CanaryRecalls(Root, new NoNet()), Router);
    }

    private static Vehicle Load(string json) => JsonSerializer.Deserialize<Vehicle>(json)!;
    private bool Save(Vehicle v) { Garage[v.Id] = JsonSerializer.Serialize(v); return true; }
    private bool Note(OdometerRecord r) { Odometer[r.VehicleId] = Math.Max(Odometer.GetValueOrDefault(r.VehicleId), r.Mileage); return true; }
    public string Vin(int id) => CarCareTracker.Helper.Vin.Of(Load(Garage[id]));
    public void Add(int id, int year, string make, string model, string plate, string vin = "", params CanaryCaller[] people)
    {
        Save(new Vehicle { Id = id, Year = year, Make = make, Model = model, LicensePlate = plate, Vin = vin });
        Access[id] = people.Select(p => p.UserId).ToHashSet();
    }
    /// <summary>Alerts are sent on the side.</summary>
    public void Settle() { for (int i = 0; i < 40; i++) { Thread.Sleep(5); lock (Alerts) if (Alerts.Count > 0 && i > 10) return; } }

    private static T Fake<T>(Func<string, object?[], object?> answer) where T : class
    {
        var proxy = DispatchProxy.Create<T, Stand>();
        ((Stand)(object)proxy).Answer = answer;
        return proxy;
    }
    public class Stand : DispatchProxy
    {
        public Func<string, object?[], object?> Answer = (_, _) => null;
        protected override object? Invoke(MethodInfo? m, object?[]? args)
        {
            var r = Answer(m!.Name, args ?? Array.Empty<object?>());
            return r ?? (m.ReturnType.IsValueType && m.ReturnType != typeof(void) ? Activator.CreateInstance(m.ReturnType) : null);
        }
    }
    sealed class NoNet : IHttpClientFactory
    {
        public HttpClient CreateClient(string name) => new(new Never());
        sealed class Never : HttpMessageHandler
        {
            protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage r, CancellationToken c) => throw new HttpRequestException("no net in this test");
        }
    }
}
