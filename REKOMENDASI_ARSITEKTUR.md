# Rekomendasi Arsitektur IRIS (untuk output 2 November 2026)

Dokumen ini menjawab catatan di papan "Gambaran Arsitektur": (1) teknologi yang bisa dipakai, (2) arsitektur aplikasi, (3) rencana demo, dan (4) alasan pilihan. Angka harga dan kecepatan diambil dari sumber per 29 Oktober 2026 dan perlu dicek ulang sebelum sidang.

Target dari papan: **"Be My AI versi offline"**. Pengguna memotret, lalu HP menjelaskan apa yang ada di sekitarnya.

---

## 1. Teknologi yang bisa dipakai

### 1.1 Deskripsi foto offline (masalah: Qwen 0,6B lambat ±3 menit dan tidak nyambung)

Penyebab utama: Qwen yang dipakai sekarang **hanya menerima teks**. Model tidak melihat foto, jadi jawabannya tidak nyambung. Model 0,6B juga terlalu kecil untuk Bahasa Indonesia, dan runtime saat ini hanya memakai CPU.

| Opsi | Kelebihan | Kekurangan |
| --- | --- | --- |
| **Gemma 4 E2B (LiteRT-LM)**, rekomendasi | Menerima gambar, teks, dan audio secara langsung. Ada versi `.litertlm` resmi di [litert-community](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/). Runtime yang sama dengan yang sudah dipakai IRIS, jadi migrasinya kecil. Mendukung GPU | File ±2,58 GB. Benchmark resmi di S26 Ultra: decode ±47 token/detik di CPU dan ±52 token/detik di GPU, time-to-first-token 0,3 detik di GPU. Redmi Note 13 5G jauh lebih lemah, jadi kecepatannya **harus diukur sendiri** |
| Template dari YOLO + OCR (tanpa LLM) | Instan (<1 detik), tidak berhalusinasi | Kalimatnya kaku, tidak bisa menjelaskan konteks ("ruang tamu", "orang sedang duduk") |
| Gemini Nano via Android AICore | Paling cepat di HP yang didukung | Hanya HP flagship tertentu. Redmi Note 13 kemungkinan besar tidak didukung |

**Saran:** pakai alur dua tahap. Hasil YOLO langsung dibacakan dengan template (cepat). Jika pengguna minta "jelaskan lebih detail", baru jalankan Gemma 4 E2B dengan foto. Pengguna langsung mendapat jawaban, sementara jawaban yang lebih kaya menyusul.

### 1.2 Deteksi objek (masalah: kelas masih sedikit, perlu banyak tapi cepat)

