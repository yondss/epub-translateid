# EPUB Translator (Android)

Aplikasi Android native untuk menerjemahkan file buku/novel `.epub` dengan tetap menjaga struktur asli EPUB (`mimetype` uncompressed pertama, OPF, NCX, NAV, CSS, gambar, font, dan format inline).

## Fitur Utama
- **4 Mesin Penerjemah:**
  - **Google Translate** (gratis, tanpa API key, batch cepat dengan fallback per-paragraf otomatis).
  - **MyMemory API** (gratis, auto-split <= 430 byte UTF-8, deteksi aksara otomatis bila `auto`, dukungan email opsional untuk kuota 50.000 karakter/hari).
  - **Gemini API** (terjemahan sastra/natural dengan model preset seperti `gemini-2.5-flash` / `gemini-2.5-flash-lite` / `gemini-2.5-pro` atau ketik manual nama model apa saja, batch JSON terstruktur, dukungan glosarium/instruksi gaya, dan tombol tes koneksi).
  - **DeepL API** (Free/Pro terdeteksi otomatis dari akhiran key `:fx`, batch multi-teks, pemetaan bahasa termasuk `ZH-HANS`/`ZH-HANT` dan `EN-US`, serta tombol tes koneksi).
- **Rotasi Proxy (Opsional, untuk 429):** Mengambil daftar proxy HTTP publik dari sumber populer (Monosans, Proxifly, TheSpeedX, ProxyScrape, atau URL kustom), menguji konektivitas secara paralel, lalu merotasi proxy sehat untuk semua engine. Proxy yang terkena 429/5xx atau gagal koneksi diistirahatkan sementara; jika tidak ada proxy sehat, aplikasi fallback ke koneksi langsung.
  - **Catatan keamanan:** Proxy publik gratis tidak terpercaya dan sering mati. Trafik API tetap terenkripsi HTTPS, tetapi operator proxy dapat melihat metadata koneksi. Fitur ini default nonaktif, bersifat best-effort, dan berpotensi melanggar ToS penyedia layanan.
- **Auto-Resume Berbasis SQLite:** Progres disimpan per batch ke database SQLite lokal. Jika koneksi putus, kuota habis, atau proses dihentikan, cukup jalankan ulang untuk melanjutkan dari segmen terakhir.
- **Mode Bilingual (Opsional):** Menyimpan paragraf asli + terjemahan berurutan (tanpa duplikasi `id` XML).
- **Preservasi Format Inline & Furigana:** Tag seperti `<i>`, `<b>`, `<a>`, `<br/>`, `<img>` dipertahankan; bacaan furigana `<rt>`/`<rp>` diabaikan saat terjemahan agar kalimat LN Jepang lebih bersih.
- **Foreground Service (`dataSync`):** Tetap berjalan di latar belakang meski layar mati, lengkap dengan notifikasi progres dan tombol **Hentikan**.
- **Storage Access Framework (SAF) & FileProvider:** Tidak memerlukan izin penyimpanan luas (`MANAGE_EXTERNAL_STORAGE`).

## Cara Compile APK via GitHub Actions
1. Buat repository baru di GitHub.
2. Upload **semua isi** arsip ZIP ini ke **root** repository (pastikan file `.github/workflows/build.yml` berada langsung di root repo).
   - **Penting:** Upload lewat drag-and-drop browser GitHub terkadang melewatkan folder tersembunyi `.github/`. Sebaiknya gunakan **Git CLI** atau **GitHub Desktop**, atau buat file `.github/workflows/build.yml` secara manual lewat tombol *Add file -> Create new file* di GitHub jika memakai browser.
   ```bash
   git init
   git add .
   git commit -m "Initial commit: EPUB Translator Android"
   git branch -M main
   git remote add origin https://github.com/<username>/<repo>.git
   git push -u origin main
   ```
3. Buka tab **Actions** di repository GitHub.
4. Workflow **Build Android APK** akan berjalan otomatis (atau klik **Run workflow** secara manual).
5. Setelah selesai (centang hijau), buka hasil run tersebut lalu unduh artifact **`EpubTranslator-APK`** (`EpubTranslator-v1.0.0-debug.apk`) dan install di HP Android.

## Spesifikasi Build
- Android Gradle Plugin: `8.5.2`
- Gradle: `8.7` (dipasang otomatis di GitHub Actions)
- JDK: `17` (Temurin)
- `minSdk`: `24` (Android 7.0+)
- `compileSdk` / `targetSdk`: `34`
- Library eksternal minimal: AndroidX AppCompat/Core/Activity/Annotation, Material Components 3 (`1.11.0`), dan Jsoup (`1.17.2`).
- Tidak ada library HTTP/proxy tambahan: rotasi proxy memakai `java.net.Proxy` + `HttpURLConnection` bawaan Android.
