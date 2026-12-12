# F.C.A.S. 0.5.11 Preview

**Paket lengkap untuk repo privat** • Snapshot 12 Desember 2026

Paket untuk push lewat Termux memuat source Android, tes, model Maia 3 FP16, referensi Titan, dan instruksi terbaru untuk Codex. Konfigurasi penyediaan emulator lama dikeluarkan.

## Tugas utama Codex

**Implementasikan pendekatan Titan Chess sebagai jalur utama.** Gunakan posisi langsung dari sumber permainan yang didukung dan tampilkan hasil analisis pada papan utama. Sediakan Vision dan Panel melayang sebagai opsi terpisah di Setelan. Keduanya nonaktif secara bawaan. Codex memilih dan menyiapkan lingkungan build, akselerasi dan QA sendiri berdasarkan kapabilitas yang tersedia.

Ini paket penerusan pekerjaan. Source F.C.A.S. tetap pada 0.5.11. Perubahan mode di atas merupakan tugas berikutnya untuk Codex. [Baca spesifikasi](handoff/MODE-UTAMA.md) sebelum memulai. Untuk memindahkan proyek dari Android, ikuti [panduan Termux](TERMUX.md).

## Prompt untuk membuka sesi Codex

> Baca AGENTS.md dan handoff/MODE-UTAMA.md. Lanjutkan sampai implementasi, pengujian end-to-end dan build APK. Jadikan pendekatan Titan Chess sebagai mode utama. Verifikasi referensinya, implementasikan pembaruan posisi langsung serta analisis di papan utama, dan jadikan Vision serta Panel melayang dua pilihan terpisah yang defaultnya mati. Jangan aktifkan capture atau panel otomatis. Siapkan dan optimalkan sendiri lingkungan cloud, perangkat uji dan otomasi berdasarkan sumber daya yang benar-benar tersedia. Tangani QA secara mandiri. Laporkan dukungan per sumber dan batas verifikasinya dalam bahasa Indonesia. Saya melakukan push sendiri dari Termux.

## Isi yang perlu dibuka

| Jalur | Kegunaan |
| --- | --- |
| [AGENTS.md](AGENTS.md) | Instruksi ringkas untuk Codex |
| [handoff/MODE-UTAMA.md](handoff/MODE-UTAMA.md) | Prioritas terbaru, perilaku default, integrasi, dan kriteria penerimaan |
| [FCAS/](FCAS/README.md) | Proyek Android, Gradle wrapper, tes, skrip native, aset aplikasi dan lisensi |
| [handoff/PERCAKAPAN.md](handoff/PERCAKAPAN.md) | 35 pesan pengguna yang tersedia dan ringkasan pekerjaan asisten. Jawaban lengkap dan gambar lama tidak tersedia. |
| [handoff/STATUS.md](handoff/STATUS.md) | Peta source, keputusan, gejala, apa yang sudah diuji dan pekerjaan terbuka |
| [handoff/BUILD-QA.md](handoff/BUILD-QA.md) | Tujuan QA dan kebebasan memilih lingkungan di Codex |
| [handoff/qa/](handoff/qa/REPORT.md) | Bukti regresi dan PGN bot lokal |
| [referensi/TitanCloud/](referensi/TitanCloud/README.md) | Modul Titan, isi modul, komponen LSPatch/Xposed dan inventaris SHA-256, terpisah dari proyek |
| [TERMUX.md](TERMUX.md) | Ekstraksi, commit, push privat dan verifikasi dari Android |
| [SHA256SUMS](SHA256SUMS) | Checksum isi snapshot ini sebelum diedit. Berkas checksum tidak menghitung dirinya sendiri. |

## Periksa snapshot

Jalankan dari folder yang berisi README ini. Tentukan toolchain build berdasarkan kebutuhan proyek. Di Termux perintah Python dapat bernama `python`.

```bash
sha256sum --check --quiet SHA256SUMS && echo "Semua berkas snapshot cocok"
```

Bila menggunakan paket lengkap, validasi model dengan `python3 tools/pulihkan_model.py`. Bila menggunakan paket kecil, model FP16 satu-satunya berkas proyek yang tidak ada. Pilih satu sumber lokal untuk memulihkannya. Skrip memeriksa ukuran dan SHA-256, bekerja tanpa login atau jaringan, dan tidak menimpa model yang sudah ada.

```bash
# Contoh jika ZIP lengkap ada di folder induk
python3 tools/pulihkan_model.py ../FCAS-0.5.11-GitHub.zip

# Atau jika kedua arsip sudah diekstrak berdampingan
python3 tools/pulihkan_model.py ../FCAS-GitHub
```

Jika hanya paket kecil yang tersedia, pilihan lain adalah mengambil aset dari revisi upstream yang digunakan proyek. Jalankan di lingkungan yang bisa mengakses repo publik. Jika hash berbeda, gunakan ZIP lengkap sebagai sumber yang sudah diuji. Tidak diperlukan clone A.C.A.S. untuk paket lengkap. Hanya aset A.C.A.S. yang sudah menjadi bagian dari aplikasi F.C.A.S. disertakan.

```bash
git clone --filter=blob:none --no-checkout https://github.com/Psyyke/A.C.A.S.git ../acas-upstream
git -C ../acas-upstream checkout 95c0d0014d6ca1bfcd17ffee37dc9d5e902ec764 -- app/assets/engines/Maia3/model/maia3_simplified.onnx
python3 tools/pulihkan_model.py ../acas-upstream
```

## Hal yang perlu diketahui

Paket ini mengangkut source terverifikasi dan catatan pengujian. APK F.C.A.S. untuk instalasi, cache, riwayat .git, kunci privat dan SDK tidak dibundel. APK modul yang ada di folder referensi bukan aplikasi F.C.A.S. Proyek Android tidak bergantung pada berkas Titan. Jangan menganggap laporan QA lama sebagai kelulusan menyeluruh. Periksa kembali timeout Maia/Fusion dan cakupan UI dalam [catatan teknis](handoff/STATUS.md).
