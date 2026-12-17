# Health Connect View — working notes

Read-only Android viewer for Health Connect data. Kotlin + Compose, no network access.

Roadmap and design decisions: `docs/ROADMAP.md`. Feature ideas: `docs/FEATURE-IDEAS.md`.
This file is the things that are easy to get wrong and expensive to rediscover.

`private/` is gitignored and holds commercial notes (pricing, market sizing). Never quote it
into a tracked file, and never publish its contents.

## Non-negotiables

These are enforced by build checks, not just convention. Breaking one fails `./gradlew check`.

1. **No network permission, ever.** Not `INTERNET`, not `ACCESS_NETWORK_STATE`, not
   transitively. `verifyNoNetworkPermission` scans the merged manifest and fails the build.
   The privacy policy states this as fact, so it must stay true.
   - Play Billing pulls in Google's datatransport/Firebase telemetry; it is excluded in
     `app/build.gradle.kts`, with `-dontwarn` rules in `proguard-rules.pro` for the
     unreachable code paths that reference it.
   - `profileinstaller` merges in `ACCESS_NETWORK_STATE`; removed via `tools:node="remove"`.
2. **Read-only.** Only `READ_*` permissions in release. The debug source set has `WRITE_*` for
   the seeder; the same build check fails if any release manifest requests write access.
3. **No health data on disk.** Records live in memory for the current screen only. DataStore
   holds non-health UI state. Backups and device transfer are disabled. The one exception is
   an export the user starts (`export/Exporter.kt`): written straight into a file they chose in
   the system save dialog, page by page, with no copy kept. "View or print" writes no file of
   ours: the report is built in memory and handed to the system print preview
   (`export/PdfPrint.kt`). The privacy page says both; any other path that writes health
   data anywhere breaks this rule.
4. **No health values in logs**, including debug builds. The debug reporters log counts,
   package names and rounded percentiles — never a reading.

## User-facing text

**Never name or compare to a brand** -- a device maker, a fitness app, their scores or statuses
-- unless the data on screen comes from a device of that brand. The readings may come from any
wearable, so "not Garmin's HRV status" is wrong for everyone else; say "your device" / "Ihr
Gerät". App names that come from the data itself (source chips, "Geschrieben von ...") are the
user's own data and fine. Docs, commit messages and code comments recording measurements may
name brands.

**German addresses the reader as "Sie"**, never "du"/"dein" -- in the app, the store listing and
the release notes alike, including imperatives ("Geben Sie ... frei", not "Gib ... frei"). An
infinitive ("Tippen, um ...") is fine.

