#!/system/bin/sh
# AKBAR-TERMINAL — Environment, PTY, PRoot & Tools Check

echo "=== AKBAR-TERMINAL ENVIRONMENT CHECK ==="
echo "Date       : $(date 2>/dev/null || echo unknown)"
echo "User / UID : $(id 2>/dev/null || echo unknown)"
echo "Kernel/Arch: $(uname -a 2>/dev/null || echo unknown)"
echo "Shell      : ${SHELL:-unknown}"
echo "HOME       : ${HOME:-unknown}"
echo "PWD        : $(pwd)"
echo ""
echo "--- Penyimpanan ---"
df -h "${HOME:-.}" 2>/dev/null || echo "df tidak tersedia"
echo ""
echo "--- Dukungan PTY ---"
if command -v python3 >/dev/null 2>&1; then
  python3 -c "import pty; print('  [ADA]   python3 pty module')" 2>/dev/null || echo "  [TIDAK] python3 pty module"
else
  echo "  [TIDAK] python3 (untuk PTY bridge)"
fi
if command -v script >/dev/null 2>&1; then
  echo "  [ADA]   script -> $(command -v script)"
else
  echo "  [TIDAK] script"
fi
echo ""
echo "--- PRoot & Tools ---"
for tool in proot python3 node git bash nano vim curl wget ssh clang gcc tar; do
  if command -v "$tool" >/dev/null 2>&1; then
    BIN="$(command -v "$tool")"
    FLAG="--version"
    [ "$tool" = "ssh" ] && FLAG="-V"
    [ "$tool" = "node" ] && FLAG="-v"
    VER="$("$BIN" "$FLAG" 2>&1 | head -n 1 || echo "")"
    echo "  [ADA]   $tool -> $BIN ($VER)"
  else
    echo "  [TIDAK] $tool"
  fi
done
