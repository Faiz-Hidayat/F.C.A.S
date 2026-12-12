# Tes Android yang tersedia pada snapshot

Rancang lingkungan baru sesuai [sasaran QA](../../../handoff/BUILD-QA.md). Inventaris berikut menjelaskan cakupan tes lama. Pilihan platform dan konfigurasi diserahkan kepada Codex. Untuk mode Langsung yang diusulkan, tambahkan jalur E2E terpisah yang dapat membuktikan bahwa aplikasi bekerja tanpa capture dan tanpa panel.

| Berkas | Fungsi | Batas |
| --- | --- | --- |
| `fixture/BoardActivity.java` | Papan visual independen untuk uji Vision | Hanya menggambar posisi |
| `oracle/Oracle.java` | Memantau state aplikasi uji dan membantu interaksi UI | APK instrumen memerlukan tanda tangan yang cocok |
| `oracle/EngineOracle.java` | Menguji buku EPD, Stockfish, Maia, dan Fusion | Hasil komponen perlu dikonfirmasi lagi di UI |
| `build_companions.py` | Membangun APK pendamping untuk suite lama | Sesuaikan dengan toolchain uji yang dipilih |
| `run.py` | Skenario pengujian layar, panel, dan komponen lama | Mengosongkan data target dan hanya menerima emulator sekali pakai. Gunakan harness lain bila tipe perangkat berbeda. |
| `render_match.py`, `HostReplay.kt` | Replay papan dan pemeriksaan hasil vision terhadap FEN pembanding | Tidak membuktikan perilaku aplikasi Android penuh |
| `requirements.txt` | Dependensi Python untuk fixture catur | Renderer gambar juga menggunakan Pillow |

PGN pembanding tersedia di [bot-game.pgn](../../../handoff/qa/files/bot-game.pgn). Periksa dua orientasi, posisi setelah 1.e4, balasan EPD e7e5, kedua rokade, dan skenario melewatkan ply 2, 3, 9. Periksa tampilan panel, jeda, baca ulang, pemulihan tangkapan gelap, langkah mundur–maju dan pergantian partai bila Vision diaktifkan.

Uji pengembangan selanjutnya perlu mencakup sumber posisi langsung dan kombinasi opsi pada [spesifikasi mode](../../../handoff/MODE-UTAMA.md).
