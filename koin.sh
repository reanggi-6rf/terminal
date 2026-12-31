koin=0
per=1
harga=10
while true; do
printf '\033[2J\033[H'
echo "=== KLIK KOIN ==="
echo "Koin: $koin"
echo "Per klik: +$per"
echo ""
echo "k = klik koin"
echo "u = upgrade (harga $harga koin)"
echo "q = keluar"
printf "> "
read pilih
case "$pilih" in
u)
if [ "$koin" -ge "$harga" ]; then
koin=$((koin-harga))
per=$((per+1))
harga=$((harga*2))
fi
;;
q) break ;;
*) koin=$((koin+per)) ;;
esac
done
echo "Koin terakhir: $koin"
