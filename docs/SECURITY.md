# Moon security

Moon is a private, local-first app. One person records another person's cycle data on one device.
There is no account, no server, no `INTERNET` permission, no analytics and no backup (`allowBackup=false`,
all extraction domains excluded). The security goal is: **if someone gets the phone or a copy of the app's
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
copy; the PIN, the database key and the encryption are untouched. Settings cannot change the PIN, lock, unlock or erase.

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

**Out of scope (not defended, stated plainly):**
- **A rooted or compromised device, or an attacker running code as the app.** App-level authentication can be bypassed by hooking the app (for example skipping the PIN check or reading the key from memory while unlocked). Android Keystore protects key material from extraction, but not from being *used* by code running inside the app's process.
- **The key is in memory while unlocked.** SQLCipher keeps the passphrase array referenced for the database's lifetime (every pooled connection re-keys from it), so it cannot be wiped early. Moon zeroes its copy when the database closes. The JVM may also have made copies that cannot be wiped (garbage collector, strings). A memory dump of an unlocked app can reveal the key.
- **Tampering with the throttle file** by someone who can write the app's private directory (that already implies root or app compromise).
- **A short PIN protects little against an attacker who can run the verifier offline with the device's Keystore.** The pepper key cannot be extracted, so offline guessing needs the device, but code execution on the device would allow fast guessing. This is why the PIN is a gate on a random key, not the key itself, and why the minimum is 6 digits.
- **Notes are typed with the system keyboard.** Moon turns autocorrect off for the note field but cannot stop a
  keyboard app from keeping personalised suggestions. The PIN never goes through the keyboard (Moon's own keypad).
- **Biometric weakness:** anyone who can pass the phone's strong-biometric check (for example by holding the phone to the owner's finger) can unlock Moon and set a new PIN. That is the intended recovery path.
- **Hardware backing.** Keystore keys use StrongBox when the device has it, otherwise the TEE, otherwise software. Moon reads the level Android reports; it does not assume hardware.

## What has been verified, and where

All security tests so far ran on an **Android emulator (API 36), where the Keystore reports `Software`**. That is not
evidence of hardware-backed protection.

- Encryption: `EncryptedDatabaseTest` (instrumented) proves the file is not plain SQLite, opens only with the right key, and that the key array is zeroed on close.
- Key manager, throttle, codecs, PIN verifier, lock lifecycle: unit and instrumented tests, with deliberate-breakage checks for the critical lines.
- Biometrics: scripted-authorizer tests for every failure path, plus real BiometricPrompt runs with an emulated fingerprint (right finger, wrong finger and Back, and invalidation after enrolling another fingerprint) driven by `scripts/biometric-emulator-test.sh`. Those host-driven tests are reported as *skipped* in a plain `connectedAndroidTest` run.
- `FLAG_SECURE`: `WindowSecurityTest`.

**Not verified:** behaviour on any physical device (hardware-backed or StrongBox keys, real fingerprint/face hardware, real PBKDF2 timing and its calibration scale-up); the process-lifecycle observer driving auto-lock end to end (needs UI); a real process kill (simulated with a second container over the same files).

### Checking a physical device

Connect the device with USB debugging and run:

```
scripts/keystore-level-report.sh
```

It runs the Keystore tests with throw-away keys (never Moon's real keys) and prints the level Android reports for each key type:
`Software`, `TrustedEnvironment` or `StrongBox`. Only the last two are hardware-backed. It prints a warning if the device is an emulator.

## Emulator setup for the biometric tests

`scripts/biometric-emulator-test.sh` needs an emulator with a screen-lock PIN and one enrolled fingerprint (setup commands are in the script header). Wrong-finger touches left running can put the virtual sensor into a lockout (an `adb reboot` clears it), and Android allows at most five fingerprints, so the invalidation test needs a spare slot.
