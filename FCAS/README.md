# F.C.A.S. 0.5.11 Preview

> Dokumentasi perilaku versi 0.5.11. Untuk pengembangan berikutnya, ikuti [arahan Codex](../AGENTS.md) dan [spesifikasi mode utama](../handoff/MODE-UTAMA.md). Titik awal baru adalah mode Langsung dengan acuan Titan Chess. Vision dan panel melayang akan menjadi pilihan di Setelan.

Fast Chess Analysis System membawa pembacaan papan dan fitur analisis A.C.A.S. ke Android. Kotlin dan MediaProjection menangani tangkapan, vision, pelacakan, dan panel melayang. Stockfish 19 berjalan sebagai proses ARM64. Maia 3 menjalankan model lokal di ONNX Runtime Android. QuickJS menjalankan kode kebijakan Maia 3 dan Fusion dari aset lokal. Model ONNX dipetakan langsung dari APK.

## Mulai

- Gunakan Android 14 ke atas pada perangkat ARM64. APK 0.5.11 yang didistribusikan terpasang sebagai **F.C.A.S Preview 0.5.11** dengan penyimpanan terpisah. Aktifkan izin panel melayang dan pilih atau impor ulang buku yang akan dipakai di instalasi ini.
- Pilih **Stockfish 19**, **Maia 3**, atau **Fusion** di bagian **Engine**. **Coba demo** membaca papan contoh dan menjalankan pilihan itu.
- **Buka gambar** mencari papan 8×8 dan membaca bidak. Jika giliran belum diketahui, pilih **Putih jalan** atau **Hitam jalan**. Ketuk petak bertanda kuning untuk memperbaiki bacaan.
- **Buka FEN** menerima FEN lengkap. **Buka PGN** membuka partai standar, termasuk PGN dengan posisi awal khusus. Gunakan **Maju** dan **Mundur** untuk meninjau langkah. Riwayat pelacakan layar juga dapat disalin sebagai PGN.

## Floating panel

1. Aktifkan **Panel melayang**, lalu izinkan F.C.A.S. Preview tampil di atas aplikasi lain.
2. Tekan **Bagikan layar**, pilih satu aplikasi di dialog Android, lalu tampilkan papan 2D di aplikasi sumber. F.C.A.S. mulai mengikuti setelah papan, bidak, dan giliran terbaca. Tentukan giliran di panel jika aplikasi belum mendapatkannya.
3. Panel terbuka di tepi bawah dengan papan di tengah dan evaluasi di sisinya. Seret **⠿** untuk memindahkan panel. Lepaskan dekat tepi bawah untuk menempelkannya kembali. Ketuk chevron di header untuk meringkas panel menjadi satu baris.
4. Seret **◢** di sudut kanan bawah untuk mengatur lebar dan tinggi. Saat panel menempel di bawah, tarik ke atas untuk menambah tinggi. Papan tetap persegi. Ukuran tersimpan dan panel bisa menyusut agar muat di bawah papan sumber.
5. Ketuk nama engine untuk mengganti engine. Ketuk **⚙** untuk mengatur papan, evaluasi, notasi SAN atau UCI, penempelan ke bawah, dan mengembalikan ukuran awal. Setelan yang sama tersedia di **Setelan → Panel**. Opsi **Balik tampilan**, baca ulang, dan **Akhiri sesi** tersedia dalam panel. **↦** memutar variasi saat hasil analisis memiliki jalur lanjutan.

Panah hijau menampilkan kandidat pertama, biru kandidat lain, ungu putus-putus balasan dan lanjutan, serta putih putus-putus langkah buku. Di **Setelan → Papan**, pilih tema, set bidak Cburnett, Merida, atau Staunty, koordinat, kontrol petak, dan tanda bidak terancam. **Setelan → Latihan** mengatur detail petunjuk, analisis bidak yang diketuk, analisis otomatis berdasarkan giliran, pembacaan langkah, dan mode belajar setelah langkah.

