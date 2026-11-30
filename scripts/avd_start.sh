#!/usr/bin/env bash
# Boot the demo emulator and wait until Android is ready.
#   scripts/avd_start.sh            window visible, host microphone on (for the live demo)
#   HEADLESS=1 scripts/avd_start.sh no window (for automated verification)
#   VANIGURU_DNS=8.8.8.8 ...         explicit DNS (only needed for downloads inside the emulator)
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

if device_online; then
  echo "$SERIAL is already running."
else
  "$EMULATOR" -list-avds 2>/dev/null | grep -qx "$AVD_NAME" || "$ROOT/scripts/avd_create.sh"

  mkdir -p "$ARTIFACTS"
  args=(-avd "$AVD_NAME" -port "$EMU_PORT" -memory 4096 -no-boot-anim -no-snapshot-save -gpu auto)
  # The emulator's DNS relay cannot use an IPv6 link-local host resolver; VANIGURU_DNS=8.8.8.8
  # (or your router) fixes downloads inside the emulator such as TTS voice packs.
  [ -n "${VANIGURU_DNS:-}" ] && args+=(-dns-server "$VANIGURU_DNS")
  if [ "${HEADLESS:-0}" = "1" ]; then
    args+=(-no-window -no-audio)
  else
    args+=(-allow-host-audio)
  fi

  echo "Starting $AVD_NAME on port $EMU_PORT (log: artifacts/emulator.log)..."
  nohup "$EMULATOR" "${args[@]}" > "$ARTIFACTS/emulator.log" 2>&1 &
  disown || true
fi

echo -n "Waiting for boot"
for _ in $(seq 1 180); do
  if device_online && [ "$(adb_ shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
    echo " done."
    # Keep the screen awake and unlocked for the demo.
    adb_ shell svc power stayon true >/dev/null 2>&1 || true
    adb_ shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
    adb_ shell wm dismiss-keyguard >/dev/null 2>&1 || true
    echo "Android $(adb_ shell getprop ro.build.version.release | tr -d '\r') (API $(adb_ shell getprop ro.build.version.sdk | tr -d '\r')), $(adb_ shell wm size | tr -d '\r'), $(adb_ shell wm density | tr -d '\r')"
    exit 0
  fi
  echo -n "."
  sleep 2
done

echo
echo "Emulator did not finish booting in 6 minutes. See artifacts/emulator.log" >&2
exit 1
