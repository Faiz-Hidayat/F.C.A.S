# Bukti regresi historis F.C.A.S. 0.5.11

Bukti ini menggambarkan source sebelum perubahan prioritas. Pengujian mode Langsung masih perlu ditambahkan. Codex menyiapkan sendiri lingkungan build dan QA untuk pengujian baru.

| Bukti yang disimpan | Hasil sebelumnya |
| --- | --- |
| [Unit test JVM](files/jvm-tests.json) | 67 lulus, tanpa kegagalan atau tes yang dilewati |
| [Kebijakan engine di host](files/engine-host.log) | Dua putaran Maia dan Fusion, pembatalan, batas waktu dan penggunaan kembali sesi berhasil |
| [Putih di bawah](files/replay-white.log) dan [Hitam di bawah](files/replay-black.log) | Masing-masing 79 dari 79 posisi sesuai pembanding |
| [Frame dilewatkan](files/replay-skipped.log) | 76 dari 76 posisi sesuai setelah melewatkan ply 2, 3 dan 9 |
| [Partai uji](files/bot-game.pgn) | Stockfish 19 melawan Stockfish 19 dengan batas kekuatan hingga skakmat |

Dalam pengujian komponen Android terdahulu, impor dan pembacaan ulang EPD menghasilkan e7e5 setelah 1.e4. Stockfish memberi langkah legal setelah kedua rokade. Maia dan Fusion pernah mencapai batas waktu. Uji ulang pada lingkungan pilihan Codex. Bukti akhir pengujian MediaProjection seluruh partai serta kinerja pada HP belum tersedia. Tidak ada klaim lulus untuk mode utama baru.

Konfigurasi runtime, log instalasi, pengaturan host, dan hasil pengukuran yang spesifik terhadap mesin sebelumnya tidak dibawa. Lihat [tujuan QA berikutnya](../BUILD-QA.md).
