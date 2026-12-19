# Merapi Watch — prototipe pemantauan regional

Aplikasi JavaScript untuk memantau katalog gempa di sekitar Gunung Merapi dan membuka kanal resmi pemantauan vulkanik. Antarmuka web dapat dipakai di browser; pemantauan saat aplikasi tidak dibuka memerlukan build Android Capacitor dan layanan native yang disertakan.

## Apa yang dipantau

1. **USGS Earthquake Catalog (GeoJSON)** — query katalog gempa dalam radius 150 km dari koordinat Merapi, dengan jendela 24 jam pada dashboard. Layanan Android mengambil jendela 48 jam untuk mengurangi risiko melewatkan data akibat jeda koneksi.
2. **BMKG Data Gempa Bumi** — endpoint JSON gempa terbaru. Endpoint ini menampilkan kejadian terbaru yang dipublikasikan BMKG, bukan feed waveform stasiun Merapi.
3. **MAGMA Indonesia / Badan Geologi** — tautan ke laporan resmi status dan pengamatan Merapi.
4. **Kanal video Badan Geologi** — embed kanal video pantauan visual/seismik. Ketersediaan siaran langsung mengikuti kanal sumber.
5. **Rujukan jaringan waveform** — tautan ke BMKG Waveform Catalog dan GFZ GEOFON. Keduanya bukan koneksi waveform aktif pada versi ini.

Aplikasi ini **belum membaca waveform mentah, amplitudo getaran tanah, RSAM, SSAM, tilt, GPS, atau data sensor internal BPPTKG**. BMKG menjelaskan bahwa jaringan InaTEWS memiliki lebih dari 400 sensor, namun akses waveform/stasiun tertentu memerlukan akses khusus atau MoU. GFZ GEOFON menyediakan API time-series mentah untuk jaringan yang diarsipkan di pusat datanya, tetapi stasiun yang tepat di sekitar Merapi belum diverifikasi/diaktifkan dalam prototipe ini. Katalog gempa eksternal bukan pengganti pengamatan seismik vulkanik lokal.

## Menjalankan versi web

Prasyarat: Node.js dan npm.

```bash
npm install
npm run dev
```

Buka URL yang ditampilkan Vite. Versi browser memperbarui data tiap 5 menit selama tab/halaman aktif. Browser/PWA tidak dapat menjamin pemantauan terus-menerus setelah halaman ditutup atau sistem menidurkan browser.

Untuk membuat build web:

```bash
npm run build
npm run preview
```

## Membuat aplikasi Android dengan layanan latar belakang

Prasyarat: Node.js yang didukung Capacitor 9 (Node 24+), Android Studio, Android SDK, dan JDK sesuai versi Android Gradle Plugin yang dipakai template Capacitor 9.

1. Pasang dependencies dan buat project Android:

   ```bash
   npm install
   npx cap add android
   ```

2. Salin empat file Kotlin dari folder `android-native/` ke:

   `android/app/src/main/java/id/merapi/watch/`

   File: `MonitoringPlugin.kt`, `MonitoringService.kt`, `BootReceiver.kt`, dan `MainActivity.kt`.

3. Gabungkan isi `android-native/AndroidManifest-additions.xml` ke `android/app/src/main/AndroidManifest.xml`:
   - Lima `uses-permission` diletakkan langsung di bawah elemen `<manifest>`.
   - Elemen `<service>` dan `<receiver>` diletakkan di dalam `<application>`.
   - Jangan membuat tag `<manifest>` atau `<application>` bersarang.

4. Pastikan `compileSdk` dan `targetSdk` minimal 34 agar tipe foreground service `specialUse` dan permission-nya dikenal. Ikuti nilai SDK yang disarankan template Capacitor 9 bila lebih tinggi.

5. Pastikan dependency AndroidX Core tersedia di `android/app/build.gradle`:

   ```gradle
   dependencies {
       implementation "androidx.core:core:1.16.0"
   }
   ```

6. Sinkronkan dan buka project:

   ```bash
   npm run build
   npx cap sync android
   npx cap open android
   ```

