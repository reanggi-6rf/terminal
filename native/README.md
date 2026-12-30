# Build Native ARM64 (PTY JNI + PRoot Bionic)

## 1. Status Lingkungan Build Saat Ini
- Android NDK: **BELUM TERPASANG**
- CMake / Ninja: **BELUM TERPASANG**
- Tidak ada binary `libakbar_pty.so` atau `libproot.so` tiruan yang dibuat.

## 2. Dependensi Resmi & Lisensi
| Komponen | Sumber Resmi | Versi Referensi | Lisensi |
| --- | --- | --- | --- |
| `libakbar_pty.so` | `app/src/main/cpp/akbar_pty.c` | 1.0 | Proyek internal |
| `proot` (`libproot.so`, `libproot-loader.so`) | `https://github.com/termux/proot` | `5.1.107.92` | **GPL-3.0-or-later** |
| `libtalloc` (`libtalloc.so`) | `https://www.samba.org/ftp/talloc/` | `2.4.3+` | **LGPL-3.0-or-later** |
| Debian 12 ARM64 rootfs | `images.linuxcontainers.org` / `cloud.debian.org` | Bookworm (12) | DFSG / Debian |

## 3. Cara Mengaktifkan Build Native PTY saat NDK Tersedia
Pasang Android NDK r26+ dan CMake 3.22+ di mesin lokal, lalu jalankan:
```sh
./gradlew :app:assembleDebug -PenableNativePty=true
```
Konfigurasi di `app/build.gradle.kts` otomatis mengaktifkan `externalNativeBuild.cmake` untuk ABI `arm64-v8a` (API 29 / Android 10+).

## 4. Bundling PRoot ARM64 (Android 10+ W^X Compliant)
Letakkan hasil kompilasi **Bionic** (bukan glibc Linux desktop!) di:
- `app/src/main/jniLibs/arm64-v8a/libproot.so`
- `app/src/main/jniLibs/arm64-v8a/libproot-loader.so`
- `app/src/main/jniLibs/arm64-v8a/libtalloc.so`

Dengan `android:extractNativeLibs="true"` / `useLegacyPackaging = true`, Android menempatkannya di `applicationInfo.nativeLibraryDir` agar dapat dieksekusi sesuai kebijakan Android 10+.