| Opsi | Catatan |
| --- | --- |
| YOLOv8n Open Images V7 (sekarang) | 601 kelas, sudah jalan |
| **YOLOE / YOLOE-26 prompt-free** | Open-vocabulary dengan kosakata bawaan 4.585 nama kelas ([Ultralytics YOLOE](https://docs.ultralytics.com/models/yoloe/)). Lebih banyak kelas dengan ukuran tetap kecil. Perlu dicek apakah ekspor ONNX/TFLite versi prompt-free berjalan di HP |
| YOLO26n (COCO 80 kelas) | Paling cepat (tanpa NMS), tetapi kelasnya paling sedikit |

**Saran:** coba YOLOE-26 prompt-free. Jika ekspornya bermasalah, pertahankan YOLOv8n OIV7. Untuk hal yang tidak ada di daftar kelas, biarkan Gemma 4 E2B yang menjelaskan.

### 1.3 Deteksi uang

Cara sekarang (OCR + pencocokan tulisan) aman dari salah tebak, tetapi sering gagal jika uang terlipat atau gelap.

**Saran:** latih **YOLO khusus rupiah** (emisi 2022, 7 nominal kertas) lalu gabungkan dengan OCR.
- Dataset siap pakai: [rupiah-banknotes-dataset](https://github.com/mkaspulanwar/rupiah-banknotes-dataset) (Rp1.000–Rp100.000), dataset Kaggle 980 gambar yang dipakai di [penelitian UPNYK](http://eprints.upnyk.ac.id/41905/4/ABSTRACT.pdf), serta dataset di [Roboflow Universe](https://universe.roboflow.com/).
- Aturan keputusan: bacakan nominal jika YOLO yakin (misal ≥0,7) **dan** tidak bertentangan dengan OCR. Jika keduanya berbeda, minta foto ulang.
- Uang logam bisa ditambahkan sebagai kelas jika datasetnya ada.
- Tetap sampaikan bahwa fitur ini tidak memeriksa keaslian uang.

### 1.4 Ukur jarak (catatan papan: tebakan model, estimasi LLM, rumus fisika 2 kamera, bokeh iPhone)

| Metode | Akurasi | Platform | Penilaian |
| --- | --- | --- | --- |
| Model depth monokular (YOLO26n-depth, sekarang) | Sedang, bisa meleset jauh | Semua HP | Pertahankan sebagai cadangan |
| Estimasi LLM via API Flash | Rendah. LLM tidak mengukur, hanya menebak dari kesan visual | Online | **Tidak disarankan** untuk jarak dalam meter. GPT dan Gemini sendiri tidak dirancang untuk ini |
| **Rumus pinhole + tinggi objek** | Sedang, bisa dijelaskan secara fisika | Semua HP | **Disarankan untuk skripsi.** `jarak = focal_length_px × tinggi_asli / tinggi_bbox_px`. Focal length diambil dari `CameraCharacteristics` Android. Tinggi asli dari tabel per kelas (orang ±1,65 m, pintu ±2,0 m, kursi ±0,9 m). Mudah divalidasi dengan meteran |
| Stereo dua kamera | Baik jika kamera dikalibrasi | Device-specific | Redmi Note 13 5G tidak punya kamera depth/stereo yang bisa dipakai. Android jarang membuka akses ke dua kamera sekaligus |
| **iPhone: LiDAR / depth dual camera (`AVDepthData`, mode bokeh/Portrait)** | Tinggi pada iPhone Pro (LiDAR), sedang pada dual camera | iPhone saja | Bagus sebagai pembanding, tetapi butuh kode Swift, Mac, dan akun Apple Developer ([WWDC22: depth & LiDAR](https://developer.apple.com/videos/play/wwdc2022/110429/)) |
| ARCore Depth API | Sedang (depth-from-motion) | HP Android yang didukung ARCore | Cek apakah Redmi Note 13 5G masuk daftar perangkat ARCore |

**Saran:** gabungkan **pinhole + depth model**. Jika keduanya selisih <30%, bacakan rata-ratanya. Jika selisihnya besar, katakan "jarak belum pasti". iPhone LiDAR dijadikan pekerjaan lanjutan atau pembanding, kecuali tim punya Mac dan iPhone Pro.

### 1.5 Mode online (papan: "canggih, cepat, mahal", harus murah atau gratis)

Harga [Gemini Developer API](https://ai.google.dev/gemini-api/docs/pricing) per 1 juta token:

| Model | Input (teks/gambar) | Output | Free tier |
| --- | --- | --- | --- |
| Gemini Flash-Lite (model kecil hemat) | $0,10 | $0,40 | Ada, gratis |
| Gemini 2.5 Flash | $0,30 | $2,50 | Ada, gratis |

Perkiraan kasar satu foto 1024 px + prompt ≈ 1.300 token input dan ±200 token output:
- Flash-Lite ≈ $0,0002, sekitar **Rp3–5 per foto**.
- Flash ≈ $0,0009, sekitar **Rp15 per foto**.

Jumlah token gambar adalah asumsi. Ukur dari `usageMetadata` respons API.

**Catatan privasi penting:** pada free tier, Google memakai prompt dan respons untuk meningkatkan produknya. Untuk foto pengguna tunanetra (bisa berisi wajah, dokumen, uang), free tier cukup untuk demo, tetapi **wajib disebutkan di skripsi** dan paid tier disarankan untuk pemakaian nyata.

Alternatif gratis: [OpenRouter free models](https://openrouter.ai/collections/free-models) (`openrouter/free` memilih model gratis yang mendukung gambar). Daftar model gratisnya sering berubah dan batas pemakaiannya ketat, jadi kurang stabil untuk demo.

### 1.6 Gateway server (papan: HP → Gateway → API Luar)

Gateway diperlukan karena:
1. **API key tidak ada di HP.** Pengguna tunanetra tidak perlu mengetik API key (sekarang IRIS meminta itu, padahal ini hambatan aksesibilitas).
2. Ganti penyedia (Gemini, OpenAI, OpenRouter) cukup di server tanpa update APK.
3. Batasi pemakaian per perangkat (rate limit) agar biaya tidak bocor.
4. Catat latensi dan biaya untuk data penelitian.

Pilihan murah: **Cloudflare Workers** atau **Supabase Edge Functions** (free tier), atau FastAPI kecil di VPS. Satu endpoint cukup: `POST /describe` menerima JPEG + mode, lalu mengembalikan teks.

### 1.7 Tech stack Flutter dan dukungan iPhone

Sekarang hampir semua logika ada di Kotlin, jadi **IRIS hanya jalan di Android**. Jika iPhone ingin didukung:

| Kebutuhan | Paket Flutter lintas platform |
| --- | --- |
| LLM/VLM lokal | [`flutter_gemma`](https://github.com/DenisovAV/flutter_gemma) (Android, iOS; vision, function calling, GPU) |
| Kamera | `camera` |
| OCR | `google_mlkit_text_recognition` |
| Deteksi wajah | `google_mlkit_face_detection` |
| YOLO / depth | `onnxruntime` (Flutter) atau `tflite_flutter` |
| TTS | `flutter_tts` |
| STT | `speech_to_text` (memakai pengenal suara OS) atau whisper.cpp via FFI |

Build iOS **wajib** memakai Mac dan Xcode. Dengan tenggat 4 hari, migrasi penuh ke iOS tidak realistis. Untuk demo, fokus ke Android dan tulis iOS sebagai rancangan.

---

## 2. Arsitektur yang diusulkan

```mermaid
flowchart LR
    subgraph HP["HP (Flutter)"]
        CAM[Kamera] --> YOLO[YOLO objek / YOLO rupiah]
        CAM --> OCR[ML Kit OCR]
        CAM --> DEPTH[Depth model + rumus pinhole]
        CAM --> VLM[Gemma 4 E2B lokal]
        MIC[Mikrofon] --> STT[Whisper / STT]
        STT --> ROUTER{Router perintah}
        ROUTER --> YOLO
        ROUTER --> OCR
        ROUTER --> DEPTH
        ROUTER --> VLM
        ROUTER -->|mode online & ada internet| NET[Klien HTTPS]
        YOLO --> NAR[Narasi template]
        OCR --> NAR
        DEPTH --> NAR
        VLM --> NAR
        NAR --> TTS[TTS Indonesia]
    end
    NET --> GW["Gateway (Cloudflare Worker / Supabase)\nAPI key, rate limit, log biaya"]
    GW --> API["API luar\nGemini Flash-Lite / Flash"]
    API --> GW --> NET --> NAR
```

Aturan pemilihan jalur:
- **Default offline.** Objek, tulisan, rupiah, jarak, dan wajah selalu diproses di HP.
- "Jelaskan foto": jika online aktif dan ada internet, kirim lewat gateway (cepat dan detail). Jika tidak, pakai Gemma 4 E2B lokal.
- Jika gateway gagal atau timeout (misal >8 detik), otomatis turun ke jalur lokal dan beri tahu pengguna.

---

## 3. Rencana demo (sampai 2 November)

| Hari | Pekerjaan |
| --- | --- |
| 29–30 Okt | Ganti Qwen ke Gemma 4 E2B dengan input foto. Ukur waktu jawaban di Redmi (CPU vs GPU). Buat gateway satu endpoint + Gemini Flash-Lite |
| 31 Okt | Tambah rumus pinhole untuk jarak. Uji dengan meteran pada 1, 2, dan 3 m. Mulai latih YOLO rupiah di Colab dari dataset publik |
| 1 Nov | Integrasikan YOLO rupiah (jika akurasinya cukup). Siapkan skenario demo dan catat latensi tiap fitur |
| 2 Nov | Demo: (1) jelaskan foto offline vs online, (2) baca uang, (3) ukur jarak, (4) perintah suara |

Jika waktu tidak cukup, prioritasnya: **Gemma 4 E2B dengan foto** dan **gateway + Gemini**. Dua hal ini langsung menjawab target "Be My AI versi offline" dan keluhan "lambat dan tidak nyambung".

---

## 4. Alasan arsitektur ini lebih baik

1. **Jawaban nyambung.** Model lokal benar-benar melihat foto, bukan menebak dari transkrip.
2. **Cepat terasa.** Hasil YOLO dibacakan dalam hitungan detik. Penjelasan VLM menyusul hanya jika diminta.
3. **Murah.** Satu foto online diperkirakan Rp3–5 dengan Flash-Lite, dan tetap Rp0 saat offline.
4. **Aksesibel.** Pengguna tidak mengisi API key. Server yang menyimpannya.
5. **Tetap jalan tanpa internet.** Semua fitur inti offline, jalur online hanya tambahan.
6. **Jarak bisa dipertanggungjawabkan.** Rumus pinhole punya dasar fisika yang bisa diuji dengan meteran, lebih kuat untuk skripsi daripada tebakan LLM.
7. **Fleksibel.** Ganti penyedia API cukup di gateway.

---

## Hal yang perlu diputuskan

1. Apakah iPhone wajib didukung untuk demo? Jika ya, apakah ada Mac dan iPhone (Pro dengan LiDAR atau biasa)?
2. Penyedia API online: Gemini (murah, ada free tier) atau tetap OpenAI?
3. Platform gateway: Cloudflare Workers, Supabase, atau server sendiri?
4. Apakah boleh mengganti Qwen ke Gemma 4 E2B, mengingat ukurannya ±2,6 GB?