Titik merah menandai bidak terancam. Belah ketupat kuning menandai petak yang kurang jelas bagi vision. Pratinjau mengambil sampel tambahan untuk petak yang meragukan sebelum meminta pemeriksaan manual. Saat mengikuti partai, vision juga bisa menyelaraskan ulang crop di sekitar papan. Ketuk status pemeriksaan petak atau **⚙ → Baca ulang** untuk membaca ulang dari posisi terverifikasi. Frame duplikat mempertahankan FEN dan riwayat. Jika pratinjau otomatis gagal, F.C.A.S. menunggu frame berikutnya. Saat mulai mengikuti papan, pembaca memakai klasifikasi dari pratinjau yang sudah diverifikasi dan membaca kembali petak yang berubah.

Saat tangkapan berisi papan sumber dan mini-board, detektor memberi prioritas pada papan yang lebih besar dengan kisi yang jelas. Jika panel menempel di bawah, perhitungan posisinya memakai koordinat frame agar panel bisa menghindari papan sumber.

Pratinjau pembukaan mengenali orientasi dari formasi pion dan bidak di baris belakang. Jika sesi baru pertama kali melihat posisi yang cocok tepat dengan langkah pembuka legal dan sorotannya cocok, F.C.A.S. memulai riwayat dari posisi standar dengan langkah itu. Untuk partai yang sudah memiliki riwayat, pembacaan berikutnya memakai posisi terverifikasi sebagai acuan.

Jika tertinggal, pilih **⚙ → Cocokkan riwayat**, lalu mundur di papan sumber sampai **Riwayat cocok**. Setelah itu majukan langkah di papan sumber. F.C.A.S. memakai FEN yang tercatat, termasuk hak rokade dan en passant. PGN menyimpan kelanjutan lama yang sudah terverifikasi selama posisi yang sedang diikuti masih berada di jalur itu. Jika tampilan cocok dengan beberapa posisi lama, gerakkan satu langkah lagi agar pelacak mendapat posisi yang unik.

Gunakan **⚙ → Partai baru** setelah menampilkan papan game baru di sumber. F.C.A.S. memakai izin berbagi layar yang masih aktif dan memulai pelacak, kalibrasi, riwayat, serta sesi engine baru. Setelan aplikasi dan buku pembukaan tetap tersedia. Gunakan **Salin PGN** sebelum memulai partai baru jika ingin menyimpan riwayat partai lama.

Status **Tangkapan gelap** muncul saat frame dari Android tetap gelap. Pembacaan papan dilanjutkan otomatis saat frame terlihat kembali. Untuk sumber yang membatasi tangkapan layar, posisi atau partai yang dapat diekspor bisa dibuka lewat **Buka FEN** atau **Buka PGN**.

## Engine dan Opening Book

| Engine | Analisis | Setelan |
| --- | --- | --- |
| Stockfish 19 | Engine ARM64 bawaan | Waktu, depth, hash, thread, Elo, skill dan kandidat |
| Maia 3 | Model kebijakan dan nilai posisi dari A.C.A.S. melalui ONNX Runtime native Android | Elo pemain, Elo lawan dan kandidat |
| Fusion | Fusion A.C.A.S. memadukan Maia 3 dengan Stockfish 19 melalui kedua runtime native | Kepribadian, bobot Stockfish, hash, waktu, depth, Elo pemain, Elo lawan dan kandidat |

**Setelan → Engine → Impor buku** menerima Polyglot `.bin` terurut hingga 64 MiB atau EPD beranotasi `.epd` hingga 12 MiB. EPD dapat memuat `bm`, `pm`, atau `pv` dengan langkah SAN atau UCI. **Buku bawaan** mengaktifkan contoh dari jalur pembukaan ECO. Buku dipilih per engine. F.C.A.S. memvalidasi langkah buku terhadap posisi dan menampilkan bobotnya terpisah dari saran engine.

Saat buku yang aktif memiliki entri untuk FEN saat ini, floating panel mengutamakan petunjuk **Buku**. Di luar cakupan buku, panel memakai saran engine dan memberi label evaluasi dari sisi pemain di bawah papan sumber.

Profil waktu Fusion membatasi Stockfish dan memberi inferensi Maia lokal hingga 650 ms tambahan dalam batas pencarian. Saat batas tercapai, panel menampilkan **Maia belum selesai** dan bisa diminta menghitung lagi. Analisis hasil ketukan bidak memakai evaluasi langkah yang dipilih. Bar posisi memakai hasil pencarian seluruh papan.

## Alur mengikuti papan

