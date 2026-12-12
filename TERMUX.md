# Push F.C.A.S. dari Termux Android

Gunakan **FCAS-0.5.11-GitHub.zip**. Tujuannya agar GitHub menampilkan source yang dapat dibaca Codex, jadi ekstrak ZIP dulu. Jalankan per blok di Termux. Berhenti jika suatu blok menghasilkan error. Jangan menempel perintah ke sesi shell yang sedang berada di repo lain.

Paket memuat arsip biner pihak ketiga dan percakapan. Saran awal adalah repo **private**. Pastikan Anda berhak menyimpan dan membagikan berkas itu di GitHub. Jika ingin menyimpan Titan hanya di HP, ikuti pilihan tanpa arsip biner pada langkah 3. Kedua pilihan mempertahankan source Android lengkap.

## 1. Peralatan dan akses Download

Simpan ZIP lengkap di folder Download utama Android. Aktifkan izin ketika Android memintanya.

```bash
pkg update
pkg install git gh unzip coreutils python
termux-setup-storage
```

Setelah izin diberikan, cek nama aktual berkas. Android kadang menambahkan nomor pada nama unduhan. Jika tautan `~/storage/downloads` sudah berfungsi, langkah izin cukup dilakukan sekali.

```bash
ls -lh "$HOME/storage/downloads"/FCAS*.zip
```

## 2. Ekstrak ke direktori privat Termux

Gunakan folder baru agar berkas lama tidak tertimpa. Simpan nama folder yang dicetak agar Anda bisa kembali ke sana setelah membuka sesi baru.

```bash
ZIP="$HOME/storage/downloads/FCAS-0.5.11-GitHub.zip"
unzip -tq "$ZIP"
WORK="$(mktemp -d "$HOME/fcas-import.XXXXXX")"
unzip -q "$ZIP" -d "$WORK"
cd "$WORK/FCAS-GitHub"
pwd
sha256sum --check --quiet SHA256SUMS && echo "Checksum paket cocok"
python tools/pulihkan_model.py
chmod +x FCAS/gradlew
```

Jika pengecekan gagal, periksa apakah unduhan lengkap dan nama berkas sesuai. Folder kerja yang benar berisi `README.md`, `FCAS/`, `AGENTS.md` dan `handoff/`. Jangan melakukan inisialisasi di folder Download Android.

## 3. Buat commit lokal

Ganti nama dan alamat contoh dengan identitas commit Anda. Anda dapat memakai alamat noreply persis seperti yang terlihat di setelan email GitHub. Konfigurasi berikut hanya berlaku untuk repo ini.

```bash
git init -b main
git config user.name "Nama Anda"
git config user.email "alamat-commit-anda@example.com"
git add --all
git update-index --chmod=+x FCAS/gradlew
git status --short
git diff --cached --stat | tail -n 8
git ls-files -s FCAS/gradlew
```

Mode `FCAS/gradlew` harus `100755`. Untuk **repo privat berisi semua isi paket** yang boleh Anda unggah, langsung lanjut ke blok commit.

**Pilihan bila ingin menyimpan biner Titan hanya di HP.** Jalankan blok berikut sebelum commit pertama. Ini hanya menghapus biner dari indeks Git, salinan lokal tetap ada. Daftar checksum otomatis dibuat ulang untuk berkas yang akan di-commit. Inventaris Titan tetap menjelaskan arsip lokal.

```bash
printf '\n/referensi/TitanCloud/arsip/\n' >> .gitignore
git rm -r --cached -- referensi/TitanCloud/arsip
git add .gitignore
git ls-files -z -- . ':!SHA256SUMS' | xargs -0 sha256sum > SHA256SUMS
git add SHA256SUMS
sha256sum --check --quiet SHA256SUMS
```

Lakukan commit setelah memeriksa daftar berkas.

```bash
git commit -m "Import F.C.A.S. 0.5.11 Preview and engineering handoff"
git status --short
git log -1 --oneline
```

## 4. Masuk ke GitHub dari HP

Jalankan sendiri saat siap mengunggah. Ikuti layar login browser GitHub. Biarkan kode autentikasi tetap di perangkat Anda. Jangan menyimpan token di repo atau memasukkannya ke URL remote.

```bash
gh auth login --hostname github.com --git-protocol https --web
gh auth setup-git --hostname github.com
gh auth status --hostname github.com
```

## 5. Pilih satu jalur push

**A. Repo baru** — ganti nama `FCAS` jika nama tersebut sudah dipakai pada akun Anda.

```bash
gh repo create FCAS --private --source=. --remote=origin --push
```

**B. Repo kosong yang sudah dibuat** — ganti `NAMA_AKUN` dan nama repo. Gunakan repo kosong tanpa commit README, LICENSE atau .gitignore otomatis.

```bash
git remote add origin https://github.com/NAMA_AKUN/FCAS.git
git push -u origin main
```

Jika remote sudah berisi riwayat, gunakan clone terpisah dan branch impor yang baru. Bandingkan berkas sebelum menggabungkannya. Hindari force push. Jika repo sebenarnya sudah dibuat oleh langkah A tetapi push terputus, cek dahulu `git remote -v`. Bila origin sudah benar, cukup ulangi `git push -u origin main`.

## 6. Verifikasi dan pindah ke Codex

```bash
git remote -v
git status --short
git rev-parse HEAD
git ls-remote origin refs/heads/main
gh repo view --json url,visibility,defaultBranchRef
```

Hash lokal dan hash branch main di remote harus sama. Pastikan visibilitas sesuai pilihan Anda. Di Codex, buka repo tersebut jika sudah tersedia atau unggah ZIP Codex. Mulai dengan prompt di [README](README.md). Jangan menggabungkan dua folder hasil ekstraksi sebagai dua salinan proyek di satu repo.

## Pemakaian berikutnya

Kembali ke folder dari hasil `pwd` pada langkah 2. Tinjau perbedaan sebelum membuat commit. Daftar SHA256SUMS menggambarkan snapshot impor awal, sehingga perubahan setelah impor memang dapat membuat pemeriksaan awal berbeda.

```bash
git status --short
git diff
git add -p
git diff --cached --stat
git commit -m "Jelaskan perubahan"
git push
```

Untuk berkas baru, gunakan `git add -- jalur/berkas` secara eksplisit. Panduan ini hanya memerlukan Termux untuk mengelola Git. Codex menentukan sendiri lingkungan build dan pengujian berdasarkan [sasaran QA](handoff/BUILD-QA.md).

Rujukan resmi untuk [akses penyimpanan Termux](https://github.com/termux/termux-tools/blob/master/scripts/termux-setup-storage.in), [login gh](https://cli.github.com/manual/gh_auth_login), [kredensial Git](https://cli.github.com/manual/gh_auth_setup-git), dan [pembuatan repo](https://cli.github.com/manual/gh_repo_create).
