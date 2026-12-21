# Service goals and service types

From Glovebox 0.9. Thanks to [@dambry](https://github.com/dambry), whose pull request
[#14](https://github.com/au12/glovebox/pull/14) proposed both.

## Service goals

A **goal** is one repeating job made of reminders: an oil change with its filter and tire rotation, a
brake check, a state inspection and its points, a major service with plugs, fluids and belts.

- The **job** is a repeating reminder with its own schedule (every 5,000 mi or 6 months, say).
- Each **line** is another reminder. It can share the job's schedule (an oil filter) or have its own
  (an engine air filter every 15,000 mi or 2 years).

### Where they show up

- **Overview, garage, report.** A line that isn't due any sooner than its job is shown inside the
  job's row (**With it: Oil filter, Tire rotation**), so a 100,000-mile service is one row, not five.
  A line that comes up *sooner* keeps a row of its own, labelled with its job, so nothing that needs
  doing first is ever hidden. A line inside the row that isn't due for a while is shown with when.
- **Reminders tab.** Every reminder keeps its own row, marked **Goal** (the job) or with the job's name
  (a line), so each can still be opened and changed.
- **ntfy.** Lines inside a job's row ride along in the job's notification ("With it: …") instead of
  sending their own. A muted job folds nothing, so its lines still notify on their own.
- **Phone apps.** The same rows, worked out on the phone for today, so they stay right offline.

### Making one

On a vehicle's overview, **Add a goal** (or **Start from a goal** on a car with no reminders yet):

- **A starter:** Oil change, Brake check, State inspection or Major service, with sensible schedules in
  the car's unit (miles, kilometres or hours) and suggested lines you can untick or add to.
- **Your own:** a name, a schedule and lines.
- **A reminder you already have:** keeps its schedule and becomes the job; add lines to it.

Lines can be new (made as reminders) or reminders the car already has. A reminder can be in one goal
only. The first due date of a new reminder counts from the last time a record with the same name was
logged on the car, or from today. A job you last did longer ago than its interval comes out due now,
which is the truth.

**Kind:** a *service* or an *inspection*. It only changes the words: an inspection's lines are its
points, and a point left unticked is noted as **failed**.

On the phone, **Add a goal** opens the same dialog on the web page inside the app.

### Logging one

**Log it** on the job opens Add service with the job's name and a checklist of its lines:

- Lines that are already due, or due within a month (or 1,000 of the car's unit) of the job, are ticked.
- Ticked lines move on to their next interval with the job. Lines left unticked stay due.
- The record's notes say what was done and what wasn't: `Done: Oil filter, Tire rotation` and, for a
  line that was due but left unticked, `Not done (still due): Cabin air filter` (for an inspection,
  `Passed:` and `Failed (still due):`).

It is one ordinary service record, so LubeLogger shows it like any other. Without the Service records
section switched on, **Done** just moves the job and the ticked lines on.

The phone apps log a goal the same way, offline too: the record and the ticked lines wait in the
outbox and go up together.

### Changing and deleting

**Edit** in the job's row: change the kind, untick a line to take it out (it stays as an ordinary
reminder), add new lines or reminders you already have. A line's schedule is changed on the reminder
itself (Reminders tab). **Delete goal** keeps its reminders, or deletes them too (that needs permission
to delete, which a phone's token doesn't have).

### Where they're kept

In `data/goals/vehicle-N.json`, one small file per car, part of the built-in backup. The reminders and
records are ordinary LubeLogger ones; LubeLogger ignores the folder, so switching back keeps every
reminder and record and only the grouping goes unused. A backup restored with its database brings its
goals with it; goals already on the server are kept aside (`data/goals.before-restore-…`) rather than
left pointing at another database's reminders. A goal file that can't be read is never overwritten:
its reminders show on their own and the file is kept aside (`….unreadable-…`) the next time that car's
goals change.

## Service types

Description fields (Add service, repair, upgrade, reminder and plan, on the web and in both apps)
suggest names as you type: what was logged on this car lately first, then a shared list of service
names. Anything else can still be typed.

**Settings > Records > Service types** lists them:

- About 30 built-in names (Oil change, Tire rotation, Brake fluid flush, Spark plugs, State inspection…),
  shown in your language where a translation exists.
- **Add** your own (Valve adjustment, Snow tires on). They are shared with everyone on the server.
- Remove a name you added; an admin can remove anyone's, and take built-in names off the list (and
  bring them back).

The list is kept in `data/catalog/services.json`, part of the backup; LubeLogger ignores it.

## The API

See [Phone apps: service goals and service types](apps.md#service-goals-and-service-types).
