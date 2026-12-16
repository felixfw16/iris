# Demo IRIS

Halaman web tanpa server inferensi. Semua model berjalan di browser: YOLOv8n Open Images dan YOLO26n-depth di CPU (WASM), Gemma 4 E2B dan Qwen3.5-0.8B di GPU (WebGPU), serta Whisper tiny di CPU.

Unggah gambar, lihat kotak YOLO dan estimasi jarak, tanyakan isi gambar ke Gemma atau Qwen, lalu dengarkan jawabannya.

## Menjalankan

1. Sekali saja, ekspor model YOLO dan depth (±35 MB, memakai SDK Python di `.tools`):

   ```bash
   .tools/venv311/Scripts/python demo/siapkan_model.py objek
   ```

   ```bash
   PYTHONPATH=.tools/depth-python .tools/venv311/Scripts/python demo/siapkan_model.py depth
   ```

   Lalu unduh Gemma dan Qwen ke `demo/hf` (±3,8 GB). Langkah ini sudah saya jalankan di laptop ini, dan membuat demo jalan tanpa internet kecuali dua pustaka dari CDN dan Whisper pada pemakaian pertama:

   ```bash
   python demo/unduh_llm.py
   ```

2. Jalankan server statis dari akar repo:

   ```bash
   python -m http.server 8765 --directory demo
   ```

3. Buka `http://localhost:8765` di **Chrome atau Edge**. Panel browser di dalam aplikasi Claude memblokir mikrofon dan kuotanya hanya ±2,7 GB.

Tanpa `demo/hf`, model diunduh dari Hugging Face saat pertama dipakai (Gemma ±3,4 GB, Qwen ±650 MB) dan disimpan di cache browser, yang bisa gagal untuk berkas besar. Gemma memakai hampir seluruh VRAM 4 GB di laptop ini, jadi tutup aplikasi berat lain.

## Demo spasial: Depth Anything V2 + Gemma

`http://localhost:8765/spasial.html`. Foto diproses YOLO dan **Depth Anything V2 Small metrik indoor** (Hypersim, maks 20 m, Apache-2.0). Hasilnya dirangkum menjadi JSON: jalur kiri/tengah/kanan, halangan terdekat, dan jarak serta arah jam tiap objek. Gemma menerima JSON dan fotonya, lalu hanya menarasikan. Gemma tidak menghitung angka sendiri.

Ekspor modelnya sekali (±200 MB, dua berkas untuk potret dan lanskap, karena ukuran input terkunci saat ekspor):

```bash
PYTHONPATH=.tools/da2-python .tools/venv311/Scripts/python demo/siapkan_model.py depth-anything
```

`.tools/da2-python` berisi `transformers==4.46.3` yang dipasang dengan `pip install --target .tools/da2-python --no-deps transformers==4.46.3 tokenizers==0.20.3 safetensors huggingface_hub==0.26.5 regex`. Torch memakai yang sudah ada di `venv311`.

Cara kerjanya:
1. Depth → titik 3D memakai FOV kamera (slider, bawaan 69°).
2. **Lantai dicari otomatis** dengan RANSAC di 45% bawah foto. Dari bidang lantai didapat tinggi kamera, sudut menunduk, dan tinggi tiap titik di atas lantai. Jika gagal, slider manual yang dipakai.
3. Titik 15 cm–2 m di atas lantai dianggap halangan. Jalur tengah selebar ±45 cm.
4. **Koreksi skala** (opsional): tinggi kamera hasil depth dibandingkan tinggi HP sebenarnya, lalu semua jarak dikoreksi dengan rasionya.

Batasan: model ini dilatih untuk dalam ruangan. Kaca, cermin, dan tangga turun tidak terbaca oleh depth, jadi Gemma diminta memeriksanya dari foto. Jangan memakai foto yang sudah diberi coretan atau anotasi; pada uji coba, foto beranotasi membuat depth hampir datar dan lantai tidak ditemukan. Di panel browser Claude, Gemma hanya ±1 token/detik di laptop ini; di Chrome biasa jauh lebih cepat. Depth Anything dilepas dari GPU sebelum Gemma jalan agar VRAM 4 GB cukup.

## Yang perlu diingat saat membaca hasilnya

- **Kecepatan yang tampil adalah kecepatan GPU laptop, bukan HP.** Untuk angka HP, ikuti bagian pengukuran di [ARSITEKTUR_DAN_JARAK.md](../ARSITEKTUR_DAN_JARAK.md).
- **Kuantisasi berbeda dari APK.** Demo memakai ONNX q4f16, sedangkan HP memakai LiteRT-LM. Kualitas jawaban bisa berbeda sedikit.
- **Jarak di demo hanya sebenar parameter kamera.** Foto tidak menyimpan tinggi dan kemiringan kamera, jadi isi slidernya dengan nilai sebenarnya.
- **TTS memakai suara browser.** Jika Windows tidak punya suara Bahasa Indonesia, kalimat terbaca dengan aksen lain. Edge umumnya punya suara Indonesia.

## Berkas

| Berkas | Isi |
| --- | --- |
| `app.js` | UI, perintah suara, benchmark |
| `distance.js` | Fusi jarak: pinhole, lantai, depth, skala lantai, time-to-contact |
| `distance.test.mjs` | Tes jarak: `node demo/distance.test.mjs` |
| `vision-worker.js` | YOLO dan depth, kontrak sama dengan `ObjectDecoder.kt` |
| `llm-worker.js` | Gemma, Qwen, Whisper |
| `spasial.html`, `spasial-app.js` | Demo spasial: Depth Anything V2 + YOLO → JSON → Gemma |
| `spatial.js` | Lantai (RANSAC), jalur, jarak objek, JSON adegan, prompt Gemma |
| `spatial.test.mjs` | Tes spasial pada ruangan sintetis: `node demo/spatial.test.mjs` |
| `depth-anything-worker.js` | Depth Anything V2, WebGPU dengan cadangan WASM |
| `siapkan_model.py` | Ekspor ONNX tanpa menyentuh aset Android |
| `unduh_llm.py` | Unduh berkas Gemma dan Qwen ke `demo/hf` |
| `hasil_benchmark.json` | Jawaban dan metrik dari benchmark terakhir |