1. Vision membaca frame terbaru dan mengklasifikasi ulang petak yang berubah. Model bidak memeriksa identitas bidak sebelum susunan awal dipakai untuk membuat kalibrasi baru. Jika beberapa identitas masih meragukan, vision mengulang sampel di petak itu dengan pergeseran kecil.
2. Pelacak menerima bacaan setelah dua frame cocok atau frame terakhir tenang selama 145 ms. Pencocokan legal menggunakan jalur terpendek yang unik hingga empat ply. Bila ada lebih dari satu urutan, sorotan langkah terakhir dapat memilih salah satunya. Untuk satu petak ragu, pelacak dapat memakai alternatif klasifikasi yang menghasilkan tepat satu langkah legal dan sesuai dengan petak lain yang berubah.
   Rokade dikenali dari perubahan raja dan benteng atau sorotan yang menghasilkan rokade legal. Jika pelacak memiliki posisi sebelum rokade, alternatif bacaan petak tujuan dapat dikonfirmasi dengan langkah legal dari FEN tersebut.
3. Saat beberapa urutan legal yang cocok menghasilkan FEN identik, pelacak memakai FEN itu dan memulai segmen baru dari posisi tersebut. Untuk lompatan yang lebih jauh atau metadata yang masih ambigu, pelacak menyinkronkan susunan stabil dari sorotan atau skak dan memakai nilai konservatif. Jika giliran belum diketahui, pilih **Putih** atau **Hitam** di panel. **Salin PGN** menyertakan segmen sebelumnya. **Cocokkan riwayat** dapat memulihkan metadata lengkap dari posisi yang sudah tercatat.
4. Konfirmasi papan dan pencatatan riwayat di memori tetap berjalan saat engine menghitung. Antrean analisis memprioritaskan revisi posisi terbaru, menghentikan pencarian lama, lalu mengirim FEN awal segmen beserta langkah yang terverifikasi. Bila segmen baru kosong, engine menerima FEN terkini. Mode belajar memakai analisis yang sempat selesai untuk meninjau langkah.

## Build dan uji

Codex menentukan sendiri toolchain yang kompatibel dengan Gradle wrapper dan build Android proyek. Lihat [sasaran QA](../handoff/BUILD-QA.md). Periksa `app/build.gradle` untuk konfigurasi target aplikasi dan `tools/fetch-stockfish.py` serta `tools/build-policy.py` untuk library native. Gunakan tugas Gradle `:app:testDebugUnitTest` dan `:app:assembleDebug` untuk verifikasi build debug. Skrip `tools/prepare-maia-fp32.py` hanya dipakai untuk eksperimen FP32. Build biasa memakai model FP16.

Lihat [inventaris pengujian](tests/android/README.md) dan tes pada `app/src/test/`. Cakupan baru perlu memasukkan sumber posisi langsung serta pengaturan Vision dan Panel melayang.

## Cakupan port Android

0.5.11 mencakup catur standar dan satu engine aktif per sesi. Dukungan varian dan Chess960, profil yang berjalan serentak, Peña, estimasi Elo berbasis model, serta pengaturan lanjutan A.C.A.S. lainnya masih merupakan bagian port yang tersisa.

## Komponen

- [A.C.A.S. oleh Psyyke](https://github.com/Psyyke/A.C.A.S/tree/95c0d0014d6ca1bfcd17ffee37dc9d5e902ec764), sumber model vision, worker Maia 3 dan Fusion, data pembukaan, serta art papan. Lisensi dan rujukan sumber ada dalam `app/src/main/assets/`.
- [Stockfish 19](https://github.com/official-stockfish/Stockfish/tree/sf_19), engine GPLv3.
- [Chesslib 1.3.6](https://github.com/bhlangonijr/chesslib/tree/1.3.6), validasi langkah dan pembacaan FEN serta PGN.
- [Tesseract4Android 4.9.0](https://github.com/adaptech-cz/tesseract4android/releases/tag/4.9.0) dan [tessdata_fast 4.1.0](https://github.com/tesseract-ocr/tessdata_fast/tree/4.1.0), OCR lokal.
- [ONNX Runtime 1.22.0](https://github.com/microsoft/onnxruntime/tree/v1.22.0), runtime inferensi Maia 3.
- [QuickJS 2026-06-04](https://bellard.org/quickjs/), runtime untuk modul JavaScript bawaan. Lisensi disertakan dalam aset APK.
