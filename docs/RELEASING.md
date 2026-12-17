# Releasing Moon

Moon updates itself from GitHub Releases (see `docs/ARCHITECTURE.md`, *Updates*, and `docs/SECURITY.md`, *Updates*).
This page is the procedure for publishing a release the app will accept. The commands below were run end to end with a
throw-away key while writing this page; nothing here is committed with real credentials, and nothing should be.

## The rules the app enforces

A release is offered to users only if **all** of this holds. Anything else is ignored or reported as invalid.

| Rule | Detail |
|---|---|
| Tag | Exactly `vX.Y.Z` (digits only, no leading zeros, no suffix such as `-rc1`). |
| State | Published: not a draft, not marked *pre-release*. The app asks for GitHub's "latest" release. |
| Assets | Exactly one `moon-X.Y.Z.apk` and exactly one `moon-X.Y.Z.apk.sha256`, where `X.Y.Z` is the tag. |
| Sizes | APK at most 150 MB, checksum file at most 1 KB. |
| Checksum file | One line: `<64 hex>` or `<64 hex>  moon-X.Y.Z.apk` (`sha256sum` format). UTF-8, no BOM. |
| Version | The APK's `versionName` equals `X.Y.Z`, and both `versionName` and `versionCode` are higher than the installed app's. |
| Package | `dev.kamidanji.moon`. |
| Signer | Signed with **the same key** as the installed app. |
| Notes | The release description is shown as plain text (no Markdown rendering, no links), up to 4,000 characters. |

Never edit or replace the assets of a release after publishing it. Publish a new version instead.

## One-time: the release key

Everything depends on this key. **If it is lost or replaced, no installed copy can ever update again**, and users would
have to uninstall (which erases their data: there is no backup by design). If it leaks, anyone holding it can ship an
update that Moon accepts.

Create it once, outside the repository:

```
keytool -genkeypair -v -keystore moon-release.jks -alias moon-release \
        -keyalg RSA -keysize 4096 -validity 10000
```

- Choose a strong password and keep it in a password manager.
- Keep **at least two copies** of the `.jks` file in separate secure places (for example an encrypted drive and an
  encrypted offline backup). Test that a copy opens: `keytool -list -keystore <copy>`.
- Never commit it, never put the passwords in a file in the repository, never paste them into an issue or chat.
- Record the certificate fingerprint so you can recognise the key later:
  `keytool -list -v -keystore moon-release.jks -alias moon-release` (the SHA-256 line).
- The repository deliberately has no `signingConfig`. Signing is done by hand on the finished APK (below), so the
  Gradle build never sees the key.

### Key in use

Moon releases are signed with the existing UniversalCast release key (PKCS12, alias `universalcast`, 2048-bit RSA, valid until
9 Aug 2029). Its certificate SHA-256 is `31:80:04:3A:D5:96:AE:47:07:32:2F:71:C3:AD:1E:01:D2:EB:B8:29:E8:95:32:91:6E:98:F3:D3:32:EC:BB:AE`;
every Moon release must verify with exactly this fingerprint. Use that alias wherever this page says `moon-release`. The key is shared
with another app, so a leak would compromise both. The certificate expires in 2029: Android still installs over an expired
certificate, but plan a move to a longer-lived key before then. Keep the key and its passwords out of the repository.

### The first signed release and existing installs

Builds installed from Android Studio or `installDebug` are signed with a *debug* key. Moon will not update a debug-signed
install to a release-signed APK (the signers differ, and Android would refuse it too). The first release-signed build must
be installed on a clean phone, or over a debug install only after uninstalling it (which deletes that install's data).
Plan for this before relying on updates on a phone that holds real data.

## Each release

1. **Bump the version** in `app/build.gradle.kts`: `versionName = "X.Y.Z"` (strict three numbers) and a `versionCode`
   higher than every previous release. Commit it.

2. **Verify.** All of these must pass; do not publish on a failure.

   ```
   ./gradlew assembleDebug assembleRelease testDebugUnitTest :core:common:test :domain:test :core:updater:test \
             check lintDebug lintRelease compileDebugAndroidTestKotlin
   ./gradlew connectedDebugAndroidTest        # on an emulator or device
   ```

   `check` runs the architecture, plaintext-database, logging and network-confinement guards.

3. **Build** the unsigned release: `./gradlew assembleRelease`. The output is
   `app/build/outputs/apk/release/app-release-unsigned.apk` (already zip-aligned; confirm with
   `zipalign -c 4 <apk>` if you like).

4. **Sign** a copy named for the release, using `apksigner` from the Android SDK's `build-tools`:

   ```
   cp app/build/outputs/apk/release/app-release-unsigned.apk moon-X.Y.Z.apk
   apksigner sign --ks /secure/path/moon-release.jks --ks-key-alias moon-release moon-X.Y.Z.apk
   apksigner verify --verbose --print-certs moon-X.Y.Z.apk
   ```

   `apksigner` prompts for the passwords. Check that it prints `Verifies`, exactly one signer, and **the certificate
   SHA-256 you recorded** for the release key.

5. **Write the checksum file.** The file must be plain UTF-8:

   ```
   sha256sum moon-X.Y.Z.apk > moon-X.Y.Z.apk.sha256            # Git Bash / Linux / macOS
   ```
   ```
   # PowerShell 7 (Windows PowerShell 5's ">" writes UTF-16, which Moon rejects; use WriteAllText there)
   $h = (Get-FileHash -Algorithm SHA256 moon-X.Y.Z.apk).Hash.ToLower()
   [IO.File]::WriteAllText("moon-X.Y.Z.apk.sha256", "$h  moon-X.Y.Z.apk`n")
   ```

6. **Tag and publish** on GitHub. The tag must point at the commit you built from.

   ```
   git tag vX.Y.Z && git push origin vX.Y.Z
   gh release create vX.Y.Z moon-X.Y.Z.apk moon-X.Y.Z.apk.sha256 \
      --title "Moon X.Y.Z" --notes-file notes.txt --latest
   ```

   Write `notes.txt` as short plain text (for example `- Fixed the calendar month header.` lines). Do not tick
   *pre-release* and do not leave it as a draft.

7. **Test the update before telling anyone**, on a device that has the previous *release-signed* version installed:
   Settings → App updates → Check → Download → Install, then confirm the new version number shows and the logged data is
   still there. Also confirm the downloaded file's checksum yourself:
   `curl -L -o x.apk <release asset url> && sha256sum x.apk`.

## If something goes wrong

- **The app says "isn't in the format Moon expects":** the tag, asset names, sizes or draft/pre-release state broke a rule in
  the table above. Fix by publishing a corrected new version, not by editing assets in place.
- **"isn't a valid update (wrong version or signature)":** the APK was signed with a different key, or its `versionName` /
  `versionCode` did not increase.
- **"didn't pass its safety check":** the downloaded bytes did not match the `.sha256` file, or the sizes disagreed.
- **A bad release is already out:** publish a higher fixed version; that is the only thing that repairs phones that already
  installed it. Marking the bad release as a *pre-release* (or deleting it) stops new downloads, because the app then sees
  the previous release as "latest" and ignores it as not newer, but it does nothing for phones that already updated.

## What is still unverified

The whole path (a real signed release on GitHub, found, downloaded, verified and installed over an older release-signed
build on a real phone) has not been run, because no signed release exists yet. Every piece of it has been tested
separately (see `docs/SECURITY.md`, *What has been verified*). Step 7 above is the end-to-end test.
