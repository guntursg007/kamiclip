#!/data/data/com.termux/files/usr/bin/bash
# Menjalankan Clipper Lokal v1.0
cd "$(dirname "$0")"
termux-wake-lock 2>/dev/null || true
echo "Buka di browser HP:  http://127.0.0.1:8899"
python clipper.py
termux-wake-unlock 2>/dev/null || true
