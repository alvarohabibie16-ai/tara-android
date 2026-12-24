# TARA — UTARA Intelligence

TARA adalah aplikasi Android berbahasa Indonesia untuk asisten pribadi. Package: `com.utaraintellegence.tara`.

## Status implementasi

- **Tahap A — fondasi Android:** tersedia dan sudah berhasil dikompilasi melalui GitHub Actions.
- **Tahap B — wake word lokal:** source sherpa-onnx KWS, model GigaSpeech, foreground service, izin mikrofon/notifikasi, notifikasi Stop, `AudioRecord`, dan wakelock sudah ditambahkan. Verifikasi build Tahap B sedang menjadi bagian dari run GitHub Actions berikutnya; akurasi dan kestabilan pada Infinix X6831 belum diuji.
- **Tahap C — Text-to-Speech:** respons “Ya, aku di sini.” dan tombol uji suara sudah ditambahkan. Ketersediaan bahasa Indonesia bergantung pada mesin dan data TTS di perangkat.
- **Tahap D — arsitektur:** kontrak modul untuk STT, percakapan, pencarian, pengingat, peluncur aplikasi, pembaca notifikasi, draf balasan, serta gerbang konfirmasi tersedia. Belum ada implementasi untuk kemampuan-kemampuan tersebut.

Model KWS yang dipilih dilatih dengan GigaSpeech berbahasa Inggris. Arsip model memiliki checksum SHA-256 yang diverifikasi, dan token BPE `▁HE Y ▁TA RA` cocok dengan token `▁HE`, `Y`, `▁TA`, `RA` di vocabulary model. Itu memverifikasi konfigurasi aset, bukan akurasi pengenalan di perangkat atau berbagai aksen.

## Kompatibilitas dan privasi

- Minimum Android 8.0 (API 26); target SDK 35.
- APK hanya memuat ABI `arm64-v8a`.
- Layanan hanya dimulai setelah pengguna menekan tombol dan memberi izin mikrofon. Notifikasi permanen menyediakan aksi Stop; wakelock dipakai hanya selama deteksi aktif.
- Aplikasi tidak merekam audio ke penyimpanan atau mengirimkannya ke jaringan. Android menampilkan indikator privasi mikrofon. XOS/Android tetap dapat membatasi layanan dan konsumsi baterai dapat meningkat.
- Aplikasi tidak meminta password, PIN, atau OTP. Tindakan finansial otomatis tidak tersedia. Tindakan penting di masa depan harus melewati konfirmasi pengguna.

## Build lokal

Gunakan JDK 17 dan Android SDK 35. Sebelum build, unduh dependensi native dan model asli lalu verifikasi checksum:

```sh
./scripts/prepare-android-build.sh
./gradlew --no-daemon :app:assembleDebug
```

Script mengambil sherpa-onnx Android AAR `1.12.20` dan model keyword GigaSpeech, memeriksa SHA-256 keduanya, hanya mengekstrak file model yang diperlukan, lalu memastikan token wake word ada di vocabulary. AAR/model tidak disimpan di Git.

APK debug berada di `app/build/outputs/apk/debug/app-debug.apk`. APK debug memakai signing key debug dan bukan untuk distribusi Play Store.

## Build dan instalasi melalui GitHub Actions

1. Buka tab **Actions** di repository dan jalankan **Build TARA Android**.
2. Tunggu job **Build ARM64 debug APK** selesai dengan status sukses.
3. Unduh artifact `tara-debug-arm64` dari halaman run; artifact tersedia selama tujuh hari.
4. Pasang `app-debug.apk` pada ponsel ARM64. Jika diminta, izinkan instalasi dari sumber tempat APK dibuka.
5. Buka TARA, tekan **Tes suara** untuk memeriksa mesin TTS, lalu tekan **Mulai deteksi Hey TARA** dan setujui izin mikrofon serta notifikasi.
6. Untuk berhenti, tekan **Hentikan TARA** di aplikasi atau **Stop** di notifikasi.

Kegagalan unduhan, checksum, atau kompilasi membuat workflow gagal dan menampilkan langkah yang bermasalah.

## Fitur belum dibuat

Speech-to-text umum, mesin percakapan AI, pencarian web, pengingat, membuka aplikasi, membaca notifikasi, dan menyusun balasan pesan hanya memiliki batas modul untuk pengembangan berikutnya. Belum ada fitur-fitur tersebut yang dapat digunakan.
