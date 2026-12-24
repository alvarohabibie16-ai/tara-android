# TARA — UTARA Personal AI Assistant

Prototipe Android pribadi untuk kata pemicu **Hey TARA**. Pengembangan awal dilakukan dari HP; GitHub Actions membangun APK di cloud.

## Tahap 3: uji wake word

Prototipe sherpa-onnx menggunakan model GigaSpeech berbahasa Inggris, memproses audio secara lokal, dan mendeteksi frasa `Hey TARA` dalam uji awal saat aplikasi terbuka. Akurasi 5/5 pada uji singkat di perangkat belum membuktikan keandalan umum.

## Tahap 4: uji layanan foreground

Layanan mikrofon foreground dapat dimulai dari aplikasi yang terlihat. Notifikasi tetap menandakan penggunaan mikrofon dan menyediakan tombol berhenti. Aplikasi meminta izin notifikasi dan mikrofon sebelum mulai; proses deteksi tetap lokal. Partial wakelock dipakai supaya pemrosesan dapat berjalan saat layar padam, sehingga baterai dapat lebih cepat habis. Hentikan layanan setelah pengujian.

Tahap ini hanya menguji layar mati/terkunci setelah layanan dimulai manual. Belum ada auto-start setelah reboot, jaminan berjalan terus, perintah suara, AI, atau respons TTS. Android/XOS masih dapat menghentikan layanan.

## Build

Workflow **Build TARA wake-word prototype** berjalan manual di GitHub Actions, mengambil sherpa-onnx pada revisi yang dipatok, memeriksa SHA-256 model, dan membuat APK debug ARM64. Artifact privat kedaluwarsa setelah tiga hari. Build memakai kuota GitHub Actions akun jika kuota gratis habis.

Setiap build cloud memakai signing key debug sementara. Sebelum memasang build baru, hapus versi TARA prototipe yang lebih lama agar tanda tangan APK tidak bertabrakan.


## Upgrade v1: respons suara

Setelah wake word terdeteksi, aplikasi mencoba mengucapkan respons singkat
"Ya, aku di sini." menggunakan Android TextToSpeech dengan bahasa Indonesia.
Ketersediaan dan suara bahasa Indonesia bergantung pada mesin TTS yang terpasang
di perangkat. Jika mesin atau data bahasa tidak tersedia, deteksi wake word
tetap berjalan tanpa respons suara.

Catatan: perubahan ini adalah source patch, belum merupakan APK yang berhasil
dibangun atau diuji pada perangkat. Uji langsung di perangkat tetap diperlukan.

## Tahap A: perbaikan fondasi

- Deklarasi `<queries>` TTS_SERVICE, pesan error TTS, dan tombol Tes Suara.
- Penanganan Stop, sinkronisasi status, dan pergantian thread audio diperbaiki.

Belum dikompilasi atau diuji di perangkat saat source ini dibuat.

## Pindah ke repository baru

Salin semua file dengan path yang sama, termasuk `.github/workflows/`.
Package aplikasi tetap `com.utaraintellegance.tara`. Jalankan workflow
**Build TARA wake-word prototype** dari tab Actions.
