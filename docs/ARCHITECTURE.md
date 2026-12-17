# Moon architecture

Moon is a private, local-first Android app. Clean Architecture + MVVM, Kotlin, Jetpack Compose,
Material 3 Expressive. No network access, no analytics, no cloud.

## Toolchain

Gradle 9.6.0 · AGP 9.3.1 (built-in Kotlin) · Kotlin 2.4.21 · KSP 2.3.16 · Compose BOM 2026.12.00 ·
Room 2.8.5 · SQLCipher 4.22.0 · JDK 17. compileSdk 37.1, targetSdk 36, minSdk 26.
Every version lives in `gradle/libs.versions.toml`. Run Gradle on JDK 17 (set `JAVA_HOME`, or the
Gradle JDK in Android Studio). No machine-specific paths are committed.

## Modules

| Module | Kind | Responsibility |
|---|---|---|
| `:app` | Android app | Composition root. `MoonApplication`, `MainActivity`, `AppContainer`, top-level navigation, manifest and backup rules. The only module that sees every other module. |
| `:core:common` | Kotlin/JVM | Tiny shared contracts (for example `DatabaseKeyProvider`). No Android. |
| `:core:designsystem` | Android + Compose | Moon visual identity: palette, theme, typography, shapes, motion, reusable components. |
| `:core:database` | Android + Room/KSP | `MoonDatabase`, entities, DAOs, migrations, `MoonDatabaseFactory` (the only place a database is created, always through SQLCipher). |
| `:core:security` | Android | PIN, biometric (BiometricPrompt), Keystore-backed key management, app lock state. Interfaces today. |
| `:core:notifications` | Android | Notification channels and (later) reminder scheduling. |
| `:domain` | Kotlin/JVM | Business models, repository interfaces, prediction interfaces. No Android, no Room. |
| `:data` | Android | Implements domain repositories on top of `:core:database`. |
| `:feature:home`, `calendar`, `logging`, `insights`, `settings` | Android + Compose | One screen and ViewModel each. Depend only on `:domain`, `:core:common` and `:core:designsystem`. |

## Allowed dependencies

```
app ──► every module
feature:* ──► domain, core:common, core:designsystem
data ──► domain, core:common, core:database
domain ──► core:common
core:database ──► core:common
core:security ──► core:common
core:notifications ──► core:common
core:designsystem, core:common ──► (nothing internal)
```

Features never see the database or security implementation. `:core:database` and `:core:security`
do not know about each other: the database only sees the `DatabaseKeyProvider` interface from
`:core:common`, and `:app` wires a security implementation into it.

## Guard rails (run by `./gradlew check`)

- `verifyModuleBoundaries`: rejects any `project(...)` dependency not in the table above, any
  dependency cycle, Android plugins or imports in pure Kotlin/JVM modules, and feature code
  referencing database or security packages.
- `verifyNoPlaintextDatabase`: rejects any production code that builds a Room database outside
  `MoonDatabaseFactory`, a factory without SQLCipher, or direct platform SQLite usage.

## Cycle data model

- `CycleDay` is one *logged* day: date, flow (`NONE`, `SPOTTING`, `LIGHT`, `MEDIUM`, `HEAVY`), symptoms, moods and a
  note. A day with no record was never logged. `NONE` is a real, recordable value ("checked, no bleeding"), so
  repositories return `CycleDay?` and never a default.
- Symptoms and moods are fixed sets stored by **stable ids** (`back_pain`, `calm`, ...), never by display text.
  The ids are pinned by tests: renaming one would orphan stored data. Unknown ids from a newer app version are
  ignored on read; rows with an unknown flow id or an unparsable date are skipped, never guessed at or deleted.
- A `Period` is **never stored**. `PeriodGrouping` (`ConsecutiveFlowDays` in V1) derives periods from every logged
  day: any flow other than `NONE` is a flow day, consecutive flow days form one period, and a recorded `NONE` day
  or a missing date ends it. Start and end are the first and last flow dates. More sophisticated rules can replace
  this algorithm without any database change.
- `CycleRepository` period queries always look at the whole history, so a period that crosses a month or year
  boundary has its true start and end in every window, and Home can show the most recent period from any time.
- Storage: table `cycle_day` (`date` ISO text primary key, `flow`, `symptoms`, `moods` as comma-separated stable ids,
  `note`). Schema version 2; the version-1 and version-2 schemas are exported in `core/database/schemas/`.
  Migration 1 -> 2 creates `cycle_day` and drops the old `dev_probe` scaffolding table (it never held user data).
  Destructive migration is never enabled.
- `LiveCycleRepository` (in `:app`) follows the encrypted database as the app locks and unlocks: observations emit
  nothing while it is closed, and writes wait briefly for it or fail; they are never silently dropped.
- Not built, on purpose: predictions, fertility calculations, medical advice, custom tags.

## Database and key design

- Room schemas are exported to `core/database/schemas/` and are version controlled.
- Destructive migration is never enabled. Each schema bump needs an explicit `Migration`.
- The database key is a random 256-bit value, never derived from a PIN. Key protection, unlock paths,
  throttling and the threat model are in [SECURITY.md](SECURITY.md).
- Encryption is considered **unverified** until the instrumented test
  `EncryptedDatabaseTest` has run on a device or emulator and passed.

## Backup and network

- No `INTERNET` permission. `allowBackup=false`, plus `data_extraction_rules.xml` and
  `backup_rules.xml` excluding every domain.

## UI structure

- `core:designsystem`: `MoonTheme` (Material 3 Expressive, follows the system light/dark setting, dynamic colour off
  by default), `MoonColors`, `MoonTypography`, `MoonShapes`, `MoonMotion`, and a few reusable components
  (`MoonScreen`, `MoonCard`, `MoonEmptyState`, `MoonPinPad`). Contrast of the colour pairs is checked by `MoonColorsTest`.
- `feature:*`: each module has a `XRoute` (connects a `ViewModel`) and a stateless `XScreen`. They know nothing about
  security or the database.
- `app`: owns navigation (`navigation/`) and the lock layer (`lock/`). `MoonApp` = theme -> `LockGate` -> `MoonShell`.
  The shell and every feature screen are only composed while the app is unlocked.
- PIN digits never enter UI state: the keypad reports key presses, `LockViewModel` keeps them in a `CharArray` that is
  zeroed after use, and the UI only receives the number of digits entered.

- Features reach cycle data only through `CycleUseCases` (domain) and security preferences only through
  `SecuritySettings` (`:core:common`, implemented in `:core:security`). Settings can change the biometric opt-in and
  the auto-lock delay; it has no operation that touches the PIN, locks, unlocks or erases.
- Navigation: Home and Calendar open the Logging tab, optionally for a given date (`logging?date=YYYY-MM-DD`).

## Release build

The `release` build type is deliberately unconfigured: no signing configuration and no credentials in the repository,
and no shrinking yet (R8 rules for Room and SQLCipher must be written and tested on a device first).
`./gradlew assembleRelease` produces `app-release-unsigned.apk`, which cannot be installed until it is signed outside
the repository. Release builds are not debuggable and, like debug builds, have no `INTERNET` permission.
