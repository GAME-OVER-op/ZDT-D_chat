#!/usr/bin/env bash
# Создаёт (при первом запуске) и поднимает x86_64 AVD для проверки интерфейса.
set -euo pipefail
SDK="${ANDROID_HOME:-$HOME/.local/share/android-sdk}"
AVD_NAME="zdtd-chat-test"

if ! "$SDK/emulator/emulator" -list-avds 2>/dev/null | grep -qx "$AVD_NAME"; then
  echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd \
    -n "$AVD_NAME" -k "system-images;android-35;google_apis;x86_64" -d pixel_7 \
    --force >/dev/null
fi

"$SDK/emulator/emulator" -avd "$AVD_NAME" -no-snapshot -gpu swiftshader_indirect \
  -memory 2048 -no-boot-anim "$@"