7. Jalankan dari Android Studio ke perangkat Android. Buka aplikasi, tekan **Aktifkan pemantauan latar belakang**, dan izinkan notifikasi. Ketika aktif, Android menampilkan notifikasi permanen **Merapi Watch aktif**.

### Apa yang dilakukan layanan Android

- Memeriksa katalog USGS dan endpoint gempa BMKG setiap 5 menit sebagai interval target.
- Menghitung jarak episenter terhadap koordinat Merapi.
- Mengirim notifikasi untuk kejadian katalog baru dalam radius 150 km dengan magnitudo minimum M 2,0.
- Menyimpan ID kejadian yang sudah diproses agar notifikasi tidak berulang.
- Berusaha memulai ulang layanan setelah perangkat reboot jika layanan masih berstatus aktif.

Notifikasi pertama setelah aktivasi dipakai sebagai baseline dan tidak mengirim peringatan untuk seluruh kejadian lama yang masih ada di katalog. Ambang magnitudo, radius, dan interval dapat diubah pada pemanggilan plugin di `src/main.js`.

## Batasan operasional Android

Foreground service lebih sesuai untuk pemantauan yang diminta pengguna, tetapi **tidak menjamin proses 100% tanpa putus**. Android dapat menunda pekerjaan jaringan ketika Doze aktif, menerapkan pembatasan baterai, menghentikan proses setelah force-stop, atau menolak auto-start pada kondisi tertentu. Beberapa merek Android juga memiliki pengelolaan autostart/baterai tambahan. Atur aplikasi ke penggunaan baterai tanpa pembatasan dan izinkan autostart bila opsi tersebut tersedia.

Jenis layanan `specialUse` harus dijelaskan secara transparan saat distribusi ke Google Play dan dapat memerlukan deklarasi/review Google Play. APK yang dipasang langsung (sideload) juga tetap tunduk pada kebijakan sistem Android dan pabrikan perangkat.

## Interpretasi dan keselamatan

- Radius 150 km di peta adalah radius pencarian katalog, **bukan zona bahaya**, zona eksklusi, atau rekomendasi evakuasi.
- BMKG dan USGS mempunyai cakupan, sensitivitas, waktu publikasi, dan kebijakan katalog yang berbeda. Jumlah kejadian dari kedua sumber tidak boleh diperlakukan sebagai jumlah sensor lokal.
- Tidak ada penilaian otomatis “Merapi aman/waspada/siaga/awas” dari aplikasi ini. Status vulkanik harus dibaca dari laporan resmi MAGMA/BPPTKG/PVMBG.
- Aplikasi bukan sistem peringatan dini dan tidak boleh dipakai untuk keputusan keselamatan.

## Sumber data

- BMKG — https://www.bmkg.go.id/data/gempabumi
- BMKG InaTEWS Waveform Catalog help — https://repogempa.bmkg.go.id/help
- GFZ GEOFON waveform web services — https://geofon.gfz.de/waveform/webservices/
- Endpoint JSON BMKG — https://www.bmkg.go.id/publik/gempa
- USGS Earthquake Catalog API — https://earthquake.usgs.gov/fdsnws/event/1/
- MAGMA Indonesia — https://magma.esdm.go.id/
- Badan Geologi — https://geologi.esdm.go.id/
- Video pantauan Badan Geologi — https://www.youtube.com/watch?v=hc3m__hH5PY

## Build APK otomatis melalui GitHub Actions

Repositori ini menyertakan workflow `.github/workflows/build-apk.yml`. Setelah source diunggah ke repositori GitHub pada branch `main`, buka tab **Actions**, pilih **Build Merapi Watch APK**, lalu tekan **Run workflow**. Setelah proses berhasil, buka hasil run dan unduh artifact **MerapiWatch-APK**. File APK berada di dalam ZIP artifact tersebut.

Workflow membangun APK debug untuk pemasangan langsung (sideload). APK ini belum ditandatangani sebagai rilis Play Store.
