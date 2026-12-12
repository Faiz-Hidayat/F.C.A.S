# Implementasi berikutnya — Titan Chess sebagai acuan utama

**Permintaan pengguna yang berlaku** adalah mengutamakan pendekatan Titan Chess dan mempertahankan vision serta panel melayang sebagai alternatif yang dapat diaktifkan di Setelan. Ini mandat implementasi untuk sesi Codex berikutnya. Source saat ini masih versi 0.5.11.

## 1. Pahami pendekatan Titan dan buktikan hasilnya

Lihat [inventaris](../referensi/TitanCloud/README.md). Arsip memperlihatkan modul terpisah, komponen LSPatch/Xposed, aset tampilan, data pembukaan, dan library native. Keberadaan berkas itu saja belum membuktikan cara Titan memperoleh posisi, penggunaan server, atau apakah vision dipakai sebagian. Bedakan bukti, hipotesis dan keputusan implementasi. Bila direktori biner tidak tersedia pada checkout, gunakan inventaris dan catat keterbatasannya.

Pelajari pengalaman pengguna yang relevan, terutama bagaimana permainan bisa diikuti tanpa crop manual dan bagaimana informasi analisis menyatu dengan papan. Reproduksi perilaku yang dapat dibuktikan melalui implementasi F.C.A.S. sendiri. Sasaran awal yang dipilih untuk F.C.A.S. adalah **posisi langsung dari sumber permainan dan tampilan di papan yang terintegrasi**. Sesuaikan detail bila bukti baru memperjelas mekanisme Titan. Tunjukkan sumber mana yang betul-betul bekerja. Bedakan papan uji dari dukungan langsung terhadap aplikasi eksternal.

## 2. Atur pengalaman pengguna

| Pilihan | Kondisi awal | Perilaku yang harus diterapkan |
| --- | --- | --- |
| Setelan → Sumber posisi → Langsung | Terpilih | Ikuti event posisi dan langkah dari papan terintegrasi atau antarmuka sumber yang didukung. Perbarui papan, kandidat, pembukaan dan evaluasi dalam tampilan utama. |
| Setelan → Sumber posisi → Vision | Tidak terpilih | Aktifkan pengambilan layar hanya setelah pilihan dan persetujuan pengguna. Pertahankan deteksi otomatis, baca ulang, koreksi petak, dan cocokkan riwayat. |
| Setelan → Tampilan → Panel melayang | Nonaktif | Sakelar terpisah untuk kedua sumber. Pertahankan ukuran, konfigurasi, seret sudut dan penempelan ke bawah. |
| Buka FEN, PGN, dan gambar | Tersedia sesuai tindakan pengguna | Tetap tersedia untuk latihan dan tinjauan. Impor manual saja tidak memenuhi kriteria mode langsung. |

Tampilkan status sumber aktif. Jika sumber langsung belum terhubung, tawarkan pilihan sumber yang didukung atau tindakan untuk mengaktifkan Vision. Jangan memulai pengambilan layar, membuka panel atau meminta izin otomatis. Jika izin ditolak atau dicabut, hentikan pekerjaan yang terkait. Pertahankan kemampuan memakai papan internal. Simpan pilihan setelah mulai ulang. Saat migrasi dari versi sebelumnya, pertahankan buku, engine, dan preferensi visual. Izin sistem yang pernah diberikan sendiri tidak berarti pengguna memilih suatu mode.

## 3. Gunakan satu jalur analisis

- Mulai dari `FcasSession.kt`, `ChessGame.kt`, `ChessPosition.kt`, `BoardView.kt`, `AnalysisSettings.kt` dan `AnalysisSettingsScreen.kt`. Identifikasi sumber kebenaran untuk posisi, riwayat, orientasi dan giliran. Pisahkan penerimaan posisi dari cara menampilkan hasil.
- Buat sumber langsung pertama yang terus mengirim posisi saat pengguna atau bot bermain di papan F.C.A.S. Validasi dengan sumber terstruktur yang didukung jika tersedia. Aplikasi eksternal memerlukan integrasi yang disediakan atau diizinkan pemilik sumber. Dokumentasikan tepatnya sumber yang diuji dan batas integrasinya.
- Gunakan identitas partai, revisi yang berurutan, FEN lengkap, serta langkah dan histori yang tersedia. Perlakukan orientasi sebagai informasi tampilan. Tangani kejadian ganda, revisi terlambat, langkah yang terlewat, mundur, maju, cabang baru dan pergantian partai. Jika penyelarasan gagal, minta posisi terbaru dari sumber dan pertahankan informasi yang masih terverifikasi.
- Pertahankan `CaptureService`, `BoardLocator`, `BoardVision` dan pencocokan petak sebagai jalur Vision. Jangan menjalankan klasifikasi gambar, OCR atau penundaan stabilisasi frame pada jalur Langsung. Satu sumber saja yang boleh menulis posisi aktif.
- Kedua sumber memakai pembacaan buku dan engine yang sama. Gunakan FEN awal dan langkah terverifikasi bila ada. Batalkan analisis untuk revisi lama. Tolak hasil yang datang sesudah pergantian sesi. Jaga perspektif skor Hitam dan Putih, hak rokade, en passant serta metadata FEN lainnya. Pertahankan Stockfish 19, Maia 3 dan Fusion.
- Render hasil pada papan utama tanpa membuat panel kedua. Ketika panel diminta, gunakan status yang sama dan hindari pencarian engine ganda. Mematikan panel tidak boleh menghentikan sumber aktif. Beralih dari Vision harus melepaskan sesi tangkapan dan callback yang lama.

## 4. Kriteria selesai

1. Pada instalasi bersih, pengguna bisa menyelesaikan partai bot lokal dalam mode Langsung. Riwayat, giliran dan saran berubah otomatis. Tidak muncul dialog berbagi layar, izin overlay, crop, atau pemeriksaan petak.
2. Papan Hitam di bawah setelah 1.e4 menghasilkan giliran Hitam dan langkah buku uji e7e5. Kedua rokade, en passant, promosi, duplikat dan lompatan posisi diperiksa terhadap pembanding independen.
3. Setiap kombinasi Langsung atau Vision dengan panel mati atau hidup bekerja. Periksa juga pergantian di tengah partai, penolakan izin, sumber terputus, mulai ulang, dan partai baru. Hilangnya sumber langsung tidak menyalakan Vision atau panel.
4. Tunjukkan pengujian end-to-end yang mencakup UI, sumber nyata dalam aplikasi, buku, engine, dan pembatalan analisis lama. Dokumentasikan hasil per sumber, waktu respons dan batas dukungan. Jika hanya papan internal yang terlaksana, sebutkan dengan jelas bagian integrasi eksternal yang tersisa.
5. Serahkan perubahan source, pengujian regresi, cara menjalankan ulang pada lingkungan yang dipilih, serta APK yang sudah diverifikasi jika build berhasil. Jangan menyebut paritas dengan Titan tanpa hasil pembanding.