**Seventeen languages ship**, and a new string goes into every `values-*` file in the same
commit: `TranslationsTest` fails a locale that was complete and drops a key. Each release also
needs `release-notes/<lang>/entries/<versionCode>.txt` for all 18 Play locales, or
`release.sh` stops. A release with features also brings its dashboard "What's new" card --
`whats_new_<versionCode>` in every language and an entry in `WHATS_NEW` -- or `release.sh`
stops; a release of fixes alone passes `--fixes-only`. Register per language: formal *vous*, *вы*, *siz*, *आप*, *Anda*; the
informal *tú*, *tu*, *você*, *je* that Android's own UI uses in those languages; polite form in
Japanese and Korean. Use Health Connect's platform name where Android localizes it -- *Santé
Connect*, *Connessione Salute*, *Conexão Saúde*, *ヘルスコネクト*, *헬스 커넥트* -- so the text
matches the system screens it sends people to. Plurals need every category the language has
(lint's `ImpliedQuantity` wants the number in French/Portuguese/Hindi/Russian `one`), Turkish
reduplications like "tek tek" trip lint's `Typos`, and the locale config lists Indonesian as
`in`, the folder name, not `id`. Arrows that mean earlier/later must be `AutoMirrored` icons,
or they point the wrong way in Arabic.

**Icons sit on the first line of the text beside them** -- row icons, source marks,
checkboxes, radio buttons, switches, a lock -- never centred on the whole block. Text that fits
one line today wraps on a narrow phone or in German, and a centred icon then drops between the
lines. `Row(verticalAlignment = Alignment.Top)` with `firstLineInset(style, iconSize)` on the
icon, or `firstLineTextInset(style, controlHeight)` on the text where the control is taller
than a line (`ui/components/FirstLine.kt`). Single-line rows that cannot wrap -- the window
stepper, a tile's bottom line -- are exempt.

## Health Connect API traps

Each of these cost time to find.

**Permissions are not 1:1 with record types.** `SleepSessionRecord` → `READ_SLEEP`, not
`READ_SLEEP_SESSION`. `HeartRateVariabilityRmssdRecord` → `READ_HEART_RATE_VARIABILITY`.
Steps and StepsCadence *share* `READ_STEPS`; MenstruationFlow and MenstruationPeriod share
`READ_MENSTRUATION`; CyclingPedalingCadence has no permission of its own and rides on
`READ_EXERCISE`. Always resolve via `HealthPermission.getReadPermission(Type::class)`; a
permission the platform does not define is simply never granted and looks exactly like
missing data. `RecordRegistryTest` checks every resolved string against `android.jar`.

Track granted-ness **per permission, not per type**, or the shared ones leave rows wrongly
locked.

**MindfulnessSession is experimental and optional.** Its library constant is *named*
`READ_MINDFULNESS_SESSION` but its value is `READ_MINDFULNESS`, the platform's own name -- an
earlier note here read the name and kept the type out for weeks. The record type needs
`@OptIn(ExperimentalMindfulnessSessionApi::class)`, and Health Connect offers it only as a
feature (`FEATURE_MINDFULNESS_SESSION`); where it is missing the read throws and the list is
empty, as for skin temperature and planned exercise.

**`read()` is capped and newest-first.** It stops at `MAX_RECORDS`, so on a high-frequency
type the cap lands within days: on a real device the oldest reachable `HeartRateRecord` was 6
days back and `RespiratoryRateRecord` 3, inside a one-year request. That is right for the
record list and wrong for a chart, where it looks like missing history rather than a truncated
read. Charts for the twelve chartable types with no aggregate metric go through
`readForChart()`, which pages the whole range and thins as it goes. Everything else charts
from `dailyTotals()` and is unaffected.

**Never sum raw records.** Several apps write the same metric — on a real device 12 of 16
populated types had 2-3 writers — so records overlap and adding them double-counts. All
totals come from `aggregate*()`, which applies the platform's data-origin priority. `read()`
is display-only; `dailyTotals()` is the only source of numbers. The two are separate
repository entry points to keep that boundary visible.

**`aggregate*()` requires a `LocalDateTime` filter.** An instant-based one throws
`IllegalArgumentException: Either use TimeRangeFilter with LocalDateTime or
AggregateGroupByDurationRequest`. Use `TimeRange.localFilter()`, never `filter()`.

**Daily buckets must start at local midnight.** Health Connect slices `Period.ofDays(1)` from
the filter's start, so an unaligned start yields buckets running 20:58→20:58, which straddle
two calendar days and return null values.

**A bucket-wide interval aggregates to nothing.** A record exactly as long as the aggregation
bucket -- an app posting one 00:00-23:59 summary per day -- yields null buckets while
`readRecords` returns it. Filtering aggregation to that app alone therefore produces an empty
chart with a visible record underneath. Where a *single* source is selected its own records
may be summed directly, since one writer cannot overlap itself; never do this for the combined
view.

**Identical overlapping intervals aggregate to nothing.** Two byte-identical `StepsRecord`
entries for the same slot produce null buckets while `readRecords` still returns both.
Instantaneous types are immune. Normal multi-writer data does not trigger it — repeated
seeding does, and it looks exactly like broken aggregation.

**Reads and aggregates require the foreground.** Without
`READ_HEALTH_DATA_IN_BACKGROUND`, Health Connect refuses both once the calling activity
backgrounds: reads throw `SecurityException: Caller does not have permission ... from other
applications`, aggregates throw `must be in foreground to call aggregate method`. The debug
activities `finish()` early and keep working in `lifecycleScope`, so a long sweep starts
succeeding and then fails partway through — and fails *further up the list* on each rerun,
which reads as data being progressively revoked. `getGrantedPermissions()` keeps reporting
every type as granted throughout. Keep adb-driven probes short, or expect the tail of the run
to be meaningless.

**Hourly buckets do not deduplicate.** `aggregateGroupByDuration` with a sub-day slicer
spreads a whole-day record evenly across every bucket instead of letting data-origin priority
drop it. Measured on the phone: one writer's 00:00-23:59 summary of 13 floors contributed
13/24 to each of 24 buckets while another writer's three itemised climbs (12 total) sat on
top, so a running total ended at **24.6 against an authoritative daily total of 12**. The
daily `aggregate()` is correct; only the intraday slicing double-counts. Intraday series are
therefore rescaled to finish on the daily aggregate -- buckets supply the timing, the platform
supplies the magnitude -- and the chart says so when it has done this.

**Today's total is wrong both ways for a running tally.** Garmin posts today's total calories
as one 00:00-23:59 record whose value grows through the day. Aggregated to midnight, Health
Connect adds derived basal energy for hours still to come (1,787 kcal at 10:23 against the
record's 906); aggregated to now, it apportions the record over 24 hours and keeps the elapsed
share (786). Today's totals therefore end at now (`Span.totalFilter`, `dayTotalFilter`) and are
floored at the fullest single writer's own records (`openTally`), and no curve is drawn past
now.

**Skin temperature's aggregate disagrees with its records.** `TEMPERATURE_DELTA_AVG` gave 0 °C
for a day whose two records read +0.40 and +0.00, and nothing for a day with a record. The type
is charted from its readings and has no aggregate; do not give it one without re-measuring.

**Sessions are not linked to the readings taken during them.** There is no session id on a
record; `ExerciseSessionRecord` carries only type, title, notes, segments, laps and route.
Distance, power and calories are separate types over the same window, so session statistics
must be assembled by time overlap — and every surface showing them must say so. Writers also
disagree about the activity: the same indoor bike session arrives as `BIKING` from a watch and
`BIKING_STATIONARY` from the machine's own app. Prefer the writer that set a title; only the
specific apps name their sessions.

**Overlap alone does not make two sessions one workout.** Merging every overlapping copy let a
stray ride hide the strength session it overlapped (14.10.2026). Copies merge only within one
`WorkoutFamily` and where they share most of the shorter one's time -- the stray copy touched
the watch's real ride by five seconds. A writer can also write one workout twice: a machine's
app wrote a 53-minute ride at the right time and again 53 minutes earlier, ending a second
before the real one. `dedupeSessions` drops such an echo only where every sign agrees (same
writer, type and length to the second, back to back, the other copy confirmed by another
writer, this one by none); the record itself stays in Health Connect.

**Sleep spans midnight, so a day-bounded read misses it.** A night credited to the morning it
ends on starts the previous evening (measured: 22:48 to 05:15). Search sessions over a widened
window and *select* by the visible range -- keep or drop each session whole, never trim it to
the range. Trimming makes the clipped start read as the real one and every night then begins
at midnight. Sleep is kept by its end, exercise by overlap.

**Writers disagree about the clock, too.** A watch's app stamped a user's night +00:00 while a
sleep app stamped the same night +01:00 (30.11.2026, at home in Germany): read as one sequence
that is a change to GMT and back overnight, and the day was drawn on GMT. Zone offsets are
judged per writer (`settled` in `DayZone.kt`): a writer whose stamps overlap another's, share
none of its offsets and miss the phone's clock is set aside. On a real journey every writer
changes its own offset.
A writer can also stamp everything +00:00 with no other writer to outvote it (16.12.2026):
`clockBlindWriters` sets aside one whose nights and workouts are all +00:00 within 90 days while
the phone is on another clock. Its records still shift the platform's *aggregate* by an hour --
the aggregate takes each record by its own offset -- so a day one app wrote alone is summed
from its records over the day's window instead.

**A series record is returned only where it starts in the range.** Read from 10 s before a
workout's end, Health Connect left out a Health Sync heart-rate record that began 61 s before
the end and ran nine minutes past it, so the minutes after the workout showed only the
watch's sparse all-day readings; read from an indoor ride's own start, 5 of the 990 samples
in it came back. Session reads therefore start 30 min early and cut the points to the window
(`pointsByWriter`).

**Some types aggregate without storing records.** `BasalMetabolicRate` is derived from height
and weight: zero records, a value in every bucket. Emptiness is judged on records *and*
aggregates.

**Record shape interfaces are internal in Kotlin.** `InstantaneousRecord`/`IntervalRecord` are
public in bytecode but `internal` to the library, so `is` checks do not compile. Each spec
carries its own `startTime` lambda instead.

**Unit-typed aggregates.** Aggregates come back as `Long`, `Double`, `Duration`, or a unit
type (`Mass`, `Length`, `Energy`, `Volume`, `Power`, `Velocity`, `Percentage`, `Pressure`,
`Temperature`). Missing one silently empties that type's chart. A `Length` also needs the
metric: distance is shown in km, elevation in m, height in cm, and converting all three to km
made a week of 666 m climbed read "0.67 m". Always call `numericAggregate(value, metric)`.

**A fallback must combine like the aggregate.** Where one app's own readings stand in for an
empty aggregate, use `spec.combine()`: a sum for a total, a mean for an average. Summing heart
rate turned five readings of 51 bpm into a day's "average" of 256.

## Architecture

`registry/` is the heart: one generic `RecordTypeSpec` holding lambdas, keyed by `KClass`, so
one code path serves all 41 types rather than 41 branches per screen. Adding a type is a
registry entry, not a UI change. The four unchecked casts in the spec bridges are safe by
construction — a spec is only ever applied to records read via `ReadRecordsRequest(spec.type)`
— and are the only suppressions in the codebase.

`UiState` keeps `Empty` and `NoPermission` distinct: "nothing here" and "not allowed to look"
need different explanations.

Permission state is always re-read from `getGrantedPermissions()` on `ON_RESUME`. It is
authoritative; the request result can be incomplete, and access can be revoked in system
settings while backgrounded.

## Build and tooling

- `compileSdk` 37.1 (Compose from BOM 2026.11 needs it), `targetSdk` 37, `minSdk` 28: Health Connect runs only on Android 9 and later, though the connect-client AAR
  alone would allow 26 (raised 08.12.2026, so Play stops offering the app where it cannot work). Bytecode
  targets JVM 17 — do not set 25, AGP does not support it.
- AGP 9 **bundles the Kotlin plugin**; applying `org.jetbrains.kotlin.android` fails the build.
- `allWarningsAsError` and lint `warningsAsErrors` are on, with no baseline. Fix warnings
  rather than suppressing them; count strings need `<plurals>`, not `%d` in a string.
- The system Gradle on this machine is broken (missing `gradle-public-api-legacy`). Use
  `./gradlew`. Raise the wrapper with `./gradlew wrapper --gradle-version <v>`, run twice so
  the script and jar follow; it also writes a `gradlew.bat`, which is not kept.

## Testing on hardware

The Xiaomi test phone (HyperOS) blocks **input injection** -- `adb shell input tap` and
`input keyevent` both fail with `SecurityException: INJECT_EVENTS` -- and refuses
`settings put system` and `wm size` from the shell (`WRITE_SETTINGS`/`WRITE_SECURE_SETTINGS`).
See `docs/ROADMAP.md` §9. So:

- **Install:** updates yes, a first install no. With the debug app already on the phone,
  `adb install -r` works ("Success", 07.10.2026). A package not yet installed is refused by
  every adb route (`INSTALL_FAILED_USER_RESTRICTED: Install canceled by user`, no prompt), since
  "Install via USB" needs a Xiaomi account the owner does not use: push the APK to
  `/sdcard/Download/`, have the owner tap it, and delete it once `pm list packages` shows it.
  So never uninstall `de.steppicrew.healthconnectview.debug`; `pm clear` it instead. An
  install refused this way usually means the package went missing.
- **Drive the UI:** anything reachable by route, drive from the host with the nav backdoor
  below. Anything needing a tap -- a span chip, a settings toggle, Back -- needs a person.
- **Rotation cannot be forced from the host.** Both `user_rotation` and `wm size` are refused,
  so landscape needs the phone physically turned. A layout change that only shows in landscape
  cannot be self-verified.
- **Avoid tapping entirely** where possible — the debug activities are startable with
  `am start`: `SeedActivity`, `AggregationCheckActivity`, `DataShapeActivity`.
- **Open any screen directly** with the debug nav backdoor, so checking a rendering change is
  a command rather than a conversation:

      adb shell am start -n de.steppicrew.healthconnectview.debug/de.steppicrew.healthconnectview.MainActivity \
          -e route "tile/SleepSessionRecord?date=2026-08-29"

  The value is a `Routes` string, so anything the nav graph can express is reachable. It is
  navigated *onto* the dashboard, so Back still works. `MainActivity` is `singleTop`, so the
  route is read in `onNewIntent` as well as `onCreate` — without that a second `am start`
  while the app is running is silently ignored.

  **The `date` extra only takes effect on a cold start.** A second `am start` at a running
  instance navigates to the new type but keeps the date already on screen, which looks exactly
  like the extra being ignored — and quietly invalidates any comparison across days, since two
  runs meant to show different dates show the same one. `am force-stop` first when stepping
  through dates from the host.

  `input keyevent` is blocked on the Xiaomi as well as `input tap`, so Back cannot be sent
  from the host either: anything that needs a Back press needs a person.

  `DebugNav` exists twice, in `src/debug` and `src/release`, rather than behind a boolean: the
  release variant compiles to `return null` with no intent-reading code at all. Verify with
  `javap` on `built_in_kotlinc/release/.../DebugNav.class` if it ever needs re-checking.

`./scripts/make-avd.sh` creates the emulator: 1080×2160 (exactly Play's 2:1 screenshot
maximum) with a 16 GB data partition. A full partition makes installs fail while the old build
keeps running, which reads as "my change did nothing" — that cost real debugging time.
System UI crashes once on first boot with a software GPU and recovers; wait rather than
assuming the AVD is broken.

**The emulator's health database survives `pm clear` and even `pm uninstall`**, so seeded data
accumulates across runs and duplicate intervals build up. Aggregation results there are not
trustworthy for INTERVAL types; verify on the phone.

## Secrets and the public repo

`steppicrew` is the user's public handle and is fine in the repo. **Never commit** their real
name, their personal email address, or absolute `/home/...` paths — this file is public, so
the forbidden values are deliberately not written out here; read them from the machine's
global git config. Commit as `steppicrew <hcview@steppicrew.de>`, set repo-locally, and add no
`Co-Authored-By` trailers.

`.env` holds the keystore path and passwords and is gitignored; `.env.example` is the tracked
template. `./scripts/check-keystore.sh` verifies path, password and alias before a release
build, so signing cannot silently fall back to the debug key. `make-keystore.sh` reads the
path from `.env` but leaves passwords to `keytool`'s prompt — no script handles the secret.

Audit before any push, using the real values from the global git config:

    git grep -nIE "$(git config --global user.name | tr ' ' '|')|/home/" -- . ':!*.md'

The one legitimate `/home/` match is the `your-user` placeholder in `.env.example`.
