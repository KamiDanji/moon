#!/usr/bin/env bash
# Prints the Keystore security level Android actually reports for Moon's key types on the connected device.
# Run it on a PHYSICAL device to verify hardware backing; an emulator reports "Software", which proves nothing.
# Uses throw-away test keys with their own aliases; it never touches Moon's real keys or data.
# The biometric-key line appears only if the device has an enrolled strong biometric.
set -u
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/.."
adb shell getprop ro.product.model | tr -d '\r' | sed 's/^/device: /'
adb shell getprop ro.kernel.qemu | tr -d '\r' | grep -q 1 && echo "NOTE: this is an emulator; results are not evidence of hardware-backed keys."
adb logcat -c
./gradlew :core:security:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.kamidanji.moon.core.security.keystore.KeystoreKeysTest --console=plain -q || exit 1
adb logcat -d -s MoonKeystoreReport | sed 's/^.*MoonKeystoreReport: //'
echo "Levels: Software | TrustedEnvironment (TEE) | StrongBox. Only the last two are hardware-backed."
