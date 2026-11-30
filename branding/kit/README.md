# KamiClip — Brand kit

Arah B · **Clip Frame** · v1.0

## Konsep

Dua bracket mengapit satu frame: klip video yang dijepit. Bracket kiri adalah badan klip,
bracket kanan masuk sedikit ke dalam frame (slip) sehingga mark terbaca sebagai huruf C
dan potongan klip sekaligus. Satu warna, tanpa gradient, tanpa bayangan.

## Isi kit

| File | Keterangan |
| --- | --- |
| `mark.svg` | Mark utama, ink `#0B0D14`, viewBox ketat `44 44 168 168` |
| `mark-white.svg` | Versi reversed untuk latar gelap |
| `mark-cobalt.svg` | Versi satu warna cobalt, hanya untuk aksen |
| `mark-small.svg` / `mark-small-white.svg` | Potongan ukuran kecil: bracket kanan disederhanakan untuk 16 px |
| `wordmark.svg` | Wordmark outline "KamiClip" (Roboto Flex 500, sudah di-outline) |
| `lockup-horizontal.svg` / `lockup-horizontal-white.svg` | Mark + wordmark, 438 × 112 |
| `lockup-stacked.svg` / `lockup-stacked-white.svg` | Mark di atas wordmark, 237 × 197 |
| `exports/` | PNG 16–1024, favicon, app icon, web/PWA icons |
| `board/board.svg` + `board.png` | Papan presentasi 1600 × 1200 |

## Warna

| Nama | Hex | Pakai |
| --- | --- | --- |
| Ink | `#0B0D14` | Mark, teks utama, latar gelap |
| Surface | `#11141C` | Panel gelap |
| Hairline | `#1F2431` | Garis pemisah |
| Text | `#EEF0F5` | Teks di latar gelap |
| Muted | `#7A8296` | Teks sekunder |
| Cobalt | `#3D7BFF` | Satu-satunya aksen: aksi utama, elemen terpilih, playhead |

Jangan memakai cobalt untuk mark utama pada latar terang; cobalt hanya aksen.

## Ukuran minimum

- Mark penuh: **24 px** tinggi.
- Small cut: **16 px**.
- Lockup horizontal: lebar **180 px**.
- Lockup stacked: lebar **120 px**.
- Clear space: **0.25 × tinggi mark** di semua sisi (42 unit pada viewBox 168).

## Aturan pakai

- Satu warna per penempatan: ink di latar terang, white di latar gelap.
- Jangan men-stretch, memutar, memberi shadow, gradient, atau outline.
- Jangan mengubah proporsi bracket, jarak gap, atau slip bracket kanan.
- Di latar ramai, beri scrim gelap/terang dulu; mark harus tetap terbaca.
- Gunakan `mark-small` hanya di bawah 24 px; jangan memakai mark penuh di 16 px.

## App icon & web

- Legacy / store icon: `exports/mark-app-icon.svg` (tile ink rounded + mark white).
- Android adaptive: foreground = `mark.svg` (putih, di dalam safe zone 66%), background = `#0B0D14`.
- Web: `favicon.ico`, `favicon-16/32/48.png`, `apple-touch-icon.png` (180),
  `icon-192.png`, `icon-512.png`, `maskable-512.png`, `site.webmanifest`, `head-snippet.html`.

## Catatan

Wordmark dibuat dari outline Roboto Flex (Google Fonts), bukan teks hidup. Simpan file SVG
sebagai master; PNG hanya untuk konsumsi. Board dan render dibuat ulang dari SVG master.
