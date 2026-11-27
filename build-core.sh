#!/usr/bin/env bash
# Собирает libygggram.so из полных исходников Go в core/.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "Задайте ANDROID_HOME или ANDROID_SDK_ROOT" >&2
  exit 1
fi
NDK="$SDK/ndk/30.0.16248370"

if [ ! -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang" ]; then
  echo "Нужный NDK не найден: $NDK" >&2
  exit 1
fi

GO_BIN="${GO_BIN:-go}"
NATIVE_DIR="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$NATIVE_DIR"

cd "$ROOT/core"
CGO_ENABLED=1 GOOS=android GOARCH=arm64 \
  CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang" \
  "$GO_BIN" build -buildmode=c-shared \
  -o "$NATIVE_DIR/libygggram.so" \
  ./cmd/libygggram

echo "Готово: $NATIVE_DIR/libygggram.so"
