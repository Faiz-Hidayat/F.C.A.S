# F.C.A.S. — arahan aktif untuk Codex

**Kerjakan implementasi mode utama yang mengikuti pendekatan Titan Chess.** Pengguna mengubah prioritas sesudah snapshot 0.5.11. Riwayat diskusi tentang vision dan floating panel menjelaskan fitur yang sudah ada. Target berikutnya ada di [spesifikasi mode utama](handoff/MODE-UTAMA.md). Gunakan bahasa Indonesia.

## Urutan kerja

1. Periksa kemampuan lingkungan Codex yang tersedia saat ini. Rancang, siapkan, dan optimalkan sendiri toolchain, perangkat uji, akselerasi, cache, serta otomasi berdasarkan hasil pemeriksaan. Jangan meniru konfigurasi sesi terdahulu atau mengasumsikan kemampuan cloud. Gunakan [sasaran QA](handoff/BUILD-QA.md).
2. Pelajari [referensi TitanCloud](referensi/TitanCloud/README.md) dan petakan apa yang benar-benar dapat dibuktikan mengenai sumber posisi serta pengalaman di papan. Bangun jalur langsung bagi papan F.C.A.S. dan sumber yang menyediakan integrasi resmi atau diizinkan. Teruskan sampai ada implementasi Android yang benar-benar bekerja dan bisa diuji. Dokumentasikan perbedaan yang masih ada terhadap Titan.
3. Jadikan **Langsung** sebagai mode bawaan. Hubungkan perubahan posisi dan riwayat permainan secara terstruktur ke analisis. Tampilkan petunjuk di papan utama. Pemakaian bawaan harus berjalan tanpa tangkapan layar dan tanpa izin tampil di atas aplikasi lain.
4. Pertahankan **Vision** dan **Panel melayang** sebagai dua pilihan terpisah di Setelan. Keduanya nonaktif secara bawaan. Jangan memulai salah satunya saat sumber langsung terputus. Minta izin yang relevan hanya saat pengguna mengaktifkannya.
5. Implementasikan, uji, dan perbaiki secara mandiri. Prioritaskan alur default dari posisi ke tampilan sampai selesai. Uji juga regresi kedua opsi, pergantian sumber, pemulihan riwayat dan pembatalan engine. Buat APK jika toolchain mendukung dan laporkan bukti beserta batasnya.

Akar Gradle ada di `FCAS/`. [Status](handoff/STATUS.md) memetakan source saat ini. [Percakapan](handoff/PERCAKAPAN.md) menyimpan konteks pengguna. Jika paket kecil belum memiliki bobot Maia, ikuti [README](README.md) untuk memulihkannya. Pisahkan biner referensi dari aplikasi. F.C.A.S. tetap dapat dibangun tanpa folder Titan. Pengguna akan melakukan push sendiri lewat Termux.
