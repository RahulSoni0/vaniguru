#!/usr/bin/env bash
# Create the dedicated demo emulator: a "recycled phone" profile.
#   4 GB RAM, 12 GB storage, 720x1280 @ 320 dpi (= 360x640 dp), host microphone enabled.
#
# Written by hand because this SDK install has no cmdline-tools (no avdmanager).
# Uses whichever Google APIs system image is installed, newest first.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
AVD_DIR="$AVD_HOME/$AVD_NAME.avd"

if [ -d "$AVD_DIR" ]; then
  echo "AVD $AVD_NAME already exists at $AVD_DIR"
  exit 0
fi

case "$(uname -m)" in
  arm64|aarch64) ABI="arm64-v8a"; ARCH="arm64" ;;
  *)             ABI="x86_64";    ARCH="x86_64" ;;
esac

# Prefer a plain Google APIs image (it ships a TTS engine and allows run-as on debug apps).
IMAGE_DIR=""
for api in $(ls "$SDK/system-images" 2>/dev/null | grep -E '^android-[0-9]+$' | sort -t- -k2 -n -r); do
  n="${api#android-}"
  [ "$n" -ge 29 ] || continue
  if [ -d "$SDK/system-images/$api/google_apis/$ABI" ]; then
    IMAGE_DIR="system-images/$api/google_apis/$ABI/"
    TARGET="$api"
    break
  fi
done

if [ -z "$IMAGE_DIR" ]; then
  echo "No google_apis $ABI system image for API 29+ under $SDK/system-images." >&2
  echo "Install one from Android Studio > SDK Manager > SDK Platforms > Show Package Details." >&2
  exit 1
fi

mkdir -p "$AVD_DIR"

cat > "$AVD_HOME/$AVD_NAME.ini" <<EOF
avd.ini.encoding=UTF-8
path=$AVD_DIR
path.rel=avd/$AVD_NAME.avd
target=$TARGET
EOF

cat > "$AVD_DIR/config.ini" <<EOF
AvdId=$AVD_NAME
PlayStore.enabled=false
abi.type=$ABI
avd.ini.displayname=VaniGuru 4GB (recycled phone)
avd.ini.encoding=UTF-8
disk.dataPartition.size=12G
fastboot.forceColdBoot=no
fastboot.forceFastBoot=yes
hw.accelerometer=yes
hw.arc=false
hw.audioInput=yes
hw.audioOutput=yes
hw.battery=yes
hw.camera.back=none
hw.camera.front=none
hw.cpu.arch=$ARCH
hw.cpu.ncore=4
hw.dPad=no
hw.gps=no
hw.gpu.enabled=yes
hw.gpu.mode=auto
hw.initialOrientation=portrait
hw.keyboard=yes
hw.lcd.density=320
hw.lcd.height=1280
hw.lcd.width=720
hw.mainKeys=no
hw.ramSize=4096
hw.sdCard=no
hw.trackBall=no
image.sysdir.1=$IMAGE_DIR
runtime.network.latency=none
runtime.network.speed=full
showDeviceFrame=no
skin.dynamic=yes
skin.name=720x1280
skin.path=720x1280
tag.display=Google APIs
tag.id=google_apis
tag.ids=google_apis
target=$TARGET
vm.heapSize=256
EOF

echo "Created $AVD_NAME ($TARGET, $ABI, 4096 MB RAM, 360x640 dp) at $AVD_DIR"
