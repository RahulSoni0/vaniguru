#!/usr/bin/env bash
# Shut the demo emulator down cleanly. Only ever targets our own serial.
source "$(dirname "${BASH_SOURCE[0]}")/_env.sh"

if device_online; then
  adb_ emu kill >/dev/null 2>&1 || true
  for _ in $(seq 1 30); do device_online || break; sleep 1; done
  echo "Stopped $SERIAL."
else
  echo "$SERIAL is not running."
fi
