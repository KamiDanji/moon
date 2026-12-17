# Moon security

Moon is a private, local-first app. One person records another person's cycle data on one device.
There is no account, no server of ours and no analytics. Android's own backup is off (`allowBackup=false`,
all extraction domains excluded); the only copy of the data that leaves the app is the encrypted file the user
chooses to export, described under [Encrypted backup](#encrypted-backup). The app holds the `INTERNET` permission for one purpose only: the opt-in update
check described under [Updates](#updates), which sends no user data. The security goal is: **if someone gets the phone or a copy of the app's
files, they cannot read the data without the PIN or an enrolled biometric.**

## What is protected, and how

| Item | Protection |
|---|---|
| Database | Room on SQLCipher (`net.zetetic:sqlcipher-android`), AES-256. No plaintext fallback exists: if the database cannot be opened with the key, the app locks and reports failure. It never deletes or replaces the file. |
| Database key | 32 random bytes from `SecureRandom`. **Never derived from the PIN.** Stored only as wrapped blobs. Held in memory only while the app is unlocked. |
| PIN path | The key is wrapped with an Android Keystore AES-256-GCM key (`pin.wrap`). The PIN is checked separately: PBKDF2-HMAC-SHA256 (>= 210,000 iterations, calibrated toward ~250 ms, stored with the salt) whose output is passed through a Keystore HMAC key (`pin.pepper`) so a copied verifier file cannot be brute-forced off the device. Constant-time comparison. |
| Biometric path (optional) | A second Keystore AES-256-GCM key (`bio.wrap`) that needs a fresh strong-biometric authentication for every use (BiometricPrompt + CryptoObject) and is invalidated when biometrics change. It wraps the same database key. Independent of the PIN path in both directions. |
| Records | `noBackupFilesDir/moon-security/`, written atomically: `db-key.pin.v1`, `db-key.bio.v1`, `pin-verifier.v1`, `throttle.v1`, `autolock.v1`. Each blob binds its purpose as GCM associated data, so a PIN blob cannot be replayed as a biometric one. Nothing sensitive is in DataStore or SharedPreferences. |
| Screen | `FLAG_SECURE` on the main window: no screenshots, no screen recording, blank recents thumbnail. |
| Logs | No logging of any kind in `core:security` or `core:database`; a build guard (`verifyNoSensitiveLogging`) enforces it. |

## PIN rules and throttling

- 6-12 digits. All-identical digits and straight ascending/descending runs are rejected. No 4-digit PINs.
- Each attempt is counted and written to disk **before** the PIN is checked, so killing the process mid-check does not avoid the count.
- Failures 1-4 are free. Then lockouts: 5 -> 30 s, 6 -> 1 min, 7 -> 5 min, 8 -> 15 min, 9 and more -> 1 h.
- Lockouts use the monotonic clock and the boot count; after a reboot the full stored lockout is re-imposed. A corrupt throttle file fails safe into a 30 s lockout.
- There is no automatic wipe after failed attempts.
- Biometric attempts are not counted here; Android applies its own biometric lockout.

## Locking

Auto-lock: 1 minute in the background (default) or immediately. A timer plus a monotonic-clock check on
return, so a frozen process cannot stay unlocked. Locking wipes the in-memory key and closes the database.
A `lock()` that arrives while an unlock is in flight wins.

Settings can turn biometric unlock on or off and change the auto-lock delay, through the `SecuritySettings`
interface. Turning biometrics on checks availability first, needs one successful biometric, and is re-checked
afterwards (a bare success code is not trusted). Turning it off removes only the biometric key and its wrapped
copy; the PIN, the database key and the encryption are untouched. Settings cannot lock, unlock, erase or reset.

### Changing the PIN

Settings → Security → Change PIN. Three entries on Moon's own keypad: the current PIN, the new PIN, the new PIN again.

- The current PIN is verified by the key manager under the normal throttle, so wrong guesses here count toward the same
  lockouts as on the lock screen. It cannot be used to guess the PIN faster, and it needs the app to be unlocked already.
- Only the PIN verifier is replaced (fresh salt, freshly calibrated iteration count). The database key, its wrapped copies
  and biometric unlock are untouched, so the data stays readable and biometrics keep working.
- The new PIN follows the PIN rules and must differ from the current one. Those two refusals cost no attempt. The PIN rules
  live only in the key manager; the screen shows its reason and never re-implements the rules.
- Digits are held in character arrays that are zeroed after the call returns, on cancel, on going back and when the screen
  is left. Leaving the app or the Settings tab closes the flow and wipes what was typed. The UI state carries only the number
  of digits. The page replaces the Settings list inside the same window, so `FLAG_SECURE` still applies (a dialog would be a
  separate window without it).
- A failed or refused change leaves the old PIN working. After a success the app stays unlocked.

## Forgotten PIN, lost keys, and reset

- **Forgotten PIN, biometrics enabled:** unlock with a biometric, then set a new PIN. This permission exists only in the session just unlocked by a biometric, is single-use, and ends on lock. Android device credentials (phone PIN/pattern) are deliberately **not** accepted anywhere.
- **Forgotten PIN, no usable biometric:** the only way forward is erase-and-reset. The UI must warn that this destroys all data irreversibly.
- **Biometrics changed in system settings:** the biometric key is permanently invalidated. Moon removes it and falls back to the PIN. The user can re-enable biometrics from settings. If the PIN is also forgotten, erase-and-reset is the only option.
- **Missing or corrupt keys or records (for example restored to another device):** the app enters `RecoveryRequired`. Nothing is ever regenerated silently, and a new key is never started over an existing database.
- **Erase-and-reset needs no PIN, by design.** Someone holding an unlocked or even locked phone with Moon installed can destroy the data but not read it. The alternative (no way out of a forgotten PIN without biometrics) was judged worse for this app. The UI must make the consequence unmistakable.

## Threat model

**In scope (defended):**
- Lost or stolen phone, app locked: files and database are encrypted; the key cannot be unwrapped without the PIN check or a biometric success.
- Copying the app's files off the device (adb backup, file extraction, forensic image of data without the Keystore): the database key is only available wrapped by Keystore keys that do not leave the device; the PIN verifier is peppered by a Keystore key.
- Casual access to an unlocked phone: auto-lock, `FLAG_SECURE`, and throttled PIN entry.
- Shoulder-surfers and screenshots: `FLAG_SECURE`.
- A tampered or substituted update (network attacker, corrupted download, wrong or malicious APK): see [Updates](#updates).

**Out of scope (not defended, stated plainly):**
- **A rooted or compromised device, or an attacker running code as the app.** App-level authentication can be bypassed by hooking the app (for example skipping the PIN check or reading the key from memory while unlocked). Android Keystore protects key material from extraction, but not from being *used* by code running inside the app's process.
- **The key is in memory while unlocked.** SQLCipher keeps the passphrase array referenced for the database's lifetime (every pooled connection re-keys from it), so it cannot be wiped early. Moon zeroes its copy when the database closes. The JVM may also have made copies that cannot be wiped (garbage collector, strings). A memory dump of an unlocked app can reveal the key.
- **Tampering with the throttle file** by someone who can write the app's private directory (that already implies root or app compromise).
- **A short PIN protects little against an attacker who can run the verifier offline with the device's Keystore.** The pepper key cannot be extracted, so offline guessing needs the device, but code execution on the device would allow fast guessing. This is why the PIN is a gate on a random key, not the key itself, and why the minimum is 6 digits.
- **Notes are typed with the system keyboard.** Moon turns autocorrect off for the note field but cannot stop a
  keyboard app from keeping personalised suggestions. The PIN never goes through the keyboard (Moon's own keypad).
- **Biometric weakness:** anyone who can pass the phone's strong-biometric check (for example by holding the phone to the owner's finger) can unlock Moon and set a new PIN. That is the intended recovery path.
- **A compromised release-signing key or GitHub account.** Whoever holds the signing key can ship an update the app will accept. The checksum is published next to the APK on the same GitHub release, so it guards against corruption, not against someone who controls the release. Protect the key (see `docs/RELEASING.md`).
- **A lost release-signing key.** Android refuses an update signed by a different key, and so does Moon. Users would have to uninstall and reinstall, which erases their data (Android's own backup is off by design; a user who exported an encrypted backup can restore it after reinstalling).
- **Hardware backing.** Keystore keys use StrongBox when the device has it, otherwise the TEE, otherwise software. Moon reads the level Android reports; it does not assume hardware.

## Encrypted backup

The user can export every logged day to a file and restore it later (Settings → Backup). This is the only way data
leaves the app, and it happens only when the user does it.

**File.** `MOONBKUP` header (format version, KDF id, iteration count, 16-byte random salt, 12-byte random nonce) followed
by AES-256-GCM ciphertext and tag. The header is authenticated as GCM associated data. The key is PBKDF2-HMAC-SHA256
of the Unicode-normalised (NFKC) backup password, 600,000 iterations by default. A fresh salt and nonce are drawn for
every export. The plaintext is JSON with the logged days only: no PIN, biometric state, auto-lock setting, keys or
timestamps. The format is frozen by a fixed fixture file that must keep opening and re-encoding byte for byte.

**Password.** A separate backup password, 10 to 128 characters, not a single repeated character, asked twice. It is
independent of the PIN. The PIN never encrypts a backup and the backup password never unlocks the app.

**Import.** The file is read with a 32 MiB cap. The iteration count must be within 100,000 to 2,000,000 before any key
stretching, so a hostile header cannot burn the CPU. After authentication the JSON is validated strictly (unknown
fields, wrong types, bad or duplicate dates, unknown symptom or mood ids, oversize notes and more than 50,000 days are all
rejected) and the whole backup is refused if anything is wrong. Nothing changes until the user ticks the warning and
confirms; then everything is replaced in one database transaction (all or nothing, checked by forcing a failure
mid-transaction). Import replaces, it never merges. PIN and settings are untouched.

**Export safety.** After writing, the file is read back and compared byte for byte; on any mismatch or error it is
deleted and the user is told nothing was saved.

**Handling of the password.** It is typed into secure text fields, copied once into a `CharArray` that is zeroed when
the call returns, and wiped when the user cancels, leaves the app, or the app locks. Nothing is logged. An opened
backup waiting for confirmation is held decrypted in memory only until confirm, back, cancel, leaving the app, or
locking. Auto-lock normally fires the moment the app is backgrounded, but the system file picker puts Moon in the
background; while it is open the lock waits at least two minutes, ends as soon as the picker returns, and is void after
five minutes. It never shortens a longer setting.

**What this does not protect (stated plainly):**
- **A forgotten backup password cannot be recovered by anyone**, including us. The UI says so before and after export.
- **The file is only as strong as the password.** Anyone who gets the file can guess offline; 600,000 PBKDF2 rounds slow
  that but do not stop a weak password. The file is still sensitive: keep it somewhere you trust.
- **The backup password goes through the system keyboard**, so a keyboard app could keep it. Moon turns autocorrect off
  and uses secure fields, but cannot control the keyboard.
- **Copies in memory that cannot be wiped:** the normalised password String made for key derivation, and anything the
  JVM or the keyboard copied. A memory dump while the flow is open could reveal them.
- **Where the file goes is the user's choice.** Moon asks Android's file picker; what a cloud or USB provider does with
  the file afterwards is outside Moon.
- **A backup is a snapshot.** Restoring an old backup replaces newer entries, after a clear warning.

## Reminders

Two optional local reminders, both **off until the user turns them on** (Settings → Reminders): a daily "log your
day" nudge at a chosen time, and a "period may start soon" heads-up at 09:00, one to three days before the estimate.
Nothing leaves the phone; there is no server, push service or account.

- **What a notification says.** Only "Time to log your day." or "Your period may start soon." Every notification and
  its channel are `VISIBILITY_SECRET`, so nothing shows on the lock screen, and there is no badge. Tapping one opens
  Moon, which still asks for the PIN.
- **The stored record is encrypted.** An alarm can fire while Moon is locked and the database is closed, so the
  alarm path cannot read it. It reads a small record instead: the choices plus cycle-derived dates (last logged day,
  estimated start). Because those dates reveal cycle data, the record is sealed with AES-256-GCM under the same
  Keystore wrap key (no user authentication, so it works while locked), with a fresh IV per write, the file name bound
  as authenticated data, and a layout check on read; a missing, foreign or damaged record reads as "nothing set".
  It is deleted by erase-and-reset like every other store. This is weaker than the database: the key is usable
  without the PIN, so someone who can run code as Moon on an unlocked-boot phone could read the dates. That is
  inside the out-of-scope "compromised device" case.
- **Permission.** `POST_NOTIFICATIONS` is requested only when the user turns a reminder on, after a plain
  explanation. If it is refused or blocked, the reminder stays off and Moon points to Android's notification
  settings. `RECEIVE_BOOT_COMPLETED` is declared only to re-arm alarms after a reboot, app update or clock/time-zone
  change; the receiver is not exported.
- **Inexact alarms only.** Moon never asks for exact-alarm permission (`SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM`).
  Alarms use `setAndAllowWhileIdle`, so they can arrive minutes late, and a phone's battery-saving rules can delay
  or skip them. `verifyReminderConfinement` fails the build if any exact-alarm call or permission appears, or if
  `AlarmManager` is used outside the one scheduling file.
- **Logging.** The reminder code is covered by `verifyNoSensitiveLogging`; it logs nothing.
- **Estimate.** Described as an estimate on Home and in the card. It needs three logged period starts (two complete
  cycles), ignores cycle gaps outside 15–90 days, and makes no fertility or ovulation claim. It is not medical advice.
- **Not defended:** a reminder tells anyone who sees the notification (when the phone is unlocked or notification
  previews are changed in system settings) that the app exists; the generic wording keeps it to that.

## Updates

The update check is the only network use. It exists in `:core:updater` and nowhere else (`verifyNetworkConfinement`).

**What it sends.** One HTTPS GET to `api.github.com` for the latest release, and GETs for the release's asset files. No
cookies, no tokens, no identifiers: only a fixed `User-Agent: Moon-Updater`. Nothing from the user's data is ever sent,
and the updater has no access to the database. GitHub necessarily sees the phone's IP address.

**When.** Only after the user presses a button (check, download, install). No schedule, no background service, nothing
at app start.

**Transport.** HTTPS only, default port, no credentials in URLs, system CAs only (no user-added CAs, no cleartext, no
certificate pinning: pinning would lock everyone out when GitHub rotates certificates). Every URL, including every
redirect hop, must be on an exact-match host allow-list (`api.github.com`, `github.com`,
`release-assets.githubusercontent.com`, `objects.githubusercontent.com`). Redirects are followed manually, at most 5.

**Release format.** The tag must be exactly `vX.Y.Z`; drafts and pre-releases are ignored; the release must contain exactly
`moon-X.Y.Z.apk` and `moon-X.Y.Z.apk.sha256`, and their download URLs must equal the URL the app builds itself from the
tag. Sizes are capped (APK 150 MB, checksum 1 KB, API response 1 MB) by header and by counting the bytes actually read.
Release notes are shown as plain text with control characters removed.

**Verification before anything is offered for install**, in this order, deleting the file on any failure:
1. SHA-256 of the downloaded bytes equals the published checksum (the checksum file must name this APK, if it names a file).
2. The APK's package name equals the installed app's.
3. The APK's version equals the advertised release version, and is strictly newer than the installed one by both
   `versionName` and `versionCode` (no downgrades).
4. The APK's signing certificates are exactly the installed app's signing certificates (and non-empty).

**Install.** The verified file is streamed into a `PackageInstaller` session while being hashed again; the session is
committed only if the hash still matches. Android then shows its own confirmation, and "install unknown apps" must have
been allowed for Moon by the user. The receiver for the result is not exported. Moon never installs silently.

**What each safeguard is for.** The signing-certificate match (checked by Moon, and again by Android) is what stops a
forged update. The checksum catches corrupted or truncated downloads but, being hosted next to the APK, does not stop
someone who controls the release. HTTPS and the host allow-list stop network attackers.

**Consequence for key management.** Updates only work between builds signed with the same key. A phone running a
debug-signed build cannot update to a release-signed one: Moon rejects it (and so would Android). See `docs/RELEASING.md`.

## What has been verified, and where

All security tests so far ran on an **Android emulator (API 36), where the Keystore reports `Software`**. That is not
evidence of hardware-backed protection.

- Encryption: `EncryptedDatabaseTest` (instrumented) proves the file is not plain SQLite, opens only with the right key, and that the key array is zeroed on close.
- Key manager, throttle, codecs, PIN verifier, lock lifecycle: unit and instrumented tests, with deliberate-breakage checks for the critical lines.
- Biometrics: scripted-authorizer tests for every failure path, plus real BiometricPrompt runs with an emulated fingerprint (right finger, wrong finger and Back, and invalidation after enrolling another fingerprint) driven by `scripts/biometric-emulator-test.sh`. Those host-driven tests are reported as *skipped* in a plain `connectedAndroidTest` run.
- `FLAG_SECURE`: `WindowSecurityTest`.
- Change PIN: key-manager tests for every result; settings-layer and ViewModel tests with deliberate-breakage checks (including that the arrays are zeroed after every kind of outcome and not touched while the call runs); `ChangePinUiTest` drives the real screen over a real encrypted database on the emulator: the old PIN stops working, the new one unlocks, data survives, wrong/weak/same/mismatched entries, a real lockout that disables the keypad, and backgrounding or switching tabs wiping the entry.
- Encrypted backup: format, KDF/cipher, tamper, truncation, hostile headers, strict validation and a locked v1 fixture
  by JVM tests (46 in `:core:backup`) with deliberate-breakage checks; the same file format opens on the emulator and
  reproduces byte for byte. `BackupManager` (export read-back, two-step import, pending-backup lifecycle, error mapping)
  and the repository `replaceAll` (including a forced mid-transaction failure that rolls back the delete) are covered by
  unit and emulator tests with deliberate-breakage checks. `BackupUiTest` drives the real Settings screens over a real
  encrypted database; the system file picker is replaced by a fake registry because it is another app. **Not verified:**
  a real picker with Drive or USB providers, TalkBack, key-stretching time on a physical phone.
- Updater: release parsing, version rules, checksum parsing, package verification, the HTTP client (host allow-list, redirects, size caps, cancellation) and the download/verify manager are covered by JVM tests with scripted connections (no sockets) and deliberate-breakage checks. `UpdateAndroidTest` reads versions and signing certificates from a real APK on the emulator and drives a real `PackageInstaller` session up to the system confirmation (then cancels). `verifyNetworkConfinement` was checked by injecting violations. The client was also run against live GitHub for the release API, a redirected asset download and a refused wrong size.

- Reminders: the prediction rules (16 JVM tests), the planner (35 JVM tests including New York and Tokyo zones and DST
  changes), the record codec (12) and `ReminderService` (26 unit tests with fakes) have deliberate-breakage checks.
  Emulator tests cover the encrypted store over the real Keystore, real `AlarmManager` arming and cancelling, a real
  alarm waking the receiver and posting the notification (3 seconds ahead), the secret-visibility notification, the
  non-exported receiver, no exact-alarm permission, and the Settings card (`RemindersUiTest`). The guard was checked by
  injecting violations. **Not verified:** boot, app-update, time-change and time-zone re-arm on a device (the shell
  cannot send those broadcasts to the app; `rearm()` is unit-tested and the receiver's filters are checked); the real
  system permission dialog and the blocked path; delivery on a physical phone, after a reboot, and under battery
  optimisation; TalkBack; how close the estimate is in practice.

**Not verified:** a real update installed end to end from a signed GitHub release (needs a published, signed release); behaviour on any physical device (hardware-backed or StrongBox keys, real fingerprint/face hardware, real PBKDF2 timing and its calibration scale-up); the process-lifecycle observer driving auto-lock end to end (needs UI); a real process kill (simulated with a second container over the same files).

### Checking a physical device

Connect the device with USB debugging and run:

```
scripts/keystore-level-report.sh
```

It runs the Keystore tests with throw-away keys (never Moon's real keys) and prints the level Android reports for each key type:
`Software`, `TrustedEnvironment` or `StrongBox`. Only the last two are hardware-backed. It prints a warning if the device is an emulator.

## Emulator setup for the biometric tests

`scripts/biometric-emulator-test.sh` needs an emulator with a screen-lock PIN and one enrolled fingerprint (setup commands are in the script header). Wrong-finger touches left running can put the virtual sensor into a lockout (an `adb reboot` clears it), and Android allows at most five fingerprints, so the invalidation test needs a spare slot.
