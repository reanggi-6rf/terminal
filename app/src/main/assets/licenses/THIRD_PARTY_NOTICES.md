# VT64RM — Third-Party Native Notices

- **Target ABI:** `arm64-v8a`
- **Minimum Native API:** Android 10 (API 29)
- **Packaging:** `android:extractNativeLibs="true"` and `jniLibs.useLegacyPackaging = true` (required so Android extracts `.so` files to read-only `applicationInfo.nativeLibraryDir`, complying with Android 10+ SELinux W^X).

## Native Components

1. **libakbar_pty.so** — POSIX/Android NDK `openpty()`/`forkpty()` JNI bridge (`app/src/main/cpp/akbar_pty.c`).
2. **PRoot (`libproot.so`, `libproot-loader.so`)** — `termux/proot`, reference version `5.1.107.92`, license **GPL-3.0-or-later** (`PROOT-GPL-3.0.txt`).
3. **libtalloc (`libtalloc.so`)** — Samba `talloc`, reference version `2.4.3+`, license **LGPL-3.0-or-later** (`TALLOC-LGPL-3.0.txt`).

## Important Status Note

When VT64RM is built in an environment without Android NDK/CMake/Ninja, prebuilt `libakbar_pty.so`, `libproot.so`, `libproot-loader.so`, and `libtalloc.so` are **not** bundled or faked. Run `.github/workflows/build-native.yml` on GitHub Actions to compile real `arm64-v8a` binaries from upstream source.
