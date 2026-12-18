# Asphalt Urban GT2 – APK Android (landscape)

APK mandiri dari `Asphalt_Urban_GT2.jar`, dibangun lewat GitHub Actions memakai flavor
`midlet` milik J2ME-Loader (Apache-2.0).

## Cara pakai
1. Taruh isi folder ini di repo GitHub (branch `main`). Push otomatis membangun versi penuh.
2. Tab **Actions** -> *Build Asphalt Urban GT2 APK* -> **Run workflow** (opsi bisa diatur).
3. Setelah hijau, unduh artifact `asphalt-urban-gt2-apk` dan pasang APK-nya.

## Layar
Game memenuhi seluruh layar landscape (diregangkan, latar hitam). Matikan input `fill_screen`
untuk tampilan proporsional 3:4 di tengah.

## Kontrol (dua mode, otomatis)
- **Menu**: tanpa tombol. Ketuk = pilih, geser atas/bawah/kiri/kanan = pindah pilihan,
  ketuk pojok kiri-bawah / kanan-bawah = soft key kiri / kanan (label di layar game).
- **Balapan**: tombol kecil muncul: kemudi kiri/kanan (4/6), NITRO (5), DRIFT (7/9),
  MENU/BACK mungil di pojok atas.
- Kalau mode terbalik/meleset: ketuk dua jari di area kosong untuk membalik mode.
- Pemetaan tombol ada di `LandscapeControls.java` (array `KEYS`).

## Suara mesin + pindah gigi
Game aslinya tidak punya suara mesin (`SFX.pak` kosong). `EngineSound.java` memutar loop mesin
yang nadanya naik tiap gigi, bunyi shift saat pindah gigi, dan desis nitro. `SfxHook.java`
menyambung ke game lewat penulisan ulang bytecode (`prepare.py`).
- File suara: folder `sfx/` (`engine_car.wav`, `engine_bike.wav`, `shift.wav`, `nitro.wav`).
  Dibuat sendiri oleh `tools/make_sfx.py` (sintesis, tanpa hak cipta pihak lain).
  Ganti dengan rekaman CC0/CC-BY pilihan Anda (nama sama, WAV) kalau mau lebih nyata, dan
  catat sumber + lisensinya di `sfx/LICENSE.md`.
- Kecepatan mesin saat ini **model waktu** (belum kecepatan asli game). Logcat tag
  `AsphaltHook` mencetak field angka mobil pemain tiap 0,5 detik dan id suara MIDI untuk
  menemukan variabel kecepatan asli.
- Matikan lewat input `engine_sound`.

## Catatan
File game milik Gameloft; untuk pemakaian pribadi.
