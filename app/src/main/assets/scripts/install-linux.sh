#!/system/bin/sh
# AKBAR-TERMINAL — Debian/Linux ARM64 RootFS Installer
# Tidak mengunduh rootfs secara otomatis tanpa persetujuan eksplisit pengguna.
#
# Penggunaan lokal:
#   sh install-linux.sh <arsip-rootfs.tar.gz> [target-dir] [sha256-opsional]
# Penggunaan unduhan dengan persetujuan eksplisit:
#   sh install-linux.sh --consent-url <https://...tar.gz> [target-dir] [sha256-opsional]

set -eu

MODE="local"
SOURCE=""
TARGET_DIR="${HOME:-.}/linux/debian-arm64/rootfs"
EXPECTED_SHA=""

if [ "${1:-}" = "--consent-url" ]; then
  MODE="url"
  SOURCE="${2:-}"
  TARGET_DIR="${3:-$TARGET_DIR}"
  EXPECTED_SHA="${4:-}"
else
  SOURCE="${1:-}"
  TARGET_DIR="${2:-$TARGET_DIR}"
  EXPECTED_SHA="${3:-}"
fi

if [ -z "$SOURCE" ]; then
  echo "Penggunaan:"
  echo "  sh install-linux.sh <arsip.tar.gz> [target-dir] [sha256-opsional]"
  echo "  sh install-linux.sh --consent-url <https-url> [target-dir] [sha256-opsional]"
  echo "Catatan: Tidak ada unduhan otomatis tanpa flag --consent-url."
  exit 1
fi

ARCHIVE="$SOURCE"
TMP_DIR="${TMPDIR:-/tmp}"

if [ "$MODE" = "url" ]; then
  case "$SOURCE" in
    https://*) ;;
    *)
      echo "Error: URL harus menggunakan HTTPS." >&2
      exit 1
      ;;
  esac
  ARCHIVE="$TMP_DIR/akbar-rootfs-download.tar.gz"
  echo "[1/4] Mengunduh rootfs atas persetujuan pengguna: $SOURCE"
  if command -v curl >/dev/null 2>&1; then
    curl -fL --progress-bar "$SOURCE" -o "$ARCHIVE"
  elif command -v wget >/dev/null 2>&1; then
    wget --show-progress -O "$ARCHIVE" "$SOURCE"
  else
    echo "Error: curl maupun wget tidak tersedia." >&2
    exit 1
  fi
fi

if [ ! -f "$ARCHIVE" ]; then
  echo "Error: Berkas arsip tidak ditemukan: $ARCHIVE" >&2
  exit 1
fi

if [ -n "$EXPECTED_SHA" ]; then
  echo "[2/4] Memverifikasi checksum SHA-256..."
  if command -v sha256sum >/dev/null 2>&1; then
    ACTUAL_SHA="$(sha256sum "$ARCHIVE" | awk '{print $1}')"
    if [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
      echo "Error: Checksum SHA-256 tidak cocok!" >&2
      echo "  Diharapkan: $EXPECTED_SHA" >&2
      echo "  Aktual    : $ACTUAL_SHA" >&2
      exit 2
    fi
    echo "  SHA-256 valid."
  else
    echo "Peringatan: sha256sum tidak tersedia, verifikasi dilewati." >&2
  fi
else
  echo "[2/4] Tidak ada checksum pembanding yang diberikan."
fi

if ! command -v tar >/dev/null 2>&1; then
  echo "Error: Utilitas 'tar' tidak tersedia." >&2
  exit 1
fi

echo "[3/4] Mengekstrak root filesystem ke $TARGET_DIR ..."
mkdir -p "$TARGET_DIR"
case "$ARCHIVE" in
  *.tar.xz|*.txz) tar -xJf "$ARCHIVE" -C "$TARGET_DIR" ;;
  *) tar -xzf "$ARCHIVE" -C "$TARGET_DIR" ;;
esac

echo "[4/4] Menyiapkan direktori inti Linux..."
for d in bin etc tmp proc sys dev root home usr var; do
  mkdir -p "$TARGET_DIR/$d"
done
if [ ! -f "$TARGET_DIR/etc/resolv.conf" ]; then
  printf "nameserver 8.8.8.8\nnameserver 1.1.1.1\n" > "$TARGET_DIR/etc/resolv.conf"
fi

echo "Selesai. Jalankan check-environment.sh untuk memverifikasi integritas."
