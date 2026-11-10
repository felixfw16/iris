# Arsitektur IRIS: Biaya AI, Mode Offline, Gateway, dan Jarak

Per 1 November 2026. Dokumen ini melanjutkan [REKOMENDASI_ARSITEKTUR.md](REKOMENDASI_ARSITEKTUR.md) dan memakai harga terbaru. Tiap angka diberi label **terukur** (dijalankan di sini), **sumber** (publikasi), atau **asumsi/estimasi** (perhitungan yang harus dibuktikan).

## Ringkasan keputusan

1. **Biaya AI bukan masalah, selama video tidak dikirim terus-menerus ke cloud.** Satu foto sekitar Rp3–8. Yang mahal adalah streaming: 1 frame per detik menghabiskan sekitar Rp10.000 per jam per pengguna. Jadi YOLO menangani real-time di HP, dan LLM hanya dipanggil saat pengguna meminta.
2. **Pakai tiga lapis.** Lapis 0 di HP untuk semua orang (YOLO, OCR, jarak, Whisper, TTS; ±100 MB). Lapis 1 adalah Gemma yang diunduh atas pilihan pengguna. Lapis 2 adalah cloud lewat gateway.
3. **Gemma diunduh terpisah, tidak masuk APK.** Instalasi tetap kecil, jadi yang tidak mau mengunduh 2,6 GB tetap bisa memakai aplikasi. Google Play juga membatasi modul dasar 200 MB.
4. **Keunggulan mode offline adalah privasi dan tanpa kuota, bukan kecepatan.** Jual sebagai "Mode Privat": dokumen, obat, tagihan, dan wajah tidak pernah keluar dari HP.
5. **Gateway memakai Cloudflare Worker** dengan kuota per perangkat, batas anggaran global, dan API berbayar. Free tier hanya untuk pengembangan, karena datanya boleh dipakai Google untuk meningkatkan produk.
6. **Jarak diselesaikan dengan fusi geometri, bukan satu model.** Geometri lantai + pinhole + depth yang dikalibrasi otomatis oleh lantai. Jika metode bertentangan, aplikasi berkata "jarak belum pasti".

---

## 1. Apakah AI benar-benar mahal?

