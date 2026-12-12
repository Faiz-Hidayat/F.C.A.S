# TitanCloud dari berkas pengguna

Kedua ZIP menyimpan isi folder ini secara identik. Tujuan folder ini adalah menyimpan bahan perbandingan secara terpisah dari source F.C.A.S. Arsip berasal dari satu berkas yang diunggah pengguna. Identitas masukan, jumlah entri, versi yang dilaporkan konfigurasi, ukuran, dan SHA-256 per berkas ada di [inventaris.json](inventaris.json).

| Lokasi di bawah `arsip/` | Isi |
| --- | --- |
| `paket/assets/lspatch/modules/com.spike.unsecure.apk` | Modul Titan di dalam paket pengguna, disalin byte demi byte. Ukuran 6.143.528 byte. |
| `isi-modul/` | Seluruh 29 berkas modul yang sama setelah diekstrak. Termasuk DEX, manifest **milik modul**, resources, penanda Xposed, font, ikon, `eco.pgn`, dan library ARM64. |
| `paket/assets/lspatch/` | Loader, library LSPatch untuk arm64-v8a, armeabi-v7a, x86 dan x86_64, modul, serta salinan konfigurasi yang difilter. |
| `paket/classes.dex` | DEX pembungkus luar. Berbeda dari DEX aplikasi dasar dan memuat namespace LSPosed. |
| `paket/lib/arm64-v8a/libtitan_sf.so` | Salinan library Titan pada lapisan luar. SHA-256 sama dengan salinan di dalam modul. |

## Batas pemisahan

Perbandingan nama dan SHA-256 data tanpa kompresi mencakup 9.331 entri paket masukan dan 9.333 entri APK dasar yang tertanam. Ada 9.320 entri identik, 9 tambahan dan 2 entri yang berubah pada paket luar. Sebelas entri hanya ada di APK dasar. Semua entri identik dari lapisan luar dikeluarkan. APK masukan, APK dasar, manifest campuran, DEX aplikasi dasar, resource aplikasi, pustaka native aplikasi, serta buku dan aset dari aplikasi dasar tidak disertakan.

Dari tambahan, hanya APK dasar yang sepenuhnya dibuang. Salinan `config.filtered.json` menghapus `originalSignature` milik aplikasi dasar. Manifest gabungan yang berubah tidak disalin. DEX pembungkus yang berubah dipertahankan. Dua berkas umum OkHttp dalam modul juga ditemukan pada aplikasi dasar. Keduanya bagian dari dependensi modul yang utuh. Nama aplikasi sumber dapat muncul sebagai referensi dalam metadata modul.

Pemeriksaan struktur menemukan kelas di namespace LSPosed dan penanda Xposed. Ini mendukung identifikasi komponen yang dibundel. Bukti ini belum menentukan apakah versi ini membaca posisi melalui vision, sumber data terstruktur, atau kombinasi keduanya. Tidak ada eksekusi biner Titan selama pengemasan. Tidak ada klaim tersedianya source Kotlin/Java asli, layanan cloud, installer LSPosed Manager mandiri atau proyek Xposed lengkap. Yang tersedia adalah berkas terkompilasi dari APK pengguna.

## Penggunaan

Simpan sebagai referensi privat. Lisensi proyek F.C.A.S. tidak memberikan hak baru atas biner pihak ketiga. Periksa izin sebelum membagikan berkas ini. Tidak ada ketergantungan Gradle ke folder referensi. Gunakan [spesifikasi implementasi](../../handoff/MODE-UTAMA.md) untuk menjadikan pendekatan Titan Chess sebagai acuan utama F.C.A.S. Bedakan bukti yang tersedia dan teknik integrasi yang dipilih untuk aplikasi baru.
