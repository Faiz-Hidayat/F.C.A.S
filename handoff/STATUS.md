# Posisi pengembangan terakhir

Snapshot 12 Desember 2026 • F.C.A.S. 0.5.11 Preview • versionCode 16 • catur standar

## Prioritas terbaru

Laksanakan [mode utama dengan Titan Chess sebagai acuan](MODE-UTAMA.md). Posisi langsung dan hasil pada papan utama adalah prioritas. Vision dan panel melayang tetap tersedia sebagai opsi terpisah, dengan keduanya mati secara bawaan. Codex menyiapkan lingkungan pengembangan dan QA berdasarkan kemampuan mesinnya sendiri. Bagian berikut mendeskripsikan source sebelum perubahan ini.

## Yang bisa dipakai sekarang

Semua jalur di bawah mengacu pada `FCAS/`. Proyek memakai Kotlin 2.1.20, Compose, Gradle 8.12.1 dan Android Gradle Plugin 8.10.1. Target Android 35, minimum 34. APK utama menggunakan arm64-v8a. Engine yang ada ialah Stockfish 19 native, Maia 3 melalui ONNX Runtime 1.22.0 dan QuickJS, serta Fusion yang menggabungkan keduanya. Opening book menerima EPD dan Polyglot. FEN, PGN dan gambar dapat diimpor.

| Gejala atau tugas | Titik masuk di `app/src/main/java/id/fcas/` | Yang harus dijaga |
| --- | --- | --- |
| Crop salah, mini-board terpilih, frame gelap | `android/CaptureService.kt`, `core/CaptureFrame.kt`, `core/BoardLocator.kt` | Utamakan papan sumber. Jangan mengubah FEN dari frame gelap. |
| “Cek petak” walau baru mulai | `core/BoardVision.kt`, `core/SquareNetwork.kt`, `android/FcasSession.kt` | Bedakan pratinjau pertama dari kelanjutan posisi yang sudah terverifikasi. |
| Sering diminta memilih giliran, terutama saat Hitam dan setelah rokade | `core/PositionContext.kt`, `core/PositionTracker.kt`, `android/TurnTextReader.kt` | Sisi di bawah, giliran saat ini dan tanda skor adalah konsep berbeda. |
| Baca ulang, partai baru, langkah terlewat, mundur–maju | `core/ChessGame.kt`, `core/ChessPosition.kt`, `core/PositionTracker.kt`, `android/FcasSession.kt` | Jaga seluruh 6 kolom FEN, urutan langkah, dan identitas sesi. |
| Buku tidak muncul, skor terbalik | `android/OpeningBooks.kt`, `core/OpeningBook.kt`, `core/UciAnalysis.kt`, `android/EvaluationBar.kt` | Buku dipilih per engine. Pastikan FEN dan perspektif yang digunakan sesuai. |
| Respons tertinggal, timeout | `android/AcasEngine.kt`, `core/MaiaInference.kt`, `core/StockfishEngine.kt`, `core/PolicyRuntime.kt` | Hasil posisi usang tidak boleh tampil. Jangan mengganti respons Fusion yang gagal dengan respons Stockfish biasa. |
| Panel menutupi papan | `android/FloatingPanel.kt`, `android/PanelGeometry.kt`, `android/BoardView.kt` | Papan utama tetap persegi, panel bisa ditempel di bawah, diseret dan diubah ukurannya. |

Skrip kebijakan yang disesuaikan ada di `app/src/main/assets/acas-engines/`, termasuk `native-policy.js`, `engine-host.js`, dan subdirektori untuk Maia3 dan Fusion. Titik merah menandai bidak yang terancam. Belah ketupat kuning menandai ketidakpastian vision.

## Alur Vision lama yang perlu dipertahankan sebagai pilihan

1. Layanan menangkap frame terbaru. Vision mengenali lokasi dan orientasi papan, lalu memperbarui petak yang berubah. Pembacaan awal memerlukan validasi dan kalibrasi tersendiri.
2. Pelacak membuang frame lama dan mengabaikan posisi duplikat. Dua bacaan konsisten atau jeda 145 ms memicu pemeriksaan. Untuk susunan pasti, pencarian dapat melewati hingga empat ply dengan anggaran 5.000 node. Ambang resinkronisasi 480 ms. Nilai ini berasal dari kode saat snapshot.
3. Pada 0.5.11, dua sampai empat petak meragukan yang berubah bisa didamaikan melalui satu ply legal. Setiap petak memerlukan alternatif pengenalan dan setidaknya satu perubahan lain harus pasti. Petunjuk sorotan bisa mempersempit pilihan. Bila kandidat tetap ambigu, tahan keputusan. Jalur satu petak masih dapat menguji beberapa ply. Perbaikan ini memerlukan posisi acuan dan tidak menjamin semua kegagalan saat pratinjau pertama terselesaikan.
4. Setelah langkah legal dikonfirmasi, riwayat diperbarui tanpa menunggu hasil engine. Gunakan FEN awal segmen bersama urutan UCI terverifikasi. Bila segmen kosong, gunakan FEN saat ini. Urutan yang tak diketahui tidak direka. Bila banyak urutan berakhir di satu FEN, mulai segmen baru dari FEN yang sama.
5. Antrean memprioritaskan posisi baru. Pembatalan Maia/Fusion mencapai `OrtSession.RunOptions`, termasuk permintaan yang belum mulai. Uji kembali respons terlambat setelah pembatalan. Buku menggunakan posisi terverifikasi saat ini.
6. Baca ulang seharusnya mempertahankan sejarah. Cocokkan riwayat ditujukan untuk mundur lalu maju ke posisi yang dapat dipastikan. Partai baru membersihkan pelacak, kalibrasi, histori, dan pencarian tanpa menghapus pengaturan serta buku.

## Batas verifikasi dan lanjutan

[Ringkasan QA historis](qa/REPORT.md) berisi bukti regresi yang masih berguna. Build final FP16 dan uji Android penuh belum terkonfirmasi pada snapshot ini. Verifikasi ulang ketiga engine serta dua jalur tampilan pada perangkat yang dipilih Codex. Saat membandingkan akurasi, gunakan langkah permainan yang sama untuk sumber langsung dan Vision.

Kode aplikasi dan tes fungsional tetap tersedia. Profil peluncuran emulator terdahulu, penyesuaian target uji yang spesifik terhadap mesin, dan log setup tidak ikut dikemas. Lihat [sasaran QA](BUILD-QA.md). Dokumentasi dalam FCAS menjelaskan aplikasi lama dan kontrak build proyek.

Port A.C.A.S. belum mencakup semua fitur. README menyebut antara lain varian, Chess960, beberapa profil simultan, Peña dan estimasi Elo sebagai pekerjaan yang tersisa. Proyek chesssrc disebut pengguna sebagai inspirasi awal. Salinan atau rujukan terverifikasi ke proyek tersebut tidak tersedia di snapshot ini.
