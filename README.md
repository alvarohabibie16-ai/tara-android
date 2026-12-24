# TARA — UTARA Intelligence

TARA adalah aplikasi Android berbahasa Indonesia yang dibangun bertahap sebagai fondasi asisten pribadi. Package aplikasi: `com.utaraintellegence.tara`.

## Status saat ini

**Tahap A — fondasi Android:** source Kotlin, Gradle Kotlin DSL, AndroidX, Material Design, tampilan awal, dan konfigurasi target ARM64 tersedia.

Belum tersedia dan tidak berjalan: deteksi kata pemicu “Hey TARA”, penggunaan mikrofon, layanan foreground, speech-to-text, respons Text-to-Speech, AI percakapan, pencarian web, pengingat, pembukaan aplikasi, pembacaan notifikasi, atau penyusunan balasan. Aplikasi Tahap A tidak meminta izin mikrofon dan tidak merekam audio.

## Kompatibilitas

- Minimum Android: 8.0 (API 26).
- Target SDK: 35.
- APK debug dibatasi ke ABI `arm64-v8a`, sesuai perangkat ARM64 seperti Infinix X6831.
- Kompilasi menggunakan JDK 17 dan Android SDK 35.

## Build lokal

Buka repository ini menggunakan Android Studio versi stabil, sinkronkan Gradle, lalu jalankan konfigurasi `app`. Untuk build dari terminal:

```sh
./gradlew --no-daemon :app:assembleDebug
```

APK debug dihasilkan di `app/build/outputs/apk/debug/app-debug.apk`. Build debug ditandatangani dengan debug key lokal dan tidak dimaksudkan untuk distribusi Play Store.

## Build melalui GitHub Actions

1. Buka tab **Actions** di repository.
2. Pilih workflow **Build TARA Android**, lalu tekan **Run workflow**.
3. Setelah build berhasil, unduh artifact `tara-debug-arm64` dari halaman run.
4. Pindahkan APK ke ponsel dan buka file untuk memasangnya. Android mungkin meminta izin memasang aplikasi dari sumber tersebut.

Workflow menyiapkan JDK 17 dan Android SDK 35, membangun APK debug, lalu mengunggah artifact. Workflow Tahap A belum mengunduh model karena integrasi sherpa-onnx belum dilakukan.

## Tahapan berikutnya

- **Tahap B:** sherpa-onnx Keyword Spotter lokal, model serta keyword yang checksum dan konfigurasinya diverifikasi, izin mikrofon, foreground service, notifikasi Stop, AudioRecord, dan wakelock. Fitur ini tidak boleh dinyatakan berfungsi sebelum model serta build-nya diverifikasi.
- **Tahap C:** Android TextToSpeech untuk jawaban “Ya, aku di sini.” dan tombol uji suara.
- **Tahap D:** modul yang dapat dikembangkan untuk STT, percakapan AI, pencarian, pengingat, aksi aplikasi, notifikasi, dan balasan pesan. Fitur-fitur itu memerlukan implementasi dan persetujuan pengguna yang sesuai sebelum digunakan.

Fitur mikrofon kelak harus selalu tampak melalui izin dan notifikasi layanan foreground. TARA tidak boleh meminta atau menyimpan password, PIN, maupun OTP; tindakan penting harus meminta konfirmasi dan kontrol berhenti harus tersedia.
