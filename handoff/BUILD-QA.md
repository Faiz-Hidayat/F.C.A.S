# Mandat QA untuk lingkungan Codex yang baru

**Siapkan sendiri lingkungan terbaik yang tersedia.** Periksa kemampuan sistem sebelum memilih cara build dan pengujian. Tidak ada konfigurasi mesin atau emulator dari sesi sebelumnya yang harus diikuti. Pengguna menginginkan Codex menangani engineering dan QA sampai selesai.

## Penyiapan mandiri

- Identifikasi sistem operasi, arsitektur CPU, memori, penyimpanan, akses jaringan, toolchain Android, akselerasi, serta perangkat dan layanan uji yang benar-benar tersedia. Jangan menganggap resource cloud lebih cepat atau lebih terbatas sebelum diukur.
- Gunakan kontrak build di `FCAS/app/build.gradle`, Gradle wrapper, serta skrip build native untuk menentukan kebutuhan proyek. Pilih sendiri lokasi SDK, paralelisme build, pengelolaan cache, dan instalasi dependensi yang kompatibel. Bedakan target aplikasi dari konfigurasi mesin pengembang.
- Pilih perangkat, emulator terakselerasi, atau fasilitas uji lain berdasarkan kecocokan ABI, akurasi, stabilitas, waktu dan akses. Periksa akselerasi yang benar-benar aktif jika memakai emulator. Tentukan konfigurasi sendiri. Buat otomasi yang sesuai dan simpan prosedur baru yang dapat dijalankan ulang tanpa jalur absolut mesin atau kredensial.
- Jalankan pengujian pada target terisolasi. Perhatikan bahwa suite lama untuk Vision membersihkan data aplikasi uji. Jika salah satu kemampuan tidak tersedia, lanjutkan pengujian independen lainnya, catat batas bukti dan cari cara lain yang tersedia dalam lingkungan tersebut.

## Cakupan wajib untuk perubahan berikutnya

Mulai dari [kriteria mode utama](MODE-UTAMA.md). Tambahkan pengujian interaksi langsung dengan papan, perubahan posisi, validasi langkah, penyimpanan setelan, dan tampilan hasil. Periksa pemanggilan API capture dan overlay agar dapat membuktikan keduanya tidak aktif pada kondisi bawaan.

| Sumber posisi | Panel | Bukti yang diharapkan |
| --- | --- | --- |
| Langsung | Mati | Analisis otomatis dan UI di papan utama tanpa izin khusus |
| Langsung | Hidup | Panel mengikuti revisi yang sama tanpa capture layar |
| Vision | Mati | Capture atas pilihan pengguna dan hasil di tampilan utama |
| Vision | Hidup | Capture dan panel berjalan bersama tanpa menggandakan riwayat atau pencarian |

Tambahkan uji kehilangan sumber, koneksi ulang, penolakan izin, duplikat posisi, perubahan orientasi, undo/redo dan pergantian sesi ketika analisis masih berlangsung. Jalankan unit test, regresi pada partai [PGN lokal](qa/files/bot-game.pgn), uji komponen engine, dan E2E pada bot lokal. Gunakan pembanding independen untuk seluruh FEN dan histori. Lihat [inventaris tes yang tersedia](../FCAS/tests/android/README.md).

## Bukti yang perlu dikembalikan

Catat versi build, model, sumber posisi, perangkat dan metode verifikasi. Pisahkan waktu menerima posisi, validasi, antrean, inferensi dan render. Bedakan cold start dan pencarian lanjutan. Bandingkan jalur utama dengan Vision pada posisi yang sama. Laporkan jumlah sampel, median dan p95 bila cukup. Ukur akurasi dan frekuensi intervensi manual selain kecepatan. Jangan menganggap keberhasilan unit test atau replay sebagai kelulusan E2E.

Bangun dan verifikasi APK Android untuk target yang didukung. Laporkan kegagalan secara spesifik dan ulangi setelah perbaikan. Hasil [QA historis](qa/REPORT.md) hanya menjadi pembanding regresi.
