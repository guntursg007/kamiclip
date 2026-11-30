#!/data/data/com.termux/files/usr/bin/bash
# Setup Clipper Lokal v1.0 untuk Termux (jalankan sekali saja)
set -e
cd "$(dirname "$0")"
echo "== Memperbarui paket Termux =="
pkg update -y
echo "== Memasang python, ffmpeg, yt-dlp =="
pkg install -y python ffmpeg yt-dlp || pkg install -y python ffmpeg
if ! command -v yt-dlp >/dev/null 2>&1; then
  echo "== yt-dlp dari pip =="
  pip install -U yt-dlp
fi
chmod +x start.sh clipper.py
echo ""
echo "SELESAI. Jalankan dengan:  bash start.sh"
echo "Lalu buka http://127.0.0.1:8899 di browser HP."
