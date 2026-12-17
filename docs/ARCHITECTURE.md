# Moon architecture

Moon is a private, local-first Android app. Clean Architecture + MVVM, Kotlin, Jetpack Compose,
Material 3 Expressive. No analytics, no cloud, no account. The only network use is an opt-in update check
(see [Updates](#updates)).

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
| `:core:notifications` | Android | The reminder channel, the pure `ReminderPlanner` (what to fire and when), the alarm scheduler and the notifier. The only place `AlarmManager` is used. |
| `:core:updater` | Kotlin/JVM | The only module that may use the network: GitHub release check, hardened HTTPS client, download, checksum and package verification. Pure logic, unit-tested without a device. |
| `:core:backup` | Kotlin/JVM | The encrypted backup file: format, AES-256-GCM with a PBKDF2 password key, strict validation of imported data. Pure logic, unit-tested without a device; depends only on `:domain`. |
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
core:updater ──► (nothing internal)
core:backup ──► domain
core:designsystem, core:common ──► (nothing internal)
```

Features never see the database or security implementation. `:core:database` and `:core:security`
do not know about each other: the database only sees the `DatabaseKeyProvider` interface from
`:core:common`, and `:app` wires a security implementation into it.

## Guard rails (run by `./gradlew check`)

- `verifyModuleBoundaries`: rejects any `project(...)` dependency not in the table above, any
  dependency cycle, Android plugins or imports in pure Kotlin/JVM modules, and feature code
  referencing database or security packages.
- `verifyReminderConfinement`: rejects exact alarms (`setExact*`, `setAlarmClock`, repeating alarms), exact-alarm
  permissions, and any `AlarmManager` use outside `ReminderAlarms.kt`.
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
- `verifyNetworkConfinement`: rejects network APIs (`java.net`, OkHttp, WebView, DownloadManager, …) and `http://`
  literals anywhere outside `:core:updater`; rejects permissions in library manifests; allows only the permissions on
  an explicit list in the root `build.gradle.kts`; rejects a missing `networkSecurityConfig`, cleartext traffic, user-added
  CAs and domain overrides.
- `verifyNoSensitiveLogging` also covers `:core:updater`, `:core:backup` and the app's `update` package.
- Encryption is considered **unverified** until the instrumented test
  `EncryptedDatabaseTest` has run on a device or emulator and passed.

## Backup and network

- `allowBackup=false`, plus `data_extraction_rules.xml` and `backup_rules.xml` excluding every domain.
- Export/import is separate from Android backup: Settings talks to the `DataBackup` interface in `:core:common`
  (never to files or crypto); `:app`'s `BackupManager` uses the repository's `allDays()` and atomic `replaceAll()`,
  `:core:backup` for the format, and `ContentResolver` for the file the user picked with the system picker. Import is two
  steps (`readBackup` keeps the decrypted days in memory, `applyBackup` replaces) so the UI can show a preview first.
  See `docs/SECURITY.md`.
- Reminders: Settings talks to the `ReminderSettings` interface in `:core:common`. `:app`'s `ReminderService` keeps
  alarms in step with the settings and the data: it watches the database while unlocked (`CyclePredictor` from
  `:domain`) and writes an encrypted record (`ReminderStore` in `:core:security`); the alarm receiver reads only that
  record, so it works while locked and never opens the database. Inexact alarms only, enforced by
  `verifyReminderConfinement`. See `docs/SECURITY.md`.
- The app declares `INTERNET` and `REQUEST_INSTALL_PACKAGES` solely for the opt-in updater. Nothing else may touch
  the network (enforced by `verifyNetworkConfinement`). `network_security_config.xml` forbids cleartext traffic and
  trusts only the system CAs.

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
  `SecuritySettings` (`:core:common`, implemented in `:core:security`). Settings can change the biometric opt-in,
  the auto-lock delay and the PIN (only by proving the current PIN); it cannot lock, unlock, erase or reset.
- Settings reaches updates only through `AppUpdates` (`:core:common`, implemented by `ManagerAppUpdates` in `:app`). It
  cannot see the network, files or the installer. Every step (check, download, install) starts from a button press.
- Insights is descriptive only. `InsightsCalculator` (pure, in `:domain`) turns the logged days into counts and
  averages: recent cycle and period lengths, the most logged symptoms and moods over 90 days, and how many of the last
  30 days were logged. It shares `CyclePredictor`'s cycle rules (gaps of 15 to 90 days, last six cycles), so Insights
  and the Home estimate cannot disagree. It makes no judgement of what is normal and no fertility or health claim; the
  screen says so. Bars are decoration only: every row carries its label and value as text.
- Navigation: Home and Calendar open the Logging tab, optionally for a given date (`logging?date=YYYY-MM-DD`).

## Updates

Moon can update itself from GitHub Releases, only when the user asks.

```
Settings (UpdatesCard, UpdatesViewModel)          feature:settings   sees only AppUpdates
   └─ AppUpdates                                   core:common        interface + state types
        └─ ManagerAppUpdates                       app                one step at a time; maps results to UI state
             ├─ UpdateManager (UpdateService)      core:updater       check, download, verify; deletes on any failure
             │    ├─ UpdateHttpClient              core:updater       HTTPS, host allow-list, manual redirects, size caps
             │    └─ ReleaseParser / PackageVerifier / Sha256 / AppVersion   pure, unit-tested
             ├─ AndroidPackageInspector            app                reads version + signing certificates via PackageManager
             └─ PackageInstallerApkInstaller       app                PackageInstaller session; system shows the confirmation
```

Flow: *check* (one GET of `releases/latest`) → *download* (checksum file, then the APK streamed to a `.part` file in the
app cache while hashed) → verify (SHA-256, then package name, version and signing certificate against the installed app)
→ *install* (hand-off to the system installer, which asks the user). Release format and procedure: `docs/RELEASING.md`.
The trust model is in `docs/SECURITY.md`.

The updater never touches the database or any cycle data, works the same whether the app was just unlocked or not, and has
no background work: there is no scheduled check and no service.

## Release build

The `release` build type is deliberately unconfigured: no signing configuration and no credentials in the repository,
and no shrinking yet (R8 rules for Room and SQLCipher must be written and tested on a device first).
`./gradlew assembleRelease` produces `app-release-unsigned.apk`, which cannot be installed until it is signed outside
the repository. Release builds are not debuggable. How to sign and publish one: `docs/RELEASING.md`.
