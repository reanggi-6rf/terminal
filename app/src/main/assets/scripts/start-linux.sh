#!/system/bin/sh
# AKBAR-TERMINAL — Launch Debian/Linux RootFS via PRoot (non-root)
# Penggunaan: sh start-linux.sh [rootfs-dir] [guest-shell]

set -eu

ROOTFS_DIR="${1:-${HOME:-.}/linux/debian-arm64/rootfs}"
GUEST_SHELL="${2:-/bin/sh}"

if [ ! -d "$ROOTFS_DIR/bin" ] && [ ! -d "$ROOTFS_DIR/usr" ]; then
  echo "Error: RootFS tidak ditemukan atau rusak di: $ROOTFS_DIR" >&2
  exit 1
fi

for req in etc usr var; do
  if [ ! -d "$ROOTFS_DIR/$req" ]; then
    echo "Error: Direktori inti '$req' hilang di $ROOTFS_DIR. Jalankan perbaikan instalasi." >&2
    exit 1
  fi
done

PROOT_BIN="$(command -v proot || true)"
if [ -z "$PROOT_BIN" ]; then
  echo "Error: Binary 'proot' belum tersedia di PATH." >&2
  echo "Catatan Android 10+: proot harus dibundel via nativeLibraryDir (SELinux W^X)." >&2
  exit 2
fi

ARCH="$(uname -m 2>/dev/null || echo unknown)"
echo "Arsitektur host: $ARCH | PRoot: $PROOT_BIN"

if [ -x "$ROOTFS_DIR/bin/bash" ] && [ "$GUEST_SHELL" = "/bin/sh" ]; then
  GUEST_SHELL="/bin/bash"
fi

exec "$PROOT_BIN" \
  --link2symlink \
  -0 \
  -r "$ROOTFS_DIR" \
  -b /dev \
  -b /proc \
  -b /sys \
  -b "${HOME:-/tmp}:/host-home" \
  -w /root \
  /usr/bin/env -i \
  HOME=/root \
  TERM="${TERM:-xterm-256color}" \
  LANG="${LANG:-en_US.UTF-8}" \
  PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
  "$GUEST_SHELL" --login