Harga dari [halaman resmi Gemini API](https://ai.google.dev/gemini-api/docs/pricing). Perhitungan memakai **asumsi** 1.300 token masuk (foto + prompt), 100 token keluar, dan kurs Rp17.000/USD. Pastikan jumlah tokennya dari `usageMetadata` respons.

| Model | Input / output per 1 juta token | Per foto | 30 foto/hari selama sebulan | 1 frame/detik selama 1 jam |
| --- | --- | --- | --- | --- |
| Gemini 2.5 Flash-Lite | $0,10 / $0,40 | ±Rp3 | ±Rp2.600 | ±Rp10.400 |
| Gemini 3.1 Flash-Lite | $0,25 / $1,50 | ±Rp8 | ±Rp7.300 | ±Rp29.000 |
| Gemini 2.5 Flash | $0,30 / $2,50 | ±Rp11 | ±Rp9.800 | ±Rp39.000 |
| Gemini 3.6 Flash | $0,75 / $3,75 | ±Rp23 | ±Rp20.700 | ±Rp83.000 |

Kolom terakhir adalah alasan rancangan awal "AI real-time" terasa mahal. Solusinya bukan mencari model gratis, tetapi membagi tugas:

| Tugas | Frekuensi | Dikerjakan oleh | Biaya token |
| --- | --- | --- | --- |
| "Ada apa di depan?" terus-menerus | Tiap ±1 detik | YOLO di HP | Rp0 |
| Baca tulisan, nominal uang | Saat diminta | OCR di HP | Rp0 |
| Ukur jarak | Saat diminta | Geometri + depth di HP | Rp0 |
| "Jelaskan foto ini" | Saat diminta, beberapa kali sehari | Gemma atau cloud | Rp0 atau Rp3–8 |

Tanpa langganan, 1.000 pengguna aktif dengan 30 foto per hari menghabiskan sekitar $150/bulan di 2.5 Flash-Lite. Untuk skripsi dengan puluhan penguji, biayanya di bawah $5.

**Model gratis tidak cocok untuk produksi.** Batas harian free tier Flash-Lite berbeda-beda antarsumber, [100](https://agentdeals.dev/gemini-api-pricing-changes) sampai [1.500](https://yingtu.ai/en/blog/google-gemini-api-free-tier) permintaan per hari, dan berlaku per proyek, bukan per pengguna. Satu proyek gratis tidak cukup untuk banyak pengguna, dan foto pengguna boleh dipakai untuk meningkatkan produk Google. Gunakan untuk pengembangan saja.

---

## 2. Mode offline: bagus untuk pengguna atau tidak?

### Yang didukung data

- **Tunanetra memang menginginkan pemrosesan di perangkat.** Studi wawancara [21 partisipan tunanetra dan low-vision](https://arxiv.org/abs/2507.00286v1) mencatat preferensi pada on-device processing dan jaminan tanpa penyimpanan data. Abstraknya tidak menyebut berapa orang yang memilih ini.
- **Layanan bantuan visual sering tidak transparan.** Dari [13 kebijakan privasi layanan bantuan visual](https://dx.doi.org/10.1145/3517384), hanya dua yang menyebut apakah data visual dipakai mengembangkan AI. Penelitian lain menunjukkan pengguna tunanetra [ingin memegang kendali atas keputusan privasi](https://deepblue.lib.umich.edu/items/edecac0c-110d-4600-b24a-0f6beb36d86e).
- **Ukuran besar menurunkan konversi instalasi.** Google melaporkan [setiap tambahan 6 MB berkorelasi dengan penurunan konversi 1%](https://medium.com/googleplaydev/shrinking-apks-growing-installs-5d3fcba23ce2) untuk APK di bawah 100 MB, dan efeknya lebih kuat di pasar berkembang. Data ini dari 2017 dan bersifat korelasi, tetapi cukup jadi alasan memisahkan model dari instalasi.
- **Biaya unduhnya kecil dan sekali bayar.** 2,59 GB × ±Rp4.300/GB ([Cable.co.uk 2023](https://en.tempo.co/read/1797766/it-expert-reacts-to-report-that-indonesia-ranks-17th-in-cheapest-mobile-data-plans), belum ada angka 2026) ≈ Rp11.000. Pada [kecepatan median Indonesia 63 Mbps](https://databoks.katadata.co.id/teknologi-telekomunikasi/statistik/6a604db869d80/internet-mobile-ri-masih-tergolong-lambat-di-asia-tenggara-pada-juni-2026), unduhan butuh sekitar 6 menit jika stabil.

### Yang belum ada datanya

Saya **tidak menemukan** penelitian tentang kesediaan tunanetra Indonesia mengunduh model 2–3 GB, maupun data jenis HP yang mereka pakai. Ini celah yang bisa diisi skripsimu dengan survei kecil (15–30 responden, misalnya lewat Pertuni):

1. Merek, RAM, dan sisa penyimpanan HP. Banyak responden tidak tahu RAM-nya, jadi minta mereka membuka aplikasi kecil yang membacakannya.
2. Paket data bulanan dan ketersediaan Wi-Fi.
3. Seberapa sering memotret dokumen pribadi, obat, atau uang.
4. Pilihan konkret: "Unduh 2,6 GB sekali, jawaban ±30 detik, foto tidak keluar dari HP" vs "Tanpa unduh, jawaban ±3 detik, foto dikirim ke Google, 30 foto per hari".
5. Berapa detik maksimal yang masih bisa diterima untuk menunggu jawaban.

### Kesimpulan: keunggulan yang wajib dimiliki

Mode offline **kalah** di kecepatan dan kualitas jawaban pada HP kelas menengah. Jadi jangan dijual sebagai pengganti cloud. Keunggulan nyatanya:

| Keunggulan | Kenapa cloud tidak bisa menyamai |
| --- | --- |
| **Mode Privat**: resep, tagihan, surat, dan wajah tidak keluar dari HP | Cloud selalu mengirim foto |
| **Tanpa kuota**: tanya sebanyak apa pun | Cloud harus dibatasi agar biaya tidak bocor |
| **Tetap jalan** di lift, basement, daerah sinyal lemah, atau saat kuota habis | Cloud gagal total |
| **Tanpa biaya berjalan** bagi pengembang | Cloud membebani anggaran setiap foto |

Rancangan alurnya: tawarkan unduhan setelah pengguna merasakan manfaat aplikasi, bukan saat pertama dibuka. Unduh lewat Wi-Fi secara bawaan, bisa dilanjutkan jika putus, dan beri tahu ukurannya lewat suara. Sembunyikan tawaran ini pada HP yang tidak akan sanggup (lihat 3.2).

---

## 3. Gemma vs Qwen

### 3.1 Hasil demo

**Terukur** di laptop ini (i7-1260P, RTX 3050 4 GB, WebGPU, ONNX q4f16), 3 gambar × 3 pertanyaan. Sampelnya kecil dan ini **bukan kecepatan HP**, jadi yang bisa dibaca hanya perbandingan kasarnya. Semua jawaban ada di [demo/hasil_benchmark.json](demo/hasil_benchmark.json).

| | Gemma 4 E2B | Qwen3.5-0.8B |
| --- | --- | --- |
| Ukuran unduhan demo | 3,38 GB | 0,65 GB |
| Berkas LiteRT-LM untuk HP | 2,59 GB CPU; 2,01 GB GPU | 1,16 GB |
| Median waktu ke token pertama | **2,6 dtk** | 62,5 dtk (22 dtk pada gambar 448 px) |
| Median waktu total | **7,7 dtk** | 64,9 dtk |
| Median kecepatan menulis | 4,6 token/dtk (13 pada jawaban panjang setelah pemanasan) | **25,1 token/dtk** |
| Baca label obat | **Persis, semua baris benar** | 3 salah ketik: "penurunan", "peradai", "Jauhan" |
| Jelaskan label obat | Benar | **Salah berbahaya**: "untuk anak-anak", "minum 12 hari sebelum konsumsi" |
| Baca tulisan di bus | Sebagian besar benar, termasuk "EMT MADRID" dan "cero emisiones" | **Gagal**: mengulang "TINJUR / IMADRI" sampai batas token |
| Foto tanpa tulisan | **Salah**: mengulang kalimat prompt sebagai "tulisan" | Benar: "Tidak ada tulisan" |
| "Ada halangan?" dengan dua orang persis di depan kamera | **Berbahaya**: "Tidak ada halangan" | "Tidak yakin" |

Empat kesimpulan:

1. **Gemma lebih layak, terutama karena akurasinya.** Pada label obat, Gemma benar dan Qwen memberi instruksi dosis yang salah. Untuk pengguna tunanetra yang tidak bisa memeriksa ulang, ini penentu utama, jadi 2,6 GB sepadan.
2. **Jawaban Qwen yang "tidak jelas" di aplikasi punya penyebab tambahan.** Aplikasi hanya mengirim teks, sehingga Qwen tidak pernah melihat foto. Dengan gambar, Qwen di sini sudah menjawab cukup nyambung. Keputusan memilih Gemma tetap berlaku, tetapi perbaikan terpentingnya adalah mengirim gambar, apa pun modelnya.
3. **Qwen lambat di tahap gambar, bukan saat menulis.** Encoder visualnya jauh lebih lambat pada runtime ini, sedangkan penulisannya lima kali lebih cepat. Pada LiteRT-LM di HP perbandingannya bisa berbeda, jadi jangan menyimpulkan kecepatan HP dari angka ini.
4. **Kedua LLM tidak boleh menentukan keselamatan.** Gemma menjawab "tidak ada halangan" padahal ada dua orang di depan kamera. Pertanyaan halangan, jarak, dan keselamatan harus dijawab lapis 0 (YOLO + fusi jarak), dan aplikasi tidak boleh menyatakan jalan aman.

Satu temuan di luar LLM: pada foto bus, YOLOv8n Open Images hanya menemukan satu orang dan alas kaki, sedangkan busnya sendiri lolos dari threshold 0,4. Narasi "belum ada objek" dari YOLO tidak berarti area kosong, jadi perlu diuji per kelas (`evaluation/object_trials.csv`) dan kelas yang tidak berguna seperti alas kaki sebaiknya tidak dibacakan.

Gemma juga bisa memakai audio langsung, sehingga pada HP yang sudah memasangnya Whisper bisa dilewati. Saya belum menguji jalur ini.

### 3.2 Apakah Gemma menggerogoti CPU HP?

**Belum terukur di HP.** Data yang ada hanya dari flagship.

| Sumber | Perangkat | Backend | Token/dtk | Token pertama | Memori puncak |
| --- | --- | --- | --- | --- | --- |
| [Kartu model resmi](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) | S26 Ultra | CPU 4 thread | 46,9 | 1,8 dtk | 1.733 MB |
| Kartu model resmi | S26 Ultra | GPU | 52,1 | 0,3 dtk | 676 MB (CPU) |
| **Estimasi** | Redmi Note 13 5G (Dimensity 6080) | CPU 4 thread | **2–8** | **10–40 dtk termasuk gambar** | ±1,7 GB |

Estimasi ini gabungan dua hal: skor Geekbench [8 Elite Gen 5 ±11.000–12.000](https://www.notebookcheck.net/MediaTek-Dimensity-9500-vs-Snapdragon-8-Elite-Gen-5-Early-CPU-and-GPU-benchmarks-indicate-a-win-for-Qualcomm.1126321.0.html) dibanding Dimensity 6080 yang dari ingatan saya ±2.000 (belum diverifikasi), serta [perkiraan pihak ketiga 2–5 token/detik](https://dev.to/alichherawalla/how-to-run-gemma-4-on-your-android-phone-in-2026-locally-no-cloud-1e39) untuk CPU kelas menengah. Jawaban 60 token berarti **sekitar 20–70 detik**.

Jawaban untuk pertanyaanmu: **ya, CPU akan penuh selama menjawab, tetapi hanya selama itu.** Selama LLM tidak dijalankan terus-menerus, dampaknya terbatas. Dengan **asumsi** daya SoC 5 W dan baterai 19 Wh, satu jawaban 45 detik memakai sekitar 0,3% baterai. Risiko sebenarnya ada di tiga hal:

- **RAM.** 1,7 GB aman di HP 8 GB, berisiko di 6 GB, dan kemungkinan gagal di 4 GB.
- **Panas** saat tanya-jawab beruntun. Saya tidak menemukan data beban panjang atau throttling untuk HP kelas menengah.
- **Waktu tunggu.** 40 detik terasa lama bagi pengguna yang tidak bisa melihat progres. Karena itu hasil YOLO dibacakan dulu, dan aplikasi memberi tahu status lewat suara.

**Aturan perangkat (usulan, sesuaikan dengan hasil ukur):**

| Kondisi | Perilaku |
| --- | --- |
| RAM ≥ 8 GB, penyimpanan kosong ≥ 5 GB | Tawarkan Gemma |
| RAM 6 GB | Tawarkan dengan peringatan, uji dulu dengan benchmark 1 pertanyaan |
| RAM < 6 GB | Jangan tawarkan; pakai lapis 0 + cloud |
| Hasil benchmark < 3 token/detik | Sarankan cloud, simpan Gemma untuk Mode Privat saja |

### 3.3 Cara mengukur di Redmi (±30 menit)

Tidak perlu menulis kode. Ini langkah paling berharga berikutnya:

1. Pasang [Google AI Edge Gallery](https://github.com/google-ai-edge/gallery), unduh Gemma 4 E2B, pilih **CPU**, lalu **GPU**.
2. Pada tiap backend, kirim foto + "Jelaskan foto ini" 10 kali. Catat token pertama dan token/detik yang ditampilkan aplikasi.
3. Selama itu, sambungkan `adb` dan catat suhu dan baterai:

   ```bash
   adb shell dumpsys battery
   ```

   ```bash
   adb shell dumpsys thermalservice
   ```

4. Ulangi 30 pertanyaan beruntun untuk melihat apakah kecepatannya turun karena panas.

Varian GPU (`gemma-4-E2B-it-gpu.litertlm`, [2,01 GB](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm)) lebih kecil daripada varian CPU 2,59 GB. Mali-G57 di Redmi tergolong lemah dan belum tentu lebih cepat, jadi uji keduanya.

### 3.4 Jalur Gemini Nano (AICore)

Di HP yang didukung, Google menyediakan model setara Gemini Nano lewat AICore dan [ML Kit GenAI Prompt API](https://developers.google.com/ml-kit/genai). Model ini sudah terpasang di sistem, jadi tidak perlu diunduh oleh aplikasi, dan menerima gambar + teks.

Jalur ini bukan pengganti Gemma yang diunduh:

- **Perangkat terbatas.** Versi `nano-v4` hanya ada di Pixel 11 dan Galaxy Z Flip8/Fold8. Xiaomi yang terdaftar hanya Xiaomi 15/17 dan Pad Mini, jadi Redmi Note 13 5G tidak masuk.
- **Hasil bisa berbeda dari Gemma 4 E2B.** Bobot, kuantisasi, dan versi diatur Google per perangkat, dan dokumentasinya menyebut keluaran bisa berbeda antarversi.
- **Batasan lain:** konteks <4.000 token, kuota per aplikasi, hanya saat aplikasi di layar depan, dan dukungan Bahasa Indonesia tidak disebut.

Router memeriksa ketersediaan AICore lebih dulu. Jika tersedia, pakai Gemini Nano; jika tidak, tawarkan unduhan Gemma; jika HP terlalu lemah, pakai cloud.

---

## 4. Arsitektur

```mermaid
flowchart TB
    subgraph L0["Lapis 0: di HP, semua pengguna, ±100 MB"]
        CAM[Kamera + sensor rotasi] --> YOLO[YOLO objek]
        CAM --> OCR[OCR + aturan rupiah]
        CAM --> DIST[Fusi jarak]
        MIC[Mikrofon] --> STT[Whisper tiny]
        NAR[Narasi template] --> TTS[TTS Indonesia]
    end
    subgraph L1["Lapis 1: di HP, pilihan pengguna, 2-2,6 GB"]
        GEMMA[Gemma 4 E2B]
    end
    STT --> ROUTER{Router}
    YOLO --> NAR
    OCR --> NAR
    DIST --> NAR
    ROUTER -->|objek, tulisan, uang, jarak| L0
    ROUTER -->|jelaskan + Mode Privat atau offline| GEMMA
    ROUTER -->|jelaskan + online| GW
    GEMMA --> NAR
    subgraph L2["Lapis 2: cloud"]
        GW["Gateway Cloudflare Worker<br/>registrasi, kuota, anggaran, log tanpa isi"]
        GW --> P1[Gemini Flash-Lite berbayar]
        GW -.gagal.-> P2[Penyedia cadangan]
    end
    GW --> NAR
    GW -.timeout, kuota habis.-> GEMMA
```

### 4.1 Aturan router

| Permintaan | Jalur | Alasan |
| --- | --- | --- |
| Objek, jarak, tulisan, rupiah, wajah | Selalu lapis 0 | Cepat, gratis, tidak mengarang |
| "Jelaskan" dengan Mode Privat aktif | Hanya Gemma. Jika belum terpasang, tolak dan jelaskan alasannya | **Tidak pernah diam-diam jatuh ke cloud** |
| "Jelaskan", online, kuota ada | Bacakan template YOLO dulu, lalu gateway | Pengguna langsung mendapat jawaban awal |
| "Jelaskan", gateway gagal atau >8 dtk | Gemma jika ada; jika tidak, tetap template dan katakan online gagal | Tidak pernah diam saja |
| Tanya umum tanpa kamera | Gemma atau gateway | Tanpa gambar, jadi lebih cepat dan murah |

Hasil lapis 0 dinarasikan tanpa LLM, seperti aturan aplikasi sekarang. LLM tidak boleh menjawab jarak dalam meter, identitas orang, nominal uang, atau keamanan menyeberang.

### 4.2 Gateway: kontrak API

Satu Worker, empat endpoint:

| Endpoint | Fungsi |
| --- | --- |
| `POST /v1/register` | Tukar token [Play Integrity](https://developer.android.com/google/play/integrity) dengan JWT perangkat anonim. Tanpa akun, tanpa API key |
| `POST /v1/describe` | JPEG ≤1024 px dan ≤300 KB + `mode` (`describe`, `read`, `question`) + teks opsional. Mengalirkan jawaban |
| `GET /v1/quota` | Sisa kuota agar aplikasi bisa memberi tahu lewat suara |
| `GET /v1/config` | Versi model Gemma, URL + SHA-256 unduhan, status layanan |

### 4.3 Gateway: batasan berlapis

Kamu menanyakan batas yang bisa ditanyakan atau dijawab AI. Dalam praktik ada empat batas, dan hanya yang keempat berasal dari penyedia:

| Lapis | Batas usulan | Tujuan |
| --- | --- | --- |
| Permintaan | 1 foto, ≤300 KB, keluaran ≤200 token, riwayat maksimal 2 giliran teks | Biaya per panggilan terkunci, sekitar Rp3–8 |
| Per perangkat | 30 foto/hari, 5 foto/menit | Pengguna normal aman, penyalahgunaan terpotong |
| Global | Anggaran bulanan, misal $20. Lewat 80% dikurangi menjadi 10 foto/hari, lewat 100% online ditutup | **Tagihan tidak mungkin melebihi anggaran** |
| Penyedia | RPM/RPD Google. HTTP 429 berarti pindah ke cadangan atau Gemma | Tidak terlihat oleh pengguna |

Dengan batas ini, biaya terburuk per pengguna ±$0,15/bulan di 2.5 Flash-Lite. Saat kuota habis, ucapkan: "Kuota online hari ini habis. Saya pakai mode di HP." Jangan hanya menampilkan pesan error.

### 4.4 Gateway: implementasi dan privasi

- **Platform:** [Cloudflare Workers](https://developers.cloudflare.com/workers/platform/pricing/) dengan kuota di KV/D1. Paket gratis memberi 100.000 permintaan/hari, tetapi CPU hanya 10 ms per panggilan. Waktu menunggu API tidak dihitung sebagai CPU, sedangkan memproses JSON base64 besar bisa melewatinya. Kirim JPEG sebagai biner dan teruskan sebagai stream. Jika tetap terlewati, paket $5/bulan sudah cukup.
- **Pengamatan:** [Cloudflare AI Gateway](https://developers.cloudflare.com/ai-gateway/features/) untuk analitik, rate limit, dan fallback. Dokumentasi Cloudflare menyebut analitik, caching, dan rate limit sebagai fitur inti gratis; periksa lagi sebelum memakainya. Matikan pencatatan isi prompt, karena isinya foto pengguna.
- **Ganti model tanpa update APK.** Nama model hanya ada di konfigurasi Worker. Ini penting karena model lama bisa dimatikan; [Gemini 2.0 Flash-Lite berhenti 1 Juni 2026](https://benchlm.ai/blog/posts/gemini-api-pricing). Uji dulu 2.5 Flash-Lite; jika kualitas Bahasa Indonesianya kurang, naik ke 3.1 Flash-Lite.
- **Privasi:** API berbayar (data tidak dipakai melatih), foto tidak disimpan, log hanya berisi waktu, mode, token, latensi, dan ID perangkat anonim.
- **Prompt injection:** tulisan di dalam foto adalah data, bukan instruksi. Pertahankan instruksi yang sudah ada di aplikasi.

### 4.5 Distribusi model

APK 1,48 GB saat ini tidak bisa masuk Google Play. Pisahkan begini:

- **AAB ≤200 MB:** YOLO, depth, Whisper tiny, MobileFaceNet, kode.
- **Gemma:** unduh dari URL dalam `/v1/config`, dengan unduhan yang bisa dilanjutkan dan verifikasi SHA-256 seperti `ModelFiles.kt`. Sumbernya Hugging Face atau bucket sendiri.
- **Lisensi:** YOLO Ultralytics berlisensi AGPL-3.0. Aman untuk penelitian, tetapi rilis publik tertutup butuh lisensi komersial atau pengganti.

---

## 5. Solusi deteksi jarak

Saya memahami "deteksi objek" di permintaanmu sebagai **jarak ke objek**, karena itu yang kamu sebut paling sulit. Deteksi objeknya sendiri sudah berjalan dengan YOLO.

### 5.1 Kenapa selama ini sulit

Satu foto **tidak memuat skala**. Kursi kecil yang dekat dan kursi besar yang jauh bisa menghasilkan gambar yang sama. Model depth hanya menebak skala dari pola yang pernah dilihatnya, dan [penelitian VIMD](https://arxiv.org/pdf/2509.19713) menegaskan bahwa kedalaman prediksi perlu sumber skala dari luar. Jadi pertanyaannya bukan "model mana yang paling akurat", melainkan **dari mana skalanya berasal**. HP sebenarnya punya beberapa sumber skala yang belum dipakai.

### 5.2 Sumber skala yang tersedia

| Metode | Sumber skala | Syarat | Rentang | Status di Redmi Note 13 5G |
| --- | --- | --- | --- | --- |
| **Geometri lantai** | Tinggi kamera + sudut sensor | Objek berdiri di lantai, kakinya terlihat | 1–5 m | **Bisa, tanpa model baru** |
| **Pinhole** | Tinggi tipikal kelas objek | Objek tidak terpotong, kelasnya kaku | 1–5 m | Bisa |
| **Depth + skala lantai** | Lantai mengoreksi model | Sebagian lantai terlihat | 0,5–5 m | Bisa, model sudah ada |
| **Fokus otomatis** | `LENS_FOCUS_DISTANCE` | Objek dekat, lensa terkalibrasi | <1 m | Perlu dicek pada kamera ini |
| **Time-to-contact** | Tidak perlu skala | Beberapa frame berurutan | Peringatan, bukan meter | Bisa |
| [ARCore Depth API](https://developers.google.com/ar/develop/depth) | Gerakan HP | HP didukung dan bergerak | 0,5–5 m | **Tidak ada di [daftar](https://developers.google.com/ar/devices)**; Note 13 Pro+ dan Note 14 ada |
| LiDAR iPhone Pro | Sensor | iPhone Pro | ≤±5 m | Tidak berlaku, pembanding saja |
| Estimasi LLM | Tidak ada | - | - | **Jangan dipakai** untuk angka |

Dua kontribusi yang paling berguna untuk skripsimu:

**Geometri lantai.** Kaki objek menyentuh lantai, jadi posisinya di foto menentukan jarak. Sudut dari sensor, tinggi dari data pengguna:

```text
θ = kemiringan_kamera + atan((v_bawah_kotak − cy) / f)
jarak = tinggi_kamera / tan(θ)
```

Metode ini [sudah pernah dipakai untuk pengguna tunanetra](https://ij3c.ncut.edu.tw/volume/paperfile/11-1/IJ3C_1.pdf) dan tidak bergantung pada ukuran objek, sehingga berlaku untuk kelas apa pun yang berdiri di lantai.

**Skala lantai otomatis.** Geometri memberi depth yang benar untuk setiap piksel lantai. Bandingkan dengan keluaran model, lalu pakai rasionya untuk mengoreksi seluruh peta depth. Objek yang tidak menyentuh lantai ikut mendapat skala yang masuk akal. Saya menambahkan dua pemeriksaan: rasionya harus seragam, dan depth harus mengikuti pola lantai (kemiringan log-log ±1). Tes menemukan bahwa tanpa syarat kedua, dinding datar lolos sebagai lantai.

### 5.3 Cara menggabungkannya

```mermaid
flowchart LR
    A[Kotak YOLO] --> B{Kelas ada di tabel?}
    B -->|ya, tidak terpotong| P[Pinhole]
    B -->|ya, berdiri di lantai, kaki terlihat| G[Geometri lantai]
    D[Peta depth] --> S{Lantai konsisten?}
    S -->|ya| DS[Depth × skala lantai]
    S -->|tidak| DR[Depth mentah]
    P --> F[Fusi bobot invers-varians]
    G --> F
    DS --> F
    DR --> F
    F --> C{Selisih metode > 1,6x?}
    C -->|ya| U["'jarak belum pasti'"]
    C -->|tidak| N["'sekitar 2 meter'"]
```

Aturan narasi:

- Dibulatkan ke 0,5 m. Di bawah 1 m: "kurang dari satu meter".
- Hanya satu metode atau ralat besar: rentang, misalnya "sekitar 2 sampai 3 meter".
- Metode bertentangan: "jarak belum pasti". **Angka yang salah lebih berbahaya daripada tidak ada angka.**
- Saat berjalan, time-to-contact lebih berguna daripada meter: "orang mendekat" jika kontak diperkirakan <3 detik.

Kodenya ada di [demo/distance.js](demo/distance.js) dan sudah punya [tes](demo/distance.test.mjs). Logikanya murni matematika, jadi mudah dipindahkan ke `VisionMath.kt`.

### 5.4 Simulasi

Dari `python scripts/simulate_distance_fusion.py`. **Seluruh parameter ralat adalah asumsi**, jadi tabel ini hanya menunjukkan kepekaan, bukan akurasi nyata. Isi sel: median ralat / persentase hasil dalam ±20%, rentang 1–5 m.

| Skenario | Pinhole | Lantai | Depth mentah | Depth + skala | Fusi |
| --- | --- | --- | --- | --- | --- |
| Orang berdiri | 5% / 99% | 8% / 88% | 17% / 56% | 10% / 83% | **7% / 93%** |
| Orang duduk | 30% / 12% | 8% / 88% | 18% / 56% | 10% / 83% | **8% / 88%** |
| Kursi | 9% / 88% | 8% / 87% | 17% / 56% | 10% / 83% | **7% / 94%** |
| Lantai naik 15 cm | 5% / 99% | 14% / 67% | 18% / 56% | 10% / 83% | **9% / 87%** |
| Sensor bias 5° | 5% / 99% | 20% / 48% | 18% / 56% | 17% / 61% | **16% / 67%** |

Yang bisa dibaca: tidak ada metode tunggal yang tahan semua skenario. Pinhole hancur pada orang duduk, lantai lemah saat sensor bias, tetapi fusi tetap stabil di 4 dari 5 skenario. Kelemahan terbesarnya adalah sudut sensor, jadi kalibrasi sensor perlu diuji di HP.

### 5.5 Langkah implementasi di Android

1. **Fokus dalam piksel** dari `LENS_INFO_AVAILABLE_FOCAL_LENGTHS` dan `SENSOR_INFO_PHYSICAL_SIZE`: `f_px = f_mm / sensor_mm × lebar_px`. Sesuaikan dengan crop dan rotasi CameraX.
2. **Kemiringan** dari `TYPE_GAME_ROTATION_VECTOR` yang dicatat bersamaan dengan frame. Tolak hasil jika HP sedang bergoyang.
3. **Tinggi kamera** ditanya sekali saat awal: `tinggi_badan × 0,75` untuk HP di depan dada. Lebih baik lagi, kalibrasi sekali: berdiri 2 m dari tembok yang kaki-temboknya terlihat, lalu tinggi kamera dihitung balik.
4. **Pindahkan** `distance.js` ke `VisionMath.kt`, lalu ganti `obj.meters` di `MainActivity.kt`.
5. **Validasi dengan meteran** memakai `evaluation/distance_trials.csv` yang masih kosong: 5 kelas × jarak 1/2/3/4/5 m × terang/redup × 3 ulangan = 150 baris. Laporkan median ralat, persentase dalam ±20%, dan persentase jawaban "belum pasti". Target usulan: ≥80% dalam ±20% pada rentang 1–4 m.

### 5.6 Batas yang harus ditulis di skripsi

- Tidak mendeteksi rintangan setinggi kepala yang tidak terlihat di bingkai, lubang, atau tepi tangga turun.
- Lantai tidak datar atau tangga naik membuat jalur lantai salah; fusi hanya menguranginya.
- Hasil simulasi bukan bukti akurasi. Belum ada satu pun pengukuran meteran.
- Fitur ini pelengkap tongkat, bukan pengganti. Aplikasi tidak boleh menyatakan jalan aman.

---

## 6. Urutan kerja

1. Ukur Gemma di Redmi (bagian 3.3). Hasilnya menentukan seberapa jauh mode offline bisa diandalkan.
2. Kirim gambar sungguhan ke LLM. Aplikasi sekarang hanya mengirim teks, dan ini penyebab utama jawaban yang tidak nyambung.
3. Pindahkan fusi jarak ke Kotlin dan ukur dengan meteran.
4. Buat gateway dengan kuota dan anggaran.
5. Pisahkan Gemma dari APK.
6. Sebar survei (bagian 2).
