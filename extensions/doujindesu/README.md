# Doujindesu — Zulmeo Extensions

Ekstensi Mihon/ZulManga untuk Doujindesu (https://doujin.desu.xxx),
ditulis sendiri oleh **zulmeo**. Bukan ekstensi Keiyoushi; struktur API
situs diverifikasi langsung 2026-12-30.

Fitur: Populer, Terbaru, Cari, filter (urutan, status, tipe, 154 genre), detail (penulis, genre, status, sinopsis),
daftar chapter, halaman baca. Domain bisa diganti di `baseUrl` kalau situs
pindah domain.

Build lokal: `./build.sh` (kotlinc + d8 + aapt2 + apksigner, tanpa Gradle).
Keystore penandatangan Zulmeo Extensions tidak ada di repo ini.
