#!/usr/bin/env bash
# Local test run: an Android TV emulator at 1080p (the stick's screen), then install.sh against it,
# so changes are checked on the computer before they go to the Fire TV. On Windows it is Android 9,
# the stick's version; Apple-silicon Macs have no TV image older than Android 12, so there it is 12.
#   ./emulator.sh            create the emulator once, start it if needed, build and install Home
#   ./emulator.sh --stop     shut the emulator down
# Needs the SDK's emulator and the system image named below (sdkmanager), JAVA_HOME, and ADB (path to
# adb). Windows also needs Windows Hypervisor Platform turned on.
# Fire OS parts have nothing to act on here: there is no Amazon home for Guard to replace, and no FanCode.
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "${BASH_SOURCE[0]}")"

case "$(uname -s)" in
  Darwin)
    SDK=${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}
    EMULATOR=$SDK/emulator/emulator AVDMANAGER=$SDK/cmdline-tools/latest/bin/avdmanager
    IMAGE="system-images;android-31;android-tv;arm64-v8a" AVD_HOME=$HOME/.android/avd ;;
  *)
    SDK=${ANDROID_SDK_ROOT:-$LOCALAPPDATA/Android/Sdk}
    EMULATOR=$SDK/emulator/emulator.exe AVDMANAGER=$SDK/cmdline-tools/latest/bin/avdmanager.bat
    IMAGE="system-images;android-28;android-tv;x86" AVD_HOME=${USERPROFILE:-}/.android/avd ;;
esac
AVD=firetv
SERIAL=emulator-5554
ADB=${ADB:-adb}
adb_() { "$ADB" -s "$SERIAL" "$@"; }

if [[ ${1:-} == --stop ]]; then
  adb_ emu kill >/dev/null 2>&1 || true
  echo "emulator stopped"
  exit 0
fi

if ! "$EMULATOR" -list-avds | tr -d '\r' | grep -qx "$AVD"; then
  echo no | "$AVDMANAGER" create avd -n "$AVD" \
    -k "$IMAGE" -d tv_1080p >/dev/null
  # The stick has about 1 GB; give the emulator a little more so it boots quickly.
  cfg="$AVD_HOME/$AVD.avd/config.ini"
  { grep -v '^hw.ramSize=' "$cfg"; echo 'hw.ramSize=1536'; } > "$cfg.new" && mv "$cfg.new" "$cfg"
  echo "created emulator $AVD (1080p TV)"
fi

if ! "$ADB" devices | grep -q "^$SERIAL"; then
  "$EMULATOR" -avd "$AVD" -no-snapshot-save -no-boot-anim -gpu auto >/dev/null 2>&1 &
  echo "starting emulator..."
  "$ADB" -s "$SERIAL" wait-for-device
  until [[ $(adb_ shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; do sleep 2; done
  echo "emulator booted"
fi

# The stick runs on IST. -timezone is ignored when the emulator boots from a snapshot, so set it
# through the alarm service (setTimeZone), which the shell may call.
adb_ shell service call alarm 3 s16 Asia/Kolkata >/dev/null

ADB_SERIAL=$SERIAL bash install.sh
# Guard only replaces Amazon's home. Here Google's TV launcher would take HOME back, so switch it
# off: this is a throwaway test device, never the Fire TV.
adb_ shell pm disable-user --user 0 com.google.android.tvlauncher >/dev/null 2>&1 || true
adb_ shell am start -n com.siddh.home/.Home >/dev/null
