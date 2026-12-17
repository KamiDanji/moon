#!/usr/bin/env bash
# Runs Moon's real-BiometricPrompt instrumented tests on an Android EMULATOR.
#
# Prerequisites (one-time, on the emulator): a screen lock PIN and one enrolled fingerprint
#   adb shell locksettings set-pin "$EMU_PIN"
#   Settings > Security > Fingerprint, then `adb emu finger touch 1` until it says "Fingerprint added".
# This script only works against an emulator (it uses `adb emu finger`). Results from an emulator say nothing
# about hardware-backed biometrics on a physical device; see docs/SECURITY.md.
#
# If a run is interrupted while wrong-finger touches are being sent, the sensor can end up in Android's biometric
# lockout, in which case every prompt fails immediately. Rebooting the emulator (`adb reboot`) clears it.
#
# Usage: scripts/biometric-emulator-test.sh [right|wrong|invalidation|all]   (default: all)
set -u
export MSYS_NO_PATHCONV=1
EMU_PIN="${EMU_PIN:-1357}"
PKG="dev.kamidanji.moon.core.security.test"
RUNNER="$PKG/androidx.test.runner.AndroidJUnitRunner"
T="dev.kamidanji.moon.core.security.keystore"
cd "$(dirname "$0")/.."
TMP="${TMPDIR:-${TEMP:-/tmp}}"
toucher_pid=""

stop_toucher() { [ -n "$toucher_pid" ] && kill "$toucher_pid" 2>/dev/null; toucher_pid=""; }
trap stop_toucher EXIT

adb emu avd name >/dev/null 2>&1 || { echo "No emulator found. This script drives an emulated fingerprint sensor."; exit 2; }

wake_and_unlock() {
  adb shell svc power stayon true
  adb shell settings put system screen_off_timeout 1800000
  adb shell input keyevent KEYCODE_WAKEUP
  sleep 1
  adb shell input swipe 540 2000 540 600 200
  sleep 1
  if adb shell dumpsys window | grep -q "mDreamingLockscreen=true\|isStatusBarKeyguard=true\|showing=true"; then
    adb shell input text "$EMU_PIN"; adb shell input keyevent KEYCODE_ENTER; sleep 2
  fi
}

touch_loop() { # $1 finger id, $2 seconds between touches, $3 initial delay (default 0)
  ( sleep "${3:-0}"; while true; do adb emu finger touch "$1" >/dev/null 2>&1; sleep "$2"; done ) &
  toucher_pid=$!
}

tap_text() { # tap the first UI element with this exact text
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb shell cat /sdcard/ui.xml | sed 's/></>\n</g' > "$TMP/ui.txt"
  local line; line=$(grep -i "text=\"$1\"" "$TMP/ui.txt" | head -1)
  [ -z "$line" ] && return 1
  set -- $(echo "$line" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | grep -o '[0-9]*')
  adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}

run() { # $1 label, then am instrument args
  local label="$1"; shift
  echo "=== $label"
  adb shell am instrument -w -r "$@" "$RUNNER" | tr -d '\r' | grep -E "^INSTRUMENTATION_STATUS: (test|class)=|^INSTRUMENTATION_STATUS_CODE|^OK|^FAILURES|Tests run|stack=" | \
    awk '/class=/{c=$0} /test=/{t=$0} /STATUS_CODE: 0/{print "  PASS " t} /STATUS_CODE: -2/{print "  FAIL " t} /STATUS_CODE: -3/{print "  SKIP " t} /STATUS_CODE: -4/{print "  SKIP(assumption) " t} /^OK|^FAILURES/{print}'
}

install() {
  ./gradlew :core:security:installDebugAndroidTest --console=plain -q || exit 1
}

mode="${1:-all}"
if [ "$mode" = invalidation ] || [ "$mode" = all ]; then
  prints=$(adb shell dumpsys fingerprint | grep -o '"count":[0-9]*' | head -1 | grep -o '[0-9]*')
  if [ "${prints:-0}" -ge 5 ]; then
    echo "The sensor already has ${prints} fingerprints (Android's limit is 5), so another cannot be enrolled for the"
    echo "invalidation test. Remove fingerprints in Settings, or create a fresh emulator, and run again."; exit 4
  fi
fi
install
wake_and_unlock

if [ "$mode" = right ] || [ "$mode" = all ]; then
  touch_loop 1 2
  run "right finger (enrolled)" -e class "$T.BiometricRealPromptTest#enableThenUnlockWithARealFingerprintYieldsTheSameDatabaseKey,$T.BiometricRealPromptTest#forgottenPinRecoveryThroughBiometricThenNewPin" -e finger right
  stop_toucher
fi

if [ "$mode" = wrong ] || [ "$mode" = all ]; then
  touch_loop 99 4 6
  run "wrong finger (not enrolled) + Back" -e class "$T.BiometricRealPromptTest#anUnrecognisedFingerNeverUnlocksAndCancelLeavesTheAppLocked,$T.BiometricRealPromptTest#cancellingTheEnrollmentPromptLeavesNoBiometricMaterial" -e finger wrong
  stop_toucher
fi

if [ "$mode" = invalidation ] || [ "$mode" = all ]; then
  touch_loop 1 2
  run "invalidation phase 1: enable with first fingerprint" -e class "$T.BiometricInvalidationTest#phase1_enableBiometricsWithTheFirstFingerprint" -e phase 1
  stop_toucher
  echo "=== enrolling another fingerprint (changes the biometric set)"
  new_id=$(( RANDOM % 80 + 10 ))   # a finger id that is not the enrolled one (1) or the "wrong finger" (99)
  adb shell input keyevent KEYCODE_HOME
  adb shell am force-stop com.android.settings
  adb shell am start -a android.settings.FINGERPRINT_ENROLL >/dev/null; sleep 4
  adb shell input text "$EMU_PIN"; adb shell input keyevent KEYCODE_ENTER; sleep 3
  agreed=""
  for i in 1 2 3 4 5; do   # the intro page must be scrolled to the end before "I agree" appears
    adb shell input swipe 540 1800 540 400 300; sleep 1
    tap_text "I agree" && { agreed=yes; break; }
  done
  [ -n "$agreed" ] || { echo "could not find the enrollment 'I agree' button"; exit 3; }
  sleep 3
  for attempt in 1 2 3; do
    for i in $(seq 1 14); do adb emu finger touch "$new_id" >/dev/null 2>&1; sleep 1.5; done
    tap_text "DONE" && break
    tap_text "TRY AGAIN"; sleep 3; new_id=$(( RANDOM % 80 + 10 ))   # Android sometimes aborts a scripted enrollment: retry
    [ "$attempt" = 3 ] && { echo "enrollment did not finish"; exit 3; }
  done
  sleep 1
  adb shell input keyevent KEYCODE_HOME
  wake_and_unlock
  run "invalidation phase 2: key must now be invalidated" -e class "$T.BiometricInvalidationTest#phase2_afterANewFingerprintWasEnrolled" -e phase 2
fi
