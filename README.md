# Muse Command

Prototipe APK Android: Muse sebagai otak, web target bebas sebagai tangan.
Tanpa VM.

## Isi

- **Tab Muse** — maksimal 2 akun Muse, sesi terpisah persisten
  (multi-profile WebView; login sendiri, aplikasi tidak login/logout otomatis).
- **Tab Target** — satu web target bebas, alamat bisa diganti dan tersimpan,
  sesi persisten. Contoh: Google Flow, tapi bukan hanya Flow.
- **Tab Command** — ruang command: perintah manual, tombol Stop,
  saklar jalan otomatis, log hasil persisten.

## Cara kerja

1. Pemilik instruksi ke agent Muse di tab Muse.
2. Agent membalas dengan blok perintah terstruktur:

   ````
   ```apk-command
   {"steps":[
     {"action":"open","url":"https://labs.google/fx/tools/flow"},
     {"action":"type","value":"kucing oranye di sawah, sinematik"},
     {"action":"click","text":"Generate"},
     {"action":"wait","ms":60000},
     {"action":"screenshot_text"}
   ]}
   ```
   ````

3. Aplikasi membaca blok itu dari chat, menampilkan langkahnya, dan
   **minta setuju pemilik dulu** (default). Saklar otomatis bisa dinyalakan;
   perintah berbahaya (hapus/bayar/login/dll) tetap selalu ditanya.
4. Langkah dijalankan berurutan di tab Target lewat injeksi JS:
   `open`, `click` (teks/selector), `type` (value, placeholder, submit),
   `scroll`, `wait`, `screenshot_text` (judul+URL+teks halaman),
   `download` (url atau klik teks/selector).
5. Hasil tiap langkah masuk log Command dan dikirim balik ke agent Muse
   sebagai pesan lanjutan. Download tersimpan di `Downloads/Muse Command`.
6. Tombol **Kirim hasil download terakhir ke Muse** di tab Command
   melampirkan file hasil (gambar/video/file, maks 25 MB) ke chat agent
   Muse lewat input lampiran composer, supaya agent bisa menariknya ke VM.
   Tanpa server upload dan tanpa pihak ketiga. Jalur lampiran ini belum
   terbukti di halaman Muse asli; nama/ukuran/path file tercatat di log.

## Batas prototipe v0.1

- Belum teruji di HP / halaman Muse / web target asli.
- Selector composer Muse dan elemen target adalah tebakan luas +
  polling; kegagalan dilaporkan apa adanya di log, bukan diklaim berhasil.
- Halaman yang memblokir WebView / butuh captcha tetap butuh tangan pemilik.
- Ikon masih bawaan Android; logo AI dipilih pemilik di versi berikutnya.

Package: `com.kuro.musecommand` (terpisah dari Muse Deck Switcher).
