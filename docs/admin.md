# Admin

Everything that affects everyone on a Glovebox server is on one page: **Admin**, in the account menu
(top right), or **Settings > Server** on the web. It replaces LubeLogger's admin panel, whose only way to
add someone was an invite code, and gathers the server settings that used to sit at the bottom of
Settings.

Admins see **Overview**, **People**, **Phones & keys**, **CANary** and **Help and diagnostics**. The owner account (the one made
when sign-in was turned on) also sees **Sign-in** and **Server**, can switch CANary on and off, and
manages its own keys. With sign-in off there are no accounts, so whoever opens the page is the owner.

<table>
  <tr>
    <td width="50%"><img src="screenshots/desktop-admin-overview.jpg" alt="Admin overview"></td>
    <td width="50%"><img src="screenshots/desktop-admin-people.jpg" alt="People"></td>
  </tr>
  <tr>
    <td width="50%"><img src="screenshots/desktop-admin-keys.jpg" alt="Phones and keys"></td>
    <td width="50%"><img src="screenshots/desktop-admin-canary.jpg" alt="CANary devices"></td>
  </tr>
</table>

<table>
  <tr>
    <td width="25%"><img src="screenshots/mobile-admin-overview.jpg" alt="Admin overview on a phone"></td>
    <td width="25%"><img src="screenshots/mobile-admin-people.jpg" alt="People on a phone"></td>
    <td width="25%"><img src="screenshots/mobile-admin-person.jpg" alt="One person's details on a phone"></td>
    <td width="25%"><img src="screenshots/mobile-admin-canary.jpg" alt="CANary on a phone"></td>
  </tr>
</table>

## Overview

How the server is set up at a glance (people, phones, CANary, sign-in, the server address, email) and
a list of anything that needs doing, each with a button that goes straight to the fix:

- sign-in is off
- a CANary device has no key since sign-in was turned on, or Glovebox hasn't heard from it in two weeks
- the server address phones get only works at home (`localhost`, `192.168.x.x`, `.local`)
- someone can't see any cars
- invites are waiting and email isn't set up, so they have to go out as links

## People

- **Add a person:** a user name, an email address if they have one, a password (or **Make one up**,
  which picks one that's easy to read out), whether they're an admin, and the cars they can see and
  edit. They can sign in straight away. The next screen shows the address, user name and password to
  pass on, and **Link their phone**, which shows a code their Glovebox app scans to sign in as them,
  so nobody types anything on the phone.
- **Invite by link:** for someone who should choose their own user name and password. The link opens
  the sign-up page with their invite code filled in, and works once, for that email address. It's
  emailed too when the server can send email; otherwise copy it or share it. Invites waiting to be
  used are listed under **Waiting to sign up**, with **Copy link**, **Email again** and cancel.
- **Tap a person** for everything about them: their name and email, admin or not, the cars they see
  (changes save as you tick), a new password if they forgot theirs, their phones and keys (remove one
  to sign it out, or **Link a phone** for them), their household, and **Delete**.

The owner account is listed first. Its name and password are changed under **Sign-in**.

## Phones & keys

Every key on the server, in three groups:

- **Phones:** one per phone signed in to the Glovebox app (`Glovebox app · <phone>`). Signing out
  in the app removes it; removing it here signs that phone out at its next sync.
- **CANary:** the key each car's CANary device uses. The app makes it when it sets a device up.
- **Other keys:** keys for integrations such as Home Assistant. **Make a key** makes one for your
  account (Viewer, Editor or Manager), shown once.

Each shows whose it is and when it was last used, so a lost phone or a forgotten key is easy to spot.
A key Glovebox made that hasn't been used says **not used yet**; an older one says **not used since**
the day the server started keeping track (its first start on Glovebox 0.8 or later). That's kept in
`data/glovebox/key-activity.json` (Glovebox's own file; the keys themselves stay in the database,
where LubeLogger keeps them). **Link a phone** shows the
code for your own phone. People who aren't admins find their own phones and keys under **Phones &
keys** in the account menu.

## CANary

The server-wide switch (owner account only), how to set a device up, and every device: the car,
its name and firmware, when Glovebox last heard from it, the drives on file and waiting on the device,
the space they take, its pairing code for a phone, its VIN, and its key (whose it is, where it was
made, whether the device uses it yet), with **Open the report** and **Remove its key**.

**Where it has been** lists the cars a device was in, and **It's in another car** puts it in one by hand. Below are the **cars that
aren't in the garage**: those CANary found, to add or not, and those someone said aren't yours, with **It is, after all**
([Which car a CANary is in](canary.md#which-car-a-canary-is-in)). **Who drove** gives each phone that comes along a name for the
mileage log.

With CANary 0.8 a phone brings the drives with its own sign-in, and "Last heard from" says through which
one. A device needs a key of its own only for sending them itself, over its own Wi-Fi: it gets one when a
Wi-Fi network is added from the app, or from the car's CANary settings on the web. Setting it up again makes a new key and keeps the old one until the device checks in with
the new one; then the old one is deleted. A setup that never reached the device can't leave it
without a working key. Which key each device has is kept in `data/canary/v<car>/keys.json`.

## Sign-in

- **Require sign-in.** Turning it on asks for the owner account's name and password first. Turning it
  off lets anyone who can reach the server in, with full control; people's accounts, phones and keys
  are kept for when it's turned on again.
- **Owner account:** a new name and password; you sign in again afterwards, and phones stay signed in.
- **Who can join:** people you add or invite (the default); anyone can ask for an invite on the sign-in
  page (needs email); or only people you add (no sign-up page, invite links don't open).
- Single sign-on and how long a browser stays signed in, with a link to where they're set.

## Server

- **Server address:** the address phones and CANary devices get, and the one in email links (the same
  setting as LubeLogger's `LUBELOGGER_DOMAIN`). Use the address you reach Glovebox at from anywhere,
  a domain or your reverse proxy's, so CANary's drives can come in through a phone on the road. Left
  empty, the container's `LUBELOGGER_DOMAIN` is used, or else each phone gets the address its page was
  opened with. The page says which, and warns when it only works at home.
- **Backups**, **Email**, **Extra fields**, **Translations**, **Custom widgets**, and **Advanced server
  settings** (LubeLogger's full server configuration page: database, email, single sign-on, logos and
  the rest).
- **About this server:** versions, database, time zone and CANary.

The server address and **Who can join** are written to `data/config/serverConfig.json`, the file
Advanced server settings writes, changing only those values; Glovebox reads it again at once.

## Help and diagnostics

For when something doesn't work: what stands out at the top, one report file to download, **debug mode**
(off unless switched on; it records what the server does in detail and ends by itself after a week), and
the reports phones have sent here. What it records and what never goes in is in [debug.md](debug.md).

![Help and diagnostics](screenshots/desktop-admin-help.jpg)

## Under the hood

The page is Glovebox's own (`Controllers/ServerAdminController.cs`, `Views/ServerAdmin/Index.cshtml`,
`wwwroot/js/admin.js`). Its routes are attribute routes, which take `/Admin` over from LubeLogger's
admin panel without changing LubeLogger's files; the household, admin flag, delete and invite-code
actions are LubeLogger's own `/Admin/...` addresses. People are ordinary LubeLogger users and keys are
ordinary LubeLogger API keys, so switching images either way keeps all of them.
