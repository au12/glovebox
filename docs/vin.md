# The VIN of every car

Every vehicle has a **VIN**, whether it was added by hand, by CANary or came from LubeLogger. It is on the web and
in both apps.

## View VIN

**View VIN**, under the car's name, opens the label every car has in its door frame: the car, a barcode and the
number. Select any part of it, or tap the clipboard to copy it all. The barcode is a real one (Code 39, as on the
car): a scanner at the parts counter reads it off your phone. It keeps its light paper in dark mode for that reason.

<table>
  <tr>
    <td width="60%"><img src="screenshots/desktop-vin.jpg" alt="The VIN label on the web"></td>
    <td width="20%"><img src="screenshots/mobile-vin.jpg" alt="The VIN label on a phone"></td>
    <td width="20%"><img src="screenshots/android-vehicle-vin.png" alt="The VIN label in the Android app"></td>
  </tr>
</table>

A car without one says **Add the VIN** in the same place. **Correct it** is under the label.

## Entering one

- **Type it.** Small letters, spaces and dashes don't matter. While you type, Glovebox says when something can't be
  right: an I, O or Q (no VIN has one), the wrong length, or, for cars made for North America and China, a check digit
  that doesn't fit, which finds nearly every slip. It warns and still saves: an odd VIN can be the right one, and a
  car from before 1981 has a shorter one.
- **Scan it** with the button beside the field, in the apps and in Chrome on an Android phone (over https): the barcode on
  the sticker in the driver's door frame, the small square one, or the one on the registration.
- **Or let CANary read it.** Most cars since about 2008 give their VIN over the OBD port. CANary saves it to the car
  it is in, unless the car has one already.

## Filling in a car from its VIN

When you add a car, on the web or with **Add a car** in the apps, its VIN fills in the year, the make, the model and the
fuel. What you typed yourself stays. The lookup asks NHTSA's public decoder (United States) and sends only the first
eleven characters, which say what kind of car it is; the serial number, which says whose, stays on your server. Cars
made for other markets often give no more than the maker and the year. Without internet Glovebox knows those two
by itself for most makers.

## What it is used for

- **CANary finds its car by it.** A CANary that is moved to another car sends its drives to that one from the first
  drive on ([CANary in Glovebox](canary.md#which-car-a-canary-is-in)).
- **Safety recalls**, by the same first eleven characters.
- **The page for the mechanic** has it at the top.

## Where it is kept

In the vehicle itself, as a field LubeLogger leaves alone. If you kept the VIN in an extra field called VIN, as many
LubeLogger users do, Glovebox uses that one, and keeps the two the same.

From the API: `GET /api/app/vin/{vin}`, `PUT /api/app/vehicles/{id}/vin` and `POST /api/app/vehicles`
([Phone apps](apps.md#cars-vins-and-canarys)).
