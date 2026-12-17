# Asphalt Urban GT2 – APK Android (landscape)

APK mandiri (1 aplikasi) dari `game/Asphalt_Urban_GT2.jar`, dibangun lewat GitHub Actions
memakai flavor `midlet` milik J2ME-Loader (Apache-2.0). Layar dikunci landscape dan ada
tombol sentuh di sisi kiri/kanan.

## Cara pakai
1. Taruh seluruh isi folder ini di repo GitHub (branch `main`).
2. Tab **Actions** -> *Build Asphalt Urban GT2 APK* -> **Run workflow** (atau push otomatis jalan).
3. Setelah hijau, unduh artifact `asphalt-urban-gt2-apk`, ekstrak, pasang APK-nya.

## Tombol
- Kiri bawah: steer kiri/kanan (tombol 4 / 6). Tekan arah yang sama lagi = drift.
- Kanan: NITRO (5), DRIFT kiri/kanan (7 / 9).
- Kiri tengah: ▲ OK ▼ untuk navigasi menu. Pojok atas: MENU / BACK (soft key).
- Tombol Back Android = menu opsi emulator (keluar, hide buttons, dll).

## Grafik
Gambar diperbesar dengan filter bilinear (input `smooth_filter`, default aktif), jadi piksel
tidak kotak-kotak. Ini hanya memperhalus game 2D aslinya, bukan mengubahnya menjadi 3D.
Kalau terasa terlalu blur, jalankan workflow dengan `smooth_filter` = false.

## Kalau tombol baru tidak bereaksi
Build pertama sengaja mempertahankan tombol virtual bawaan J2ME-Loader sebagai cadangan.
Kalau tombol baru sudah jalan, jalankan workflow lagi dengan `keep_stock_vk` = false.
Pemetaan tombol ada di `overlay/LandscapeControls.java` (array `KEYS`).

## Catatan
Belum pernah dibangun/diuji di sini. Jika build gagal, kirim log step yang merah.
File game milik Gameloft; untuk pemakaian pribadi.
