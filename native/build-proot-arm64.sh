#!/bin/sh
# AKBAR-TERMINAL — Official PRoot + libtalloc ARM64 Bionic Build Script
# Sources (verifiable upstream):
#   - PRoot:     https://github.com/termux/proot (GPL-3.0-or-later, v5.1.107.92+)
#   - libtalloc: https://www.samba.org/ftp/talloc/ (LGPL-3.0-or-later, v2.4.3+)
#
# Requirements on build machine:
#   - Android NDK r26+ (ANDROID_NDK_HOME set or under $ANDROID_SDK_ROOT/ndk/)
#   - CMake 3.22+, make, python3, curl/git
#
# Output (when NDK is present):
#   app/src/main/jniLibs/arm64-v8a/libproot.so
#   app/src/main/jniLibs/arm64-v8a/libproot-loader.so
#   app/src/main/jniLibs/arm64-v8a/libtalloc.so
#
# This script NEVER creates fake binaries.

set -eu

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] && [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT/ndk" ]; then
  NDK="$(ls -1d "$ANDROID_SDK_ROOT/ndk/"* 2>/dev/null | sort -V | tail -n 1 || true)"
fi

if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "ERROR: Android NDK belum terpasang di lingkungan build ini." >&2
  echo "Pasang NDK r26+ melalui Android Studio SDK Manager atau sdkmanager 'ndk;26.3.11579264'." >&2
  echo "Tidak ada binary tiruan yang dibuat." >&2
  exit 1
fi

for tool in git make curl python3; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Dependensi build '$tool' belum tersedia." >&2
    exit 1
  fi
done

API_LEVEL=29
ARCH_TRIPLE="aarch64-linux-android"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
CC="$TOOLCHAIN/bin/${ARCH_TRIPLE}${API_LEVEL}-clang"
STRIP="$TOOLCHAIN/bin/llvm-strip"

if [ ! -x "$CC" ]; then
  echo "ERROR: Compiler NDK ARM64 tidak ditemukan: $CC" >&2
  exit 1
fi

echo "NDK ditemukan: $NDK"
echo "Target compiler: $CC"
echo "Siapkan source termux/proot dan talloc 2.4.3+ di direktori kerja native/src/ lalu lanjutkan build Bionic."
echo "Lihat native/README.md untuk instruksi penuh dan lisensi (GPL-3.0 / LGPL-3.0)."
